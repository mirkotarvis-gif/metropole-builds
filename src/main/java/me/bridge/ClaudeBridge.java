package me.bridge;

import org.bukkit.ChunkSnapshot;

import java.util.concurrent.CompletableFuture;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.data.BlockData;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * ClaudeBridge - lets Claude build on the server through a GitHub repo.
 *  /claude scan [radius] [name]  -> saves the terrain around you and uploads it to scans/ in the repo
 *  Claude makes the build and uploads it to builds/
 *  /claude list | preview <name> | build <name> | undo | stop
 */
public final class ClaudeBridge extends JavaPlugin implements CommandExecutor, TabCompleter {
    private final Properties cfg = new Properties();
    private String token = "", repo = "mirkotarvis-gif/metropole-builds", branch = "main";
    private final Set<String> seenBuilds = new HashSet<>();
    private BukkitTask job;
    private String jobName = "";

    @Override public void onEnable() {
        getDataFolder().mkdirs();
        File f = new File(getDataFolder(), "config.properties");
        if (!f.exists()) {
            try (Writer w = new OutputStreamWriter(new FileOutputStream(f), StandardCharsets.UTF_8)) {
                w.write("# ClaudeBridge settings\n# Paste your GitHub token after token= (starts with github_pat_). Never share it.\ntoken=\nrepo=mirkotarvis-gif/metropole-builds\nbranch=main\n");
            } catch (IOException ignored) { }
        }
        try (Reader r = new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8)) { cfg.load(r); } catch (IOException ignored) { }
        token = cfg.getProperty("token", "").trim(); repo = cfg.getProperty("repo", repo).trim(); branch = cfg.getProperty("branch", branch).trim();
        PluginCommand c = getCommand("claude"); c.setExecutor(this); c.setTabCompleter(this);
        if (token.isEmpty()) getLogger().warning("No GitHub token in plugins/ClaudeBridge/config.properties - scans can't be uploaded until you add one.");
        // tell ops when a new build arrives
        Bukkit.getScheduler().runTaskTimer(this, () -> Bukkit.getScheduler().runTaskAsynchronously(this, this::checkNew), 200L, 20L * 120);
    }

    private void msg(CommandSender s, String m) { s.sendMessage("§d[Claude] §f" + m); }
    private void ops(String m) { getLogger().info(m.replaceAll("§.", "")); for (Player p : Bukkit.getOnlinePlayers()) if (p.isOp()) msg(p, m); }
    private void sync(Runnable r) { Bukkit.getScheduler().runTask(this, r); }

    // ================================================================== GitHub
    private HttpURLConnection open(String method, String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method); c.setConnectTimeout(15000); c.setReadTimeout(120000);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("User-Agent", "ClaudeBridge");
        if (!token.isEmpty()) c.setRequestProperty("Authorization", "Bearer " + token);
        return c;
    }
    private static String read(InputStream in) throws IOException { return new String(in.readAllBytes(), StandardCharsets.UTF_8); }
    /** names of files in builds/ (newest version from the API, no cache) */
    private List<String> listBuilds() throws IOException {
        HttpURLConnection c = open("GET", "https://api.github.com/repos/" + repo + "/contents/builds?ref=" + branch);
        if (c.getResponseCode() == 404) return List.of();
        if (c.getResponseCode() != 200) throw new IOException("GitHub said " + c.getResponseCode());
        String j = read(c.getInputStream());
        List<String> out = new ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"name\"\\s*:\\s*\"([^\"]+)\\.mbld\\.gz\"").matcher(j);
        while (m.find()) out.add(m.group(1));
        Collections.sort(out);
        return out;
    }
    private byte[] download(String path) throws IOException {
        // public repo: raw file server first (no API rate limit), with a cache-buster so new uploads show right away
        try {
            HttpURLConnection r = (HttpURLConnection) new URL("https://raw.githubusercontent.com/" + repo + "/" + branch + "/" + path + "?t=" + System.currentTimeMillis()).openConnection();
            r.setConnectTimeout(15000); r.setReadTimeout(120000); r.setRequestProperty("User-Agent", "ClaudeBridge"); r.setRequestProperty("Cache-Control", "no-cache");
            if (r.getResponseCode() == 200) return r.getInputStream().readAllBytes();
        } catch (IOException ignored) { }
        HttpURLConnection c = open("GET", "https://api.github.com/repos/" + repo + "/contents/" + path + "?ref=" + branch);
        c.setRequestProperty("Accept", "application/vnd.github.raw");
        int code = c.getResponseCode();
        if (code == 403 || code == 429) throw new IOException("GitHub is rate-limiting the server right now - wait a few minutes and try again");
        if (code != 200) throw new IOException("GitHub said " + code + " for " + path);
        return c.getInputStream().readAllBytes();
    }
    private void upload(String path, byte[] data, String message) throws IOException {
        if (token.isEmpty()) throw new IOException("no token in plugins/ClaudeBridge/config.properties");
        String url = "https://api.github.com/repos/" + repo + "/contents/" + path;
        String sha = null;
        HttpURLConnection g = open("GET", url + "?ref=" + branch);
        if (g.getResponseCode() == 200) { java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"sha\"\\s*:\\s*\"([0-9a-f]+)\"").matcher(read(g.getInputStream())); if (m.find()) sha = m.group(1); }
        HttpURLConnection c = open("PUT", url);
        c.setDoOutput(true); c.setRequestProperty("Content-Type", "application/json");
        try (OutputStream o = c.getOutputStream()) {
            o.write(("{\"message\":\"" + message.replace("\"", "'") + "\",\"branch\":\"" + branch + "\"" + (sha != null ? ",\"sha\":\"" + sha + "\"" : "") + ",\"content\":\"").getBytes(StandardCharsets.UTF_8));
            o.write(Base64.getEncoder().encode(data));
            o.write("\"}".getBytes(StandardCharsets.UTF_8));
        }
        int code = c.getResponseCode();
        if (code != 200 && code != 201) throw new IOException(code == 401 ? "the token is wrong or expired" : code == 403 || code == 404 ? "the token can't write to " + repo : "GitHub said " + code);
    }
    private void checkNew() {
        try {
            List<String> b = listBuilds();
            boolean first = seenBuilds.isEmpty();
            for (String n : b) if (seenBuilds.add(n) && !first) sync(() -> ops("§aNew build from Claude: §e" + n + " §f→ §b/claude preview " + n));
        } catch (Throwable ignored) { }
    }

    // ================================================================== scan
    /** scans chunk strip by chunk strip: chunks load async, blocks are read from snapshots off the main thread, output streams to disk */
    private void scan(Player p, int r, String name, boolean deep) {
        World w = p.getWorld(); Location l = p.getLocation();
        final int X = l.getBlockX(), Y = l.getBlockY(), Z = l.getBlockZ();
        final int minY = w.getMinHeight(), maxY = w.getMaxHeight() - 1;
        int lo = Integer.MAX_VALUE, hi = Integer.MIN_VALUE;
        int step = Math.max(4, r / 50);
        for (int x = -r; x <= r; x += step) for (int z = -r; z <= r; z += step) {
            if (!w.isChunkLoaded((X + x) >> 4, (Z + z) >> 4)) continue;
            int h = w.getHighestBlockYAt(X + x, Z + z, HeightMap.MOTION_BLOCKING_NO_LEAVES); lo = Math.min(lo, h); hi = Math.max(hi, h); }
        if (lo == Integer.MAX_VALUE) { lo = Y; hi = Y; }
        final int y0 = deep ? minY : Math.max(minY, Math.min(lo, Y) - 12), y1 = Math.min(maxY, Math.max(hi, Y) + 60);
        String biome;
        try { Object bo = w.getBiome(X, Y, Z); biome = String.valueOf(bo.getClass().getMethod("getKey").invoke(bo)); } catch (Throwable t) { biome = String.valueOf(w.getBiome(X, Y, Z)); }
        final String bio = biome; final int yaw = Math.round(l.getYaw());
        final int N = 2 * r + 1, x0 = X - r, x1 = X + r, z0 = Z - r, z1 = Z + r;
        final int cx0 = x0 >> 4, cx1 = x1 >> 4, cz0 = z0 >> 4, cz1 = z1 >> 4;
        msg(p, "Scanning §e" + N + "×" + N + "§f blocks, y " + y0 + " to " + y1 + (deep ? " §7(deep)" : "") + "§f. It runs in the background, you'll get progress updates.");
        jobName = "scan " + name;
        final boolean[] cancel = {false};
        job = Bukkit.getScheduler().runTaskTimer(this, () -> { }, 20L, 20L);   // placeholder so /claude stop and "busy" work
        final BukkitTask holder = job;
        new Thread(() -> {
            File dir = new File(getDataFolder(), "scans"); dir.mkdirs();
            File tmp = new File(dir, name + ".body.gz"), out = new File(dir, name + ".mscan.gz");
            LinkedHashMap<String, Integer> pal = new LinkedHashMap<>();
            try {
                try (Writer bw = new BufferedWriter(new OutputStreamWriter(new GZIPOutputStream(new FileOutputStream(tmp), 1 << 16), StandardCharsets.UTF_8), 1 << 16)) {
                    int lastPct = -1;
                    for (int cx = cx0; cx <= cx1; cx++) {
                        if (holder.isCancelled()) { cancel[0] = true; break; }
                        final int fcx = cx;
                        List<CompletableFuture<ChunkSnapshot>> fs = Bukkit.getScheduler().callSyncMethod(this, () -> {
                            List<CompletableFuture<ChunkSnapshot>> list = new ArrayList<>();
                            for (int cz = cz0; cz <= cz1; cz++) list.add(w.getChunkAtAsync(fcx, cz).thenApply(c -> c.getChunkSnapshot(false, false, false)));
                            return list;
                        }).get();
                        ChunkSnapshot[] snaps = new ChunkSnapshot[cz1 - cz0 + 1];
                        for (int i = 0; i < snaps.length; i++) snaps[i] = fs.get(i).get(120, java.util.concurrent.TimeUnit.SECONDS);
                        for (int lx = 0; lx < 16; lx++) {
                            int x = (cx << 4) + lx; if (x < x0 || x > x1) continue;
                            for (int z = z0; z <= z1; z++) {
                                ChunkSnapshot cs = snaps[(z >> 4) - cz0]; int lz = z & 15;
                                int last = -1, run = 0;
                                for (int y = y0; y <= y1; y++) {
                                    String bs = cs.getBlockData(lx, y, lz).getAsString();
                                    if (bs.startsWith("minecraft:")) bs = bs.substring(10);
                                    Integer id = pal.get(bs); if (id == null) { id = pal.size(); pal.put(bs, id); }
                                    if (id == last) run++; else { if (run > 0) { bw.write(Integer.toString(last)); if (run > 1) bw.write("*" + run); bw.write(' '); } last = id; run = 1; }
                                }
                                bw.write(Integer.toString(last)); if (run > 1) bw.write("*" + run); bw.write('\n');
                            }
                        }
                        int pct = (int) ((cx - cx0 + 1) * 100L / (cx1 - cx0 + 1));
                        if (pct / 10 != lastPct / 10) { lastPct = pct; final int fp = pct; sync(() -> msg(p, "§7scan " + name + ": §e" + fp + "%")); }
                        // let chunks unload again
                        Bukkit.getScheduler().runTask(this, () -> { for (int cz = cz0; cz <= cz1; cz++) w.unloadChunkRequest(fcx, cz); });
                    }
                }
                if (cancel[0]) { tmp.delete(); sync(() -> { msg(p, "§cScan stopped."); job = null; }); return; }
                StringBuilder head = new StringBuilder();
                head.append("MSCAN 1\norigin ").append(X).append(' ').append(Y).append(' ').append(Z).append('\n')
                        .append("facing ").append(yaw).append('\n')
                        .append("world ").append(w.getName()).append("\nbiome ").append(bio).append('\n')
                        .append("box ").append(x0).append(' ').append(x1).append(' ').append(y0).append(' ').append(y1).append(' ').append(z0).append(' ').append(z1).append('\n')
                        .append("order x z y\npalette ").append(pal.size()).append('\n');
                for (String k : pal.keySet()) head.append(k).append('\n');
                head.append("columns\n");
                try (OutputStream fo = new GZIPOutputStream(new FileOutputStream(out), 1 << 16); InputStream in = new GZIPInputStream(new FileInputStream(tmp), 1 << 16)) {
                    fo.write(head.toString().getBytes(StandardCharsets.UTF_8)); in.transferTo(fo);
                }
                tmp.delete();
                long size = out.length();
                sync(() -> { holder.cancel(); job = null; msg(p, "Scanned (" + size / 1024 + " KB)."); });
                if (size > 90L * 1024 * 1024) { sync(() -> msg(p, "§eToo big for GitHub. Send Claude the file §fplugins/ClaudeBridge/scans/" + name + ".mscan.gz")); return; }
                sync(() -> msg(p, "Uploading to GitHub..."));
                byte[] gz = java.nio.file.Files.readAllBytes(out.toPath());
                upload("scans/" + name + ".mscan.gz", gz, "scan " + name + " at " + X + " " + Y + " " + Z);
                sync(() -> msg(p, "§a✔ Uploaded! §fNow tell Claude in chat: §e\"scan " + name + " is up\"§f. The file is also in plugins/ClaudeBridge/scans/"));
            } catch (Throwable e) {
                sync(() -> { holder.cancel(); job = null; msg(p, "§cScan failed: " + e + "§f. If a file is in plugins/ClaudeBridge/scans/, send it to Claude."); });
            }
        }, "claude-scan").start();
    }

    // ================================================================== builds
    /** a build: header info + the raw file; blocks are read while placing so huge builds don't need memory */
    public record Build(String name, String title, int[] box, List<String> pal, long count, byte[] gz) { }
    private static BufferedReader reader(byte[] gz) throws IOException { return new BufferedReader(new InputStreamReader(new GZIPInputStream(new ByteArrayInputStream(gz)), StandardCharsets.UTF_8), 1 << 16); }
    private Build parse(String name, byte[] gz) throws IOException {
        BufferedReader r = reader(gz);
        String l = r.readLine(); if (l == null || !l.startsWith("MBLD")) throw new IOException("not a build file");
        String title = name; int[] box = null; List<String> pal = new ArrayList<>(); long count = -1;
        while ((l = r.readLine()) != null) {
            if (l.startsWith("title ")) title = l.substring(6);
            else if (l.startsWith("count ")) count = Long.parseLong(l.substring(6).trim());
            else if (l.startsWith("box ")) { String[] a = l.substring(4).trim().split(" "); box = new int[6]; for (int i = 0; i < 6; i++) box[i] = Integer.parseInt(a[i]); }
            else if (l.startsWith("palette ")) { int n = Integer.parseInt(l.substring(8).trim()); for (int i = 0; i < n; i++) pal.add(r.readLine()); }
            else if (l.equals("blocks")) break;
        }
        if (box == null) throw new IOException("build file has no box");
        return new Build(name, title, box, pal, count, gz);
    }
    /** walks the block lines of a build file a few at a time */
    public static final class Cursor {
        final BufferedReader r; String[] t; int ti, x, y, z, cnt, id; boolean skip; boolean done;
        public Cursor(byte[] gz) throws IOException { r = reader(gz); String l; while ((l = r.readLine()) != null && !l.equals("blocks")) { } }
        /** next block as {x,y,z,id}, or null when finished */
        public int[] next() throws IOException {
            while (true) {
                if (cnt > 0) { cnt--; int yy = y++; if (skip) continue; return new int[]{x, yy, z, id}; }
                if (t != null && ti < t.length) {
                    String tok = t[ti++]; int st = tok.indexOf('*'); cnt = st < 0 ? 1 : Integer.parseInt(tok.substring(st + 1)); String v = st < 0 ? tok : tok.substring(0, st);
                    skip = v.equals("-"); if (!skip) id = Integer.parseInt(v);
                    continue;
                }
                String l = r.readLine();
                if (l == null) { done = true; return null; }
                if (l.isEmpty()) continue;
                t = l.split(" "); x = Integer.parseInt(t[0]); z = Integer.parseInt(t[1]); y = Integer.parseInt(t[2]); ti = 3;
            }
        }
    }
    private void withBuild(CommandSender s, String name, java.util.function.Consumer<Build> then) {
        msg(s, "Downloading §e" + name + "§f...");
        Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
            try { Build b = parse(name, download("builds/" + name + ".mbld.gz")); sync(() -> then.accept(b)); }
            catch (Throwable e) { sync(() -> msg(s, "§cCouldn't get " + name + ": " + e.getMessage())); }
        });
    }
    private void preview(Player p, Build b) {
        int[] bx = b.box();
        msg(p, "§e" + b.title() + "§f: " + (b.count() >= 0 ? b.count() + " blocks, " : "") + (bx[1] - bx[0] + 1) + "×" + (bx[5] - bx[4] + 1) + " wide, y " + bx[2] + "–" + bx[3]
                + ". Showing the outline for 60s. §b/claude build " + b.name() + " §fto place it.");
        // where it is relative to you
        int dx = (bx[0] + bx[1]) / 2 - p.getLocation().getBlockX(), dz = (bx[4] + bx[5]) / 2 - p.getLocation().getBlockZ();
        msg(p, "§7Center is " + (int) Math.hypot(dx, dz) + " blocks away at " + (bx[0] + bx[1]) / 2 + " " + (bx[4] + bx[5]) / 2);
        final int[] t = {0};
        BukkitTask[] h = new BukkitTask[1];
        h[0] = Bukkit.getScheduler().runTaskTimer(this, () -> {
            if (++t[0] > 60 || !p.isOnline()) { h[0].cancel(); return; }
            int step = Math.max(1, Math.max(bx[1] - bx[0], bx[5] - bx[4]) / 60);
            for (int x = bx[0]; x <= bx[1] + 1; x += step) for (int y : new int[]{bx[2], bx[3] + 1}) for (int z : new int[]{bx[4], bx[5] + 1}) p.spawnParticle(Particle.END_ROD, x, y, z, 1, 0, 0, 0, 0);
            for (int z = bx[4]; z <= bx[5] + 1; z += step) for (int y : new int[]{bx[2], bx[3] + 1}) for (int x : new int[]{bx[0], bx[1] + 1}) p.spawnParticle(Particle.END_ROD, x, y, z, 1, 0, 0, 0, 0);
            for (int y = bx[2]; y <= bx[3] + 1; y += Math.max(1, step / 2)) for (int x : new int[]{bx[0], bx[1] + 1}) for (int z : new int[]{bx[4], bx[5] + 1}) p.spawnParticle(Particle.END_ROD, x, y, z, 1, 0, 0, 0, 0);
        }, 0L, 20L);
    }
    /** compact undo record: positions + old states as palette ids */
    static final class Undo {
        World world; int n; int[] xyz = new int[3 * 4096]; int[] st = new int[4096]; final List<BlockData> pal = new ArrayList<>(); final Map<String, Integer> idx = new HashMap<>();
        void add(int x, int y, int z, BlockData old) {
            if (n == st.length) { st = Arrays.copyOf(st, n * 2); xyz = Arrays.copyOf(xyz, n * 6); }
            String k = old.getAsString(); Integer i = idx.get(k); if (i == null) { i = pal.size(); pal.add(old); idx.put(k, i); }
            xyz[3 * n] = x; xyz[3 * n + 1] = y; xyz[3 * n + 2] = z; st[n++] = i;
        }
    }
    private final Deque<Undo> undos = new ArrayDeque<>();
    private boolean fastNext;
    private void place(CommandSender s, World w, Build b) {
        if (job != null) { msg(s, "§cBusy with " + jobName + ". §f/claude stop first."); return; }
        BlockData[] pal = new BlockData[b.pal().size()];
        List<String> unknown = new ArrayList<>();
        for (int i = 0; i < pal.length; i++) { String st = b.pal().get(i); String id = st.contains(":") ? st : "minecraft:" + st;
            try { pal[i] = Bukkit.createBlockData(id); }
            catch (Throwable e) { String alt = Fixer.rename(id); try { if (alt == null) throw e; pal[i] = Bukkit.createBlockData(alt); } catch (Throwable e2) { unknown.add(st); getLogger().warning("Unknown block " + st); } } }
        if (!unknown.isEmpty()) msg(s, "§c" + unknown.size() + " block types don't exist on this server and will be skipped: §7" + String.join(", ", unknown.subList(0, Math.min(8, unknown.size()))));
        if (fastNext && FastPaste.available()) {
            fastNext = false; jobName = "fast build " + b.name(); job = Bukkit.getScheduler().runTaskTimer(this, () -> { }, 20L, 20L);
            msg(s, "Building §e" + b.title() + "§f with FastAsyncWorldEdit (fast mode)...");
            FastPaste.paste(this, w, b, pal, m -> sync(() -> ops(m)), () -> { if (job != null) { job.cancel(); job = null; } });
            return;
        }
        fastNext = false;
        Cursor cur;
        try { cur = new Cursor(b.gz()); } catch (IOException e) { msg(s, "§cBroken build file."); return; }
        Undo old = new Undo(); old.world = w;
        undos.push(old); while (undos.size() > 3) undos.removeLast();
        msg(s, "Building §e" + b.title() + "§f" + (b.count() >= 0 ? " (" + b.count() + " blocks)" : "") + "... §7/claude stop to pause, /claude undo to remove");
        jobName = "build " + b.name();
        long t0 = System.currentTimeMillis(); final long total = Math.max(1, b.count());
        job = Bukkit.getScheduler().runTaskTimer(this, new Runnable() {
            long i = 0; int lastPct = 0;
            public void run() {
                long dl = System.nanoTime() + 40_000_000L;
                try {
                    int[] q;
                    while (System.nanoTime() < dl) {
                        for (int k = 0; k < 512; k++) {
                            q = cur.next();
                            if (q == null) break;
                            i++;
                            BlockData bd = pal[q[3]]; if (bd == null) continue;
                            Block bl = w.getBlockAt(q[0], q[1], q[2]);
                            BlockData cur0 = bl.getBlockData(); if (cur0.equals(bd)) continue;   // already right: skip (fast, and keeps undo small)
                            old.add(q[0], q[1], q[2], cur0);
                            bl.setBlockData(bd, false);
                        }
                        if (cur.done) break;
                    }
                } catch (IOException e) { job.cancel(); job = null; ops("§cBuild file broke halfway: " + e.getMessage()); return; }
                int pct = (int) (100L * i / total);
                if (b.count() > 0 && pct / 10 != lastPct / 10 && pct < 100) { lastPct = pct; ops("§7" + b.title() + ": " + pct + "%"); }
                if (cur.done) { job.cancel(); job = null; ops("§a✔ Built " + b.title() + " §7(" + i + " blocks, " + (System.currentTimeMillis() - t0) / 1000 + "s). §7Finishing touches..."); finish(s, w, old); }
            }
        }, 1L, 1L);
    }
    /** after placing: connect fences/walls/panes, set stair corners, hang loose lanterns on chains, drop floating bits */
    private void finish(CommandSender s, World w, Undo u) {
        Map<String, Integer> n = new TreeMap<>(); jobName = "finishing";
        job = Bukkit.getScheduler().runTaskTimer(this, new Runnable() {
            int pass = 0, i = 0;
            public void run() {
                long dl = System.nanoTime() + 30_000_000L;
                while (System.nanoTime() < dl) {
                    if (i >= u.n) { if (++pass > 1) { job.cancel(); job = null;
                            if (n.isEmpty()) ops("§a✔ " + "Finished, nothing needed fixing."); else { ops("§a✔ Finished. Fixed:"); n.forEach((k, v) -> ops("§7  " + k + ": §f" + v)); } return; }
                        i = 0; }
                    Block b = w.getBlockAt(u.xyz[3 * i], u.xyz[3 * i + 1], u.xyz[3 * i + 2]); i++;
                    if (pass == 0) { String r = Fixer.support(b); if (r != null) n.merge(r, 1, Integer::sum); }
                    else { String r = Fixer.shape(b); if (r != null) n.merge(r, 1, Integer::sum);
                        for (org.bukkit.block.BlockFace f : Fixer.H) { Block o = b.getRelative(f); String r2 = Fixer.shape(o); if (r2 != null) n.merge(r2, 1, Integer::sum); } }
                }
            }
        }, 1L, 1L);
    }
    /** /claude fix <radius>: the same finishing pass over everything around you */
    private void fixArea(Player p, int r) {
        Undo u = new Undo(); u.world = p.getWorld(); Location o = p.getLocation(); World w = p.getWorld();
        int x0 = o.getBlockX() - r, x1 = o.getBlockX() + r, z0 = o.getBlockZ() - r, z1 = o.getBlockZ() + r;
        int y0 = Math.max(w.getMinHeight(), o.getBlockY() - 30), y1 = Math.min(w.getMaxHeight() - 1, o.getBlockY() + 150);
        msg(p, "Looking through the area..."); jobName = "fix scan";
        job = Bukkit.getScheduler().runTaskTimer(this, new Runnable() {
            int x = x0;
            public void run() {
                long dl = System.nanoTime() + 30_000_000L;
                while (System.nanoTime() < dl && x <= x1) { for (int z = z0; z <= z1; z++) for (int y = y0; y <= y1; y++) {
                        Material m = w.getBlockAt(x, y, z).getType(); if (m.isAir() || m.isOccluding()) continue;
                        if (u.n == u.st.length) { u.st = Arrays.copyOf(u.st, u.n * 2); u.xyz = Arrays.copyOf(u.xyz, u.n * 6); }
                        u.xyz[3 * u.n] = x; u.xyz[3 * u.n + 1] = y; u.xyz[3 * u.n + 2] = z; u.n++; }
                    x++; }
                if (x > x1) { job.cancel(); job = null; msg(p, "Checking " + u.n + " blocks..."); finish(p, w, u); }
            }
        }, 1L, 1L);
    }
    private void doUndo(CommandSender s) {
        if (job != null) { msg(s, "§c/claude stop first."); return; }
        if (undos.isEmpty()) { msg(s, "Nothing to undo."); return; }
        Undo u = undos.pop(); World w = u.world != null ? u.world : s instanceof Player p ? p.getWorld() : Bukkit.getWorlds().get(0);
        msg(s, "Undoing " + u.n + " blocks...");
        jobName = "undo";
        job = Bukkit.getScheduler().runTaskTimer(this, new Runnable() {
            int i = u.n - 1;
            public void run() {
                long dl = System.nanoTime() + 40_000_000L;
                while (i >= 0 && System.nanoTime() < dl) { for (int k = 0; k < 64 && i >= 0; k++, i--) w.getBlockAt(u.xyz[3 * i], u.xyz[3 * i + 1], u.xyz[3 * i + 2]).setBlockData(u.pal.get(u.st[i]), false); }
                if (i < 0) { job.cancel(); job = null; msg(s, "§aUndone."); }
            }
        }, 1L, 1L);
    }

    // ================================================================== commands
    @Override public boolean onCommand(CommandSender s, Command c, String l, String[] a) {
        if (!s.hasPermission("claudebridge.use")) { msg(s, "§cNo permission."); return true; }
        String sub = a.length > 0 ? a[0].toLowerCase(Locale.ROOT) : "help";
        switch (sub) {
            case "scan" -> {
                if (!(s instanceof Player p)) { msg(s, "Run this in game where you want the build."); return true; }
                if (job != null) { msg(s, "§cBusy with " + jobName + "."); return true; }
                int r = 80; if (a.length > 1) try { r = Math.max(16, Math.min(1000, Integer.parseInt(a[1]))); } catch (NumberFormatException ignored) { }
                boolean deep = Arrays.stream(a).anyMatch(x -> x.equalsIgnoreCase("deep"));
                String name = a.length > 2 && !a[2].equalsIgnoreCase("deep") ? a[2].toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "") : "area" + (System.currentTimeMillis() / 1000 % 100000);
                scan(p, r, name, deep);
            }
            case "list" -> Bukkit.getScheduler().runTaskAsynchronously(this, () -> {
                try { List<String> b = listBuilds(); sync(() -> msg(s, b.isEmpty() ? "No builds from Claude yet." : "Builds: §e" + String.join("§f, §e", b))); }
                catch (Throwable e) { sync(() -> msg(s, "§cCouldn't reach GitHub: " + e.getMessage())); }
            });
            case "preview" -> { if (a.length < 2 || !(s instanceof Player p)) { msg(s, "/claude preview <name> (in game)"); return true; } withBuild(s, a[1], b -> preview(p, b)); }
            case "build" -> {
                if (a.length < 2) { msg(s, "/claude build <name>"); return true; }
                World w = s instanceof Player p ? p.getWorld() : Bukkit.getWorlds().get(0);
                boolean safe = a.length > 2 && a[2].equalsIgnoreCase("safe");
                if (!safe && !FastPaste.available()) msg(s, "§7Tip: install FastAsyncWorldEdit and builds go many times faster.");
                withBuild(s, a[1], b -> { fastNext = !safe; place(s, w, b); });
            }
            case "undo" -> doUndo(s);
            case "fix" -> { if (!(s instanceof Player p)) { msg(s, "In game only."); return true; } if (job != null) { msg(s, "§cBusy. /claude stop first."); return true; }
                int r = 80; if (a.length > 1) try { r = Math.max(8, Math.min(250, Integer.parseInt(a[1]))); } catch (NumberFormatException ignored) { } fixArea(p, r); }
            case "stop" -> { if (job != null) { job.cancel(); job = null; msg(s, "Stopped " + jobName + ". §7(/claude undo removes what was placed)"); } else msg(s, "Nothing running."); }
            default -> {
                msg(s, "§e/claude scan [radius] [name] [deep] §7- send the terrain around you to Claude (radius 16-1000, default 80, add deep to scan all the way down)");
                msg(s, "§e/claude list §7- builds Claude has made");
                msg(s, "§e/claude preview <name> §7- show where it goes");
                msg(s, "§e/claude build <name> §7- build it   §e/claude undo §7- remove it   §e/claude stop");
            }
        }
        return true;
    }
    @Override public List<String> onTabComplete(CommandSender s, Command c, String l, String[] a) {
        List<String> out = new ArrayList<>();
        if (a.length == 1) for (String o : new String[]{"scan", "list", "preview", "build", "undo", "stop"}) if (o.startsWith(a[0].toLowerCase())) out.add(o);
        if (a.length == 2 && (a[0].equalsIgnoreCase("preview") || a[0].equalsIgnoreCase("build"))) for (String n : seenBuilds) if (n.startsWith(a[1])) out.add(n);
        if (a.length == 2 && a[0].equalsIgnoreCase("scan")) out.addAll(List.of("50", "80", "120", "160"));
        return out;
    }
}
