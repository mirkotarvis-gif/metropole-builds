package me.cosmic.fake;

import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.projectiles.ProjectileSource;
import org.bukkit.util.RayTraceResult;

import java.io.File;
import java.util.*;
import java.util.function.Consumer;

public final class CosmicBots extends JavaPlugin implements Listener, CommandExecutor, TabCompleter {
    final Map<String, Bot> bots = new LinkedHashMap<>();
    final Set<String> pending = new HashSet<>();
    Object voice; final Map<UUID, Object[]> lastHit = new HashMap<>();
    UUID leaderHit(UUID p) { Object[] o = lastHit.get(p); return o == null || ticks - (long) o[1] > 200 ? null : (UUID) o[0]; }
    int thinkEvery = 1; boolean saveSoon; final Map<UUID, List<Bot>> squads = new HashMap<>();
    int spawnGen;
    Store store; Brain brain; PvpCmd pvp; SettingsGui gui; Panel panel;
    /** names of bots that died: never used again */
    final Set<String> graveyard = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    long ticks;
    final Random rnd = new Random();

    @Override public void onEnable() {
        store = new Store(getDataFolder()); store.load(); store.saveAll();
        loadAllowed();
        brain = new Brain(this); pvp = new PvpCmd(this); gui = new SettingsGui(store); panel = new Panel(this); getServer().getPluginManager().registerEvents(panel, this);
        Bukkit.getPluginManager().registerEvents(this, this);
        Bukkit.getPluginManager().registerEvents(gui, this);
        try { File g = new File(getDataFolder(), "graveyard.txt"); if (g.exists()) for (String l : java.nio.file.Files.readAllLines(g.toPath())) if (!l.isBlank()) graveyard.add(l.trim()); } catch (Exception ignored) {}
        getCommand("player").setExecutor(this); getCommand("player").setTabCompleter(this);
        getCommand("pvpbot").setExecutor(pvp); getCommand("pvpbot").setTabCompleter(pvp);
        Bukkit.getScheduler().runTaskTimer(this, this::tick, 1L, 1L);
        Bukkit.getScheduler().runTaskLater(this, this::restore, 60L);
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (Bukkit.getPluginManager().getPlugin("voicechat") == null) { getLogger().info("Simple Voice Chat not found: voice orders off (chat orders still work)."); return; }
            try { if (!Voice.start(this)) getLogger().warning("Couldn't hook into Simple Voice Chat."); } catch (Throwable t) { getLogger().warning("Voice orders off: " + t); }
        }, 40L);
        getLogger().info("CosmicBots 2.5 ready: /player and /pvpbot");
    }
    @Override public void onDisable() { saveBotsNow(); for (Bot b : new ArrayList<>(bots.values())) Nms.remove(b.nms, "Server stopping"); bots.clear(); }

    /** a player by real name, or by the name they show (nicknames) */
    Player findPlayer(String n) {
        Player p = Bukkit.getPlayerExact(n); if (p != null) return p;
        for (Player o : Bukkit.getOnlinePlayers()) {
            String dn = ChatColor.stripColor(o.getDisplayName()), ln = o.getPlayerListName() == null ? null : ChatColor.stripColor(o.getPlayerListName());
            if (n.equalsIgnoreCase(dn) || n.equalsIgnoreCase(ln)) return o;
        }
        return null;
    }
    boolean isBot(Player p) { return bots.containsKey(p.getName().toLowerCase(Locale.ROOT)); }
    Bot bot(String n) { return n == null ? null : bots.get(n.toLowerCase(Locale.ROOT)); }

    // ================================================================= spawn / remove / persistence
    /** spawn a bot; done is called on the main thread with the bot or null */
    void spawn(String name, Location where, GameMode gm, CommandSender tell, Consumer<Bot> done) { spawn(name, where, gm, tell, done, true); }
    void spawn(String name, Location where, GameMode gm, CommandSender tell, Consumer<Bot> done, boolean fresh) {
        if (!name.matches("[A-Za-z0-9_]{3,16}")) { if (tell != null) tell.sendMessage("§cNames are 3-16 letters, numbers or _"); if (done != null) done.accept(null); return; }
        if (bot(name) != null || Bukkit.getPlayerExact(name) != null || pending.contains(name.toLowerCase(Locale.ROOT))) { if (tell != null) tell.sendMessage("§c" + name + " is already online."); if (done != null) done.accept(null); return; }
        if (store.b("safe-spawn")) { where.getChunk().load(); where = safe(where.clone().add(rnd.nextDouble() * 2 - 1, 0, rnd.nextDouble() * 2 - 1)); }
        final Location at = where;
        pending.add(name.toLowerCase(Locale.ROOT));
        final int gen = spawnGen;
        Runnable join = null;
        Consumer<Object> finish = prof -> Bukkit.getScheduler().runTask(this, () -> {
            pending.remove(name.toLowerCase(Locale.ROOT));
            if (gen != spawnGen) { if (done != null) done.accept(null); return; }
            try {
                Object[] r = Nms.join(name, prof, at);
                Bot b = new Bot(name, r[0], (Player) r[1]);
                b.spawnedAt = ticks;
                try { b.p.setViewDistance(3); b.p.setSimulationDistance(3); b.p.setSendViewDistance(2); } catch (Throwable ignored) {}
                b.p.setGameMode(gm == null ? GameMode.SURVIVAL : gm);
                bots.put(name.toLowerCase(Locale.ROOT), b);
                saveBots();
                // give fresh bots a random real-looking nickname + skin (NickPlugin)
                if (fresh && store.b("random-nick") && Bukkit.getPluginManager().isPluginEnabled("NickPlugin"))
                    Bukkit.getScheduler().runTaskLater(this, () -> { if (b.p.isOnline()) Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "randomizenick " + b.name); }, 5L);
                if (done != null) done.accept(b);
            } catch (Throwable t) {
                if (tell != null) tell.sendMessage("§cCouldn't spawn " + name + ": " + t);
                getLogger().severe("spawn " + name + " failed: " + t); t.printStackTrace();
                if (done != null) done.accept(null);
            }
        });
        if (store.b("profile-lagg-fix")) finish.accept(null);
        else Bukkit.getScheduler().runTaskAsynchronously(this, () -> finish.accept(Nms.profile(name)));
    }
    Location safe(Location l) {
        World w = l.getWorld();
        for (int dy = 0; dy <= 12; dy++) for (int sgn : new int[]{-1, 1}) {
            int y = l.getBlockY() + dy * sgn; if (y <= w.getMinHeight() || y >= w.getMaxHeight() - 2) continue;
            Block b = w.getBlockAt(l.getBlockX(), y, l.getBlockZ());
            if (ok(b)) { Location s = l.clone(); s.setY(y); return s; }
            if (dy == 0) break;
        }
        int y = w.getHighestBlockYAt(l.getBlockX(), l.getBlockZ()) + 1;
        Location s = l.clone(); s.setY(y); return s;
    }
    static boolean ok(Block b) {
        Block below = b.getRelative(0, -1, 0);
        return b.isPassable() && !b.isLiquid() && b.getType() != Material.COBWEB && b.getRelative(0, 1, 0).isPassable() && !b.getRelative(0, 1, 0).isLiquid()
                && below.getType().isSolid() && below.getType() != Material.MAGMA_BLOCK && below.getType() != Material.CACTUS;
    }
    void remove(Bot b, String why) {
        b.removing = true;
        bots.remove(b.name.toLowerCase(Locale.ROOT));
        if (store.b("clear-on-remove")) { b.p.getInventory().clear(); }
        Nms.remove(b.nms, why);
        saveBots();
    }
    /** remove every bot, including stuck/ghost fake players the list lost track of */
    int removeAll() {
        int n = 0;
        for (Bot b : new ArrayList<>(bots.values())) { remove(b, "Removed"); n++; }
        for (Player p : new ArrayList<>(Bukkit.getOnlinePlayers())) {
            if (!Nms.isFake(p)) continue;
            try { Nms.remove(Nms.invoke(p, "getHandle"), "Removed"); n++; } catch (Throwable ignored) {}
        }
        bots.clear(); saveBots();
        return n;
    }
    void saveBots() { saveSoon = true; }
    void saveBotsNow() {
        YamlConfiguration y = new YamlConfiguration();
        for (Bot b : bots.values()) { y.set(b.name + ".loc", Store.str(b.p.getLocation())); y.set(b.name + ".home", Store.str(b.home)); if (b.path != null) y.set(b.name + ".path", b.path); y.set(b.name + ".mode", b.p.getGameMode().name()); if (b.skill > 0) y.set(b.name + ".skill", b.skill); y.set(b.name + ".style", b.style.name()); if (!b.targets.isEmpty()) y.set(b.name + ".targets", new ArrayList<>(b.targets)); if (b.forced != null) y.set(b.name + ".forced", b.forced.toString()); }
        try { y.save(new File(getDataFolder(), "bots.yml")); } catch (Exception ignored) {}
    }
    void restore() {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(new File(getDataFolder(), "bots.yml"));
        int i = 0;
        for (String n : y.getKeys(false)) {
            Location l = Store.parse(y.getString(n + ".loc", "")); if (l == null) continue;
            Location home = Store.parse(y.getString(n + ".home", "")); String path = y.getString(n + ".path"); GameMode gm = GameMode.valueOf(y.getString(n + ".mode", "SURVIVAL")); int sk = y.getInt(n + ".skill", -1); List<String> tg = y.getStringList(n + ".targets"); String fo = y.getString(n + ".forced"); Style sty = Style.of(y.getString(n + ".style", ""));
            Bukkit.getScheduler().runTaskLater(this, () -> spawn(n, l, gm, null, b -> { if (b != null) { if (home != null) b.home = home; b.path = path; b.skill = sk; if (sty != null) b.style = sty; b.targets.addAll(tg); try { if (fo != null) b.forced = UUID.fromString(fo); } catch (Exception ignored) {} } }, false), 5L * i++);
        }
        if (i > 0) getLogger().info("Restoring " + i + " bots");
    }

    // ================================================================= tick
    private void tick() {
        ticks++;
        double speed = store.d("move-speed");
        int n = bots.size();
        // performance: with lots of bots, each one thinks less often (movement still runs every tick)
        thinkEvery = Math.max(1, Math.max(store.i("interval"), !store.b("auto-performance") ? 1 : n > 1500 ? 10 : n > 700 ? 6 : n > 300 ? 4 : n > 120 ? 3 : n > 40 ? 2 : 1));
        // who's fighting whom (one pass, shared by every bot instead of each bot scanning all the others)
        squads.clear();
        for (Bot b : bots.values()) if (b.curTarget != null) squads.computeIfAbsent(b.curTarget, k -> new ArrayList<>()).add(b);
        // bots far from every real player go to sleep (no AI, no physics) so wars nobody watches cost nothing
        double sleep = store.d("sleep-distance");
        if (ticks % 20 == 0) {
            List<Location> real = new ArrayList<>();
            for (Player p : Bukkit.getOnlinePlayers()) if (!isBot(p)) real.add(p.getLocation());
            for (Bot b : bots.values()) {
                if (sleep <= 0) { b.asleep = false; continue; }
                boolean near = false; Location l = b.p.getLocation();
                for (Location r : real) if (r.getWorld() == l.getWorld() && r.distanceSquared(l) < sleep * sleep) { near = true; break; }
                b.asleep = !near;
            }
        }
        if (ticks % 20 == 0) { real.clear(); for (Player o : Bukkit.getOnlinePlayers()) if (bot(o.getName()) == null) real.add(o); }
        if (ticks % 20 == 0) { leaderSquad.clear(); for (Bot b : bots.values()) if (b.leader != null && b.squad != null) leaderSquad.put(b.leader.toLowerCase(Locale.ROOT), b.squad); }
        if (saveSoon && ticks % 100 == 0) { saveSoon = false; saveBotsNow(); }
        for (Bot b : new ArrayList<>(bots.values())) {
            try {
                if (!b.p.isOnline()) { bots.remove(b.name.toLowerCase(Locale.ROOT)); continue; }
                if (ticks % 20 == 0) Nms.keepAlive(b.nms);
                if (b.p.isDead() || b.asleep || b.hidden) continue;
                // far from every real player: think less often (nobody sees them, the server breathes)
                if (ticks % 20 == (b.name.hashCode() & 15)) { double m = 1e18; for (Player r : real) if (r.getWorld().equals(b.p.getWorld())) m = Math.min(m, r.getLocation().distanceSquared(b.p.getLocation())); b.lod = m < 64 * 64 ? 0 : m < 160 * 160 ? 1 : 2; }
                boolean think = b.lod == 0 || (ticks + b.name.hashCode()) % (b.lod == 1 ? 3 : 10) == 0;
                boolean manual = !b.acts.isEmpty() || b.manualForward != 0 || b.manualStrafe != 0;
                if (manual) { manual(b); b.forward = b.manualForward; b.strafe = b.manualStrafe; b.jump = b.acts.containsKey("jump") && !b.acts.get("jump").once; }
                else if (think) brain.tick(b, ticks);
                float sneak = b.p.isSneaking() ? 0.3f : 1f;
                Nms.tick(b.nms, (float) (b.forward * speed * sneak), (float) (b.strafe * speed * sneak), b.jump, ticks);
            } catch (Throwable t) { getLogger().warning("bot " + b.name + ": " + t); }
        }
        if (ticks % 10 == 0) for (Store.PathDef pd : store.paths.values()) if (pd.show) showPath(pd);
    }
    void showPath(Store.PathDef pd) {
        for (int i = 0; i < pd.points.size(); i++) {
            Location a = pd.points.get(i); a.getWorld().spawnParticle(Particle.END_ROD, a.clone().add(0, 0.5, 0), 3, 0.1, 0.3, 0.1, 0);
            if (i + 1 < pd.points.size() || pd.loop.equals("circle")) {
                Location c = pd.points.get((i + 1) % pd.points.size()); if (!c.getWorld().equals(a.getWorld())) continue;
                double d = a.distance(c); for (double s = 0; s < d; s += 0.7) a.getWorld().spawnParticle(Particle.HAPPY_VILLAGER, a.clone().add(c.clone().subtract(a).toVector().normalize().multiply(s)).add(0, 0.3, 0), 1, 0, 0, 0, 0);
            }
        }
    }

    // ================================================================= manual (/player) actions
    void manual(Bot b) {
        for (Map.Entry<String, Bot.Act> e : new ArrayList<>(b.acts.entrySet())) {
            Bot.Act ac = e.getValue();
            if (e.getKey().equals("attack") && b.mining != null) { if (mine(b) && ac.once) b.acts.remove("attack"); continue; }
            if (--ac.left > 0) continue;
            ac.left = ac.interval;
            try {
                switch (e.getKey()) {
                    case "attack" -> { attackOnce(b); if (ac.once && b.mining == null) b.acts.remove("attack"); }
                    case "use" -> { Nms.use(b.nms, b.p); if (ac.once) b.acts.remove("use"); }
                    case "jump" -> { if (ac.once) { if (Nms.onGround(b.nms)) Nms.jumpNow(b.nms); b.acts.remove("jump"); } }
                    case "drop" -> { b.p.dropItem(false); if (ac.once) b.acts.remove("drop"); }
                    case "dropstack" -> { b.p.dropItem(true); if (ac.once) b.acts.remove("dropstack"); }
                    default -> {}
                }
            } catch (Throwable t) { getLogger().warning("action " + e.getKey() + ": " + t); b.acts.remove(e.getKey()); }
        }
    }
    void attackOnce(Bot b) {
        Location eye = b.p.getEyeLocation();
        RayTraceResult r = eye.getWorld().rayTraceEntities(eye, eye.getDirection(), 3.0, e -> !e.equals(b.p));
        if (r != null && r.getHitEntity() != null) { b.p.attack(r.getHitEntity()); b.p.swingMainHand(); return; }
        Block t = b.p.getTargetBlockExact(5);
        if (t != null && !t.isEmpty() && !t.isLiquid()) { b.mining = t; b.progress = 0; return; }
        b.p.swingMainHand();
    }
    boolean mine(Bot b) {
        Block t = b.p.getTargetBlockExact(5);
        if (t == null || b.mining == null || !t.getLocation().equals(b.mining.getLocation()) || t.isEmpty()) { b.mining = null; return false; }
        b.progress += t.getBreakSpeed(b.p);
        if (ticks % 4 == 0) b.p.swingMainHand();
        if (b.progress >= 1f) { b.p.breakBlock(t); b.mining = null; b.progress = 0; return true; }
        return false;
    }

    // ================================================================= /player (Carpet style)
    /** only these players (plus the console) may use the bot commands; edit plugins/CosmicBots/allowed.txt to change */
    final Set<String> allowed = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
    void loadAllowed() {
        File f = new File(getDataFolder(), "allowed.txt");
        try {
            if (!f.exists()) { getDataFolder().mkdirs(); java.nio.file.Files.write(f.toPath(), List.of("MirkoJK", "ThatOneBlood", "ThatOneFearBlood")); }
            allowed.clear(); for (String l : java.nio.file.Files.readAllLines(f.toPath())) if (!l.isBlank() && !l.startsWith("#")) allowed.add(l.trim());
        } catch (Exception e) { allowed.addAll(List.of("MirkoJK", "ThatOneBlood", "ThatOneFearBlood")); }
        if (allowed.add("_Mirkoo")) try { java.nio.file.Files.writeString(f.toPath(), "\n_Mirkoo\n", java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND); } catch (Exception ignored) { }
    }
    boolean allowed(CommandSender s) { return !(s instanceof Player p) || allowed.contains(p.getName()) || p.hasPermission("cosmicbots.use"); }

    @Override public boolean onCommand(CommandSender s, Command cmd, String label, String[] a) {
        if (!allowed(s)) { s.sendMessage(ChatColor.RED + "You can't use bot commands."); return true; }
        if (a.length == 0 || a[0].equalsIgnoreCase("list")) { s.sendMessage("§eBots: §f" + (bots.isEmpty() ? "none" : String.join(", ", bots.keySet()))); return true; }
        String name = a[0];
        if (a.length < 2) { s.sendMessage("§c/player " + name + " <spawn|kill|stop|attack|use|jump|look|turn|move|sneak|unsneak|sprint|unsprint|drop|dropStack|swapHands|hotbar>"); return true; }
        String act = a[1].toLowerCase(Locale.ROOT);
        if (act.equals("spawn")) { spawnCmd(s, name, Arrays.copyOfRange(a, 2, a.length)); return true; }
        Bot b = bot(name);
        if (b == null) { s.sendMessage("§c" + name + " is not a bot."); return true; }
        try {
            switch (act) {
                case "kill" -> { remove(b, "Killed"); s.sendMessage("§aRemoved " + b.name); }
                case "stop" -> { b.acts.clear(); b.manualForward = b.manualStrafe = 0; b.mining = null; b.p.setSneaking(false); b.p.setSprinting(false); s.sendMessage("§a" + b.name + " stopped."); }
                case "attack", "use", "jump", "drop", "dropstack" -> { b.acts.put(act, mode(a, 2)); if (act.equals("attack")) b.mining = null; }
                case "look" -> look(b, a);
                case "turn" -> { String d = a.length > 2 ? a[2].toLowerCase(Locale.ROOT) : "back"; rot(b, b.p.getLocation().getYaw() + (d.equals("left") ? -90 : d.equals("right") ? 90 : 180), b.p.getLocation().getPitch()); }
                case "move" -> { String d = a.length > 2 ? a[2].toLowerCase(Locale.ROOT) : "stop"; b.manualForward = d.equals("forward") ? 1 : d.equals("backward") ? -1 : 0; b.manualStrafe = d.equals("left") ? 1 : d.equals("right") ? -1 : 0; }
                case "sneak" -> b.p.setSneaking(true);
                case "unsneak" -> b.p.setSneaking(false);
                case "sprint" -> b.p.setSprinting(true);
                case "unsprint" -> b.p.setSprinting(false);
                case "swaphands" -> { PlayerInventory inv = b.p.getInventory(); ItemStack m = inv.getItemInMainHand(), o = inv.getItemInOffHand(); inv.setItemInMainHand(o); inv.setItemInOffHand(m); }
                case "hotbar" -> b.p.getInventory().setHeldItemSlot(Math.max(1, Math.min(9, Integer.parseInt(a[2]))) - 1);
                default -> s.sendMessage("§cUnknown action " + act);
            }
        } catch (Exception e) { s.sendMessage("§cThat didn't work: " + e.getMessage()); }
        return true;
    }
    Bot.Act mode(String[] a, int i) {
        if (a.length <= i) return new Bot.Act(true, 1);
        String m = a[i].toLowerCase(Locale.ROOT);
        if (m.equals("continuous")) return new Bot.Act(false, 1);
        if (m.equals("interval") && a.length > i + 1) return new Bot.Act(false, Integer.parseInt(a[i + 1]));
        return new Bot.Act(true, 1);
    }
    void look(Bot b, String[] a) {
        if (a.length < 3) return;
        Location l = b.p.getLocation();
        switch (a[2].toLowerCase(Locale.ROOT)) {
            case "north" -> rot(b, 180, 0); case "south" -> rot(b, 0, 0);
            case "east" -> rot(b, -90, 0); case "west" -> rot(b, 90, 0);
            case "up" -> rot(b, l.getYaw(), -90); case "down" -> rot(b, l.getYaw(), 90);
            case "at" -> brain.face(b, new Location(l.getWorld(), Double.parseDouble(a[3]) + 0.5, Double.parseDouble(a[4]) + 0.5, Double.parseDouble(a[5]) + 0.5), 360);
            default -> rot(b, Float.parseFloat(a[2]), a.length > 3 ? Float.parseFloat(a[3]) : 0);
        }
    }
    void spawnCmd(CommandSender s, String name, String[] a) {
        Location at = s instanceof Player pl ? pl.getLocation() : Bukkit.getWorlds().get(0).getSpawnLocation();
        World world = at.getWorld(); double x = at.getX(), y = at.getY(), z = at.getZ(); float yaw = at.getYaw(), pitch = at.getPitch(); GameMode gm = GameMode.SURVIVAL;
        try {
            for (int i = 0; i < a.length; i++) switch (a[i].toLowerCase(Locale.ROOT)) {
                case "at" -> { x = coord(a[++i], x); y = coord(a[++i], y); z = coord(a[++i], z); }
                case "facing" -> { yaw = Float.parseFloat(a[++i]); pitch = Float.parseFloat(a[++i]); }
                case "in" -> { String v = a[++i]; try { gm = GameMode.valueOf(v.toUpperCase(Locale.ROOT)); } catch (IllegalArgumentException e) { World w = Bukkit.getWorld(v); if (w != null) world = w; } }
                case "survival", "creative", "adventure", "spectator" -> gm = GameMode.valueOf(a[i].toUpperCase(Locale.ROOT));
                default -> {}
            }
        } catch (Exception e) { s.sendMessage("§cUsage: /player " + name + " spawn [at x y z] [facing yaw pitch] [in gamemode]"); return; }
        Location where = new Location(world, x, y, z, yaw, pitch);
        s.sendMessage("§7Spawning " + name + "...");
        spawn(name, where, gm, s, b -> { if (b != null) s.sendMessage("§a" + name + " joined."); });
    }
    static void rot(Bot b, float yaw, float pitch) { Nms.rotate(b.nms, yaw, pitch); }
    static double coord(String v, double base) { return v.startsWith("~") ? base + (v.length() > 1 ? Double.parseDouble(v.substring(1)) : 0) : Double.parseDouble(v); }

    @Override public List<String> onTabComplete(CommandSender s, Command c, String label, String[] a) {
        if (!allowed(s)) return new ArrayList<>();
        List<String> out = new ArrayList<>();
        if (a.length == 1) { out.addAll(bots.keySet()); out.add("list"); }
        else if (a.length == 2) out.addAll(List.of("spawn", "kill", "stop", "attack", "use", "jump", "look", "turn", "move", "sneak", "unsneak", "sprint", "unsprint", "drop", "dropStack", "swapHands", "hotbar"));
        else if (a.length == 3) switch (a[1].toLowerCase(Locale.ROOT)) {
            case "attack", "use", "jump", "drop", "dropstack" -> out.addAll(List.of("once", "continuous", "interval"));
            case "look" -> out.addAll(List.of("north", "south", "east", "west", "up", "down", "at"));
            case "turn" -> out.addAll(List.of("left", "right", "back"));
            case "move" -> out.addAll(List.of("forward", "backward", "left", "right", "stop"));
            case "spawn" -> out.addAll(List.of("at", "facing", "in"));
            default -> {}
        }
        String last = a[a.length - 1].toLowerCase(Locale.ROOT);
        out.removeIf(x -> !x.toLowerCase(Locale.ROOT).startsWith(last));
        return out;
    }

    // ================================================================= events
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onDamage(EntityDamageByEntityEvent e) {
        Entity src = e.getDamager();
        if (src instanceof Projectile pr) { ProjectileSource ps = pr.getShooter(); if (ps instanceof Entity en) src = en; }
        if (src instanceof Player hp && e.getEntity() instanceof LivingEntity && bot(hp.getName()) == null) lastHit.put(hp.getUniqueId(), new Object[]{e.getEntity().getUniqueId(), ticks});
        if (!(e.getEntity() instanceof Player victim)) return;
        if (src instanceof Player sp && !sp.equals(victim)) { String sa = squadOf(sp), sv = squadOf(victim); if (sa != null && sa.equalsIgnoreCase(sv)) { e.setCancelled(true); return; } }
        if (src instanceof Player att && !store.b("friendly-fire") && store.sameFaction(att.getName(), victim.getName()) && !att.equals(victim)) { e.setCancelled(true); return; }
        Bot b = bot(victim.getName());
        // teamwork: bots on the same team don't hurt each other (sweeps, arrows, carts) unless one was told to attack the other
        if (b != null && src instanceof Player att && !att.equals(victim) && store.b("teamwork") && !store.b("target-bots")) {
            Bot ab = bot(att.getName());
            if (ab != null && brain.team(ab, b) && !victim.getUniqueId().equals(ab.forced) && ab.targets.stream().noneMatch(x -> x.equalsIgnoreCase(victim.getName()))) { e.setCancelled(true); return; }
        }
        if (b != null && src instanceof LivingEntity le && !le.equals(victim) && store.b("revenge")) { b.revenge = le.getUniqueId(); b.revengeAt = ticks; }
    }
    @EventHandler(priority = EventPriority.MONITOR)
    public void onDeath(PlayerDeathEvent e) {
        Bot b = bot(e.getEntity().getName()); if (b == null) return;
        b.revenge = null; b.blocking = false; b.antiMace = false; b.stunAt = -1; b.tapTicks = 0; b.eatTicks = 0; // targets + /pvpbot attack are kept
        if (ticks - b.spawnedAt < 200) getLogger().warning("Bot " + b.name + " died right after spawning: " + e.getDeathMessage());
        b.diedAt = ticks;
        bury(b);
        if (store.b("bot-leave-on-death")) { Bukkit.getScheduler().runTaskLater(this, () -> { if (!b.removing) remove(b, "Died"); }, 1L); return; }
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (b.removing || bot(b.name) != b || !b.p.isOnline()) return; // removed meanwhile: don't bring it back
            try { b.p.spigot().respawn(); } catch (Throwable ignored) {}
            Player np = Bukkit.getPlayer(b.p.getUniqueId());
            if (np != null) { b.p = np; try { b.nms = Nms.invoke(np, "getHandle"); } catch (Throwable ignored) {} }
            b.spawnedAt = ticks;
        }, 20L);
    }
    // ================================================================ leader orders in chat (hidden)
    static final Set<String> ORDERS = Set.of("attack", "charge", "kill", "destroy", "retreat", "fall", "back", "follow", "form", "regroup", "stop", "hold", "scatter", "guard", "defend", "protect", "spread", "tighten", "pearl", "wind", "formation", "rows", "row", "go", "move", "there", "come", "here", "stay", "freeze", "hide", "vanish", "appear", "show", "heal", "eat", "jump", "sneak", "crouch", "look", "line", "wall", "surround", "dance", "cheer", "push", "mine", "dig", "sprint", "walk", "calm", "rage", "watch", "stare");
    static final Map<String, String> NUM = new HashMap<>();
    static { String[] n = {"zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty"};
        for (int i = 1; i < n.length; i++) NUM.put(n[i], "" + i); NUM.put("thirty", "30"); NUM.put("forty", "40"); NUM.put("fifty", "50"); NUM.put("for", "4"); NUM.put("to", "2"); NUM.put("too", "2"); }
    boolean isLeader(UUID id) { Player p = Bukkit.getPlayer(id); if (p == null) return false; for (Bot b : bots.values()) if (p.getName().equalsIgnoreCase(b.leader)) return true; return false; }
    /** "squad one destroy", "squad1 attack cinder crest", "retreat". returns false if no order word */
    boolean spoken(Player p, String text) {
        String[] w = text.toLowerCase(Locale.ROOT).replaceAll("[!?.,]", " ").trim().split("\\s+");
        String squad = null; int i = 0;
        if (w.length > 1 && w[0].equals("squad")) { squad = "squad" + NUM.getOrDefault(w[1], w[1]); i = 2; }
        else if (w.length > 0 && w[0].matches("squad\\d+")) { squad = w[0]; i = 1; }
        else {   // a named squad said first ("cinder crest destroy")
            Set<String> names = new HashSet<>(); for (Bot b : bots.values()) if (b.squad != null) names.add(b.squad.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", ""));
            StringBuilder acc = new StringBuilder();
            for (int k = 0; k < w.length - 1; k++) { acc.append(w[k]); if (names.contains(acc.toString())) { squad = acc.toString(); i = k + 1; break; } }
        }
        for (int k = i; k < w.length; k++) if (w[k].matches("rows?|formation|wide|per")) {   // "formation five per row", "rows of eight"
            String[] f2 = new String[w.length - i + 1]; f2[0] = "formation"; System.arraycopy(w, i, f2, 1, w.length - i); order(p, f2, squad); return true; }
        String[] said = Arrays.copyOfRange(w, i, w.length);
        String[] it = understand(said);
        if (it != null) { order(p, it, squad); return true; }
        while (i < w.length && !ORDERS.contains(w[i])) i++;
        if (i >= w.length) return false;
        order(p, Arrays.copyOfRange(w, i, w.length), squad);
        return true;
    }
    /** talk normally: "we need to escape guys, let's leave through this tunnel, follow me" -> follow.
     *  checked top to bottom, the first rule that matches wins */
    static final String[][] SENSE = {
        {"hide", "hide", "vanish", "disappear", "invisible", "go dark", "out of sight"},
        {"appear", "appear", "show yourselves", "show up", "come out", "reveal", "unhide"},
        {"wind", "wind charge", "wind", "launch", "fly up", "out of the hole", "out of this hole", "boost"},
        {"pearl", "pearl", "teleport to"},
        {"heal", "heal", "eat", "gap", "gapple", "apple", "golden", "food", "regen"},
        {"line", "line up", "in a line", "make a wall", "wall up", "shoulder"},
        {"follow", "follow me", "with me", "on me", "this way", "stick together", "stay close", "escape", "leave", "tunnel", "come here", "come to me", "get over here", "regroup", "form up", "let's go", "lets go", "move out", "come on"},
        {"retreat", "retreat", "fall back", "run away", "back off", "pull back", "flee", "get out", "abort", "disengage"},
        {"guard", "guard", "defend", "protect", "cover me", "watch my back", "bodyguard", "keep me safe"},
        {"scatter", "scatter", "split up", "everyone split", "break formation"},
        {"stay", "stop", "wait", "stay", "hold", "freeze", "don't move", "dont move", "stand still", "camp", "hold position"},
        {"attack", "attack", "kill", "get him", "get them", "get her", "charge", "fight", "go for", "rush", "push", "surround", "focus", "slay", "murder", "take them", "take him", "beat"},
        {"destroy", "destroy", "dig", "mine", "break", "tear down", "grief", "wreck", "demolish", "blow up", "flatten", "level it"},
        {"go", "go there", "go to", "over there", "move there", "that way", "move to", "walk there", "head there", "go over"},
        {"rage", "rage", "berserk", "go crazy", "no mercy", "go all in", "all in", "full send"},
        {"calm", "calm", "chill", "relax", "easy", "careful"},
        {"walk", "walk", "slow down", "quiet", "quietly", "sneaky"},
        {"sprint", "sprint", "hurry", "faster", "run fast", "speed up", "quick"},
        {"watch", "watch", "stare", "stare at", "look at me", "watch me", "look at him", "eyes on me"},
        {"look", "look", "look at", "eyes on", "face"},
        {"jump", "jump"}, {"dance", "dance", "party"}, {"cheer", "cheer", "celebrate", "salute", "we won", "victory"},
        {"sneak", "sneak", "crouch", "shift"},
        {"spread", "spread out", "more space", "spread"}, {"tighten", "tighten", "closer together", "tight"},
    };
    String[] understand(String[] w) {
        String s = " " + String.join(" ", w) + " ";
        // a name in the sentence = who to go after ("can you guys kill cinder crest", "get mangonugget")
        String name = null; String joined = String.join("", w);
        for (Player o : Bukkit.getOnlinePlayers()) { String n = o.getName().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", ""); if (n.length() >= 3 && joined.contains(n) && bot(o.getName()) == null) { name = o.getName(); break; } }
        if (name == null) for (Bot b : bots.values()) if (b.squad != null) { String n = b.squad.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", ""); if (n.length() >= 3 && joined.contains(n)) { name = b.squad.replace(" ", ""); break; } }
        if (name == null) for (String f : store.factions.keySet()) { String n = f.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", ""); if (n.length() >= 3 && joined.contains(n)) { name = f.replace(" ", ""); break; } }
        for (String[] r : SENSE) for (int k = 1; k < r.length; k++) if (s.contains(" " + r[k] + " ") || r[k].contains(" ") && s.contains(r[k])) {
            String o = r[0];
            if (o.equals("destroy") && name != null) o = "attack";            // "destroy cinder crest" = fight them
            if (o.equals("attack") && name != null) return new String[]{"attack", name};
            return new String[]{o};
        }
        return null;
    }
    @EventHandler(priority = EventPriority.LOWEST) public void onOrder(io.papermc.paper.event.player.AsyncChatEvent e) {
        Player p = e.getPlayer(); if (!isLeader(p.getUniqueId())) return;
        String text = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(e.originalMessage());
        String low = text.toLowerCase(Locale.ROOT).replaceAll("[!?.,]", " ").trim(); String[] w = low.split("\\s+");
        // "bots ...", "guys ...", "army ..." = talk to them normally, anything after it is an order
        if (w.length > 1 && w[0].matches("bots|guys|boys|army|team|everyone|soldiers")) { e.setCancelled(true); String rest = low.substring(w[0].length()).trim(); Bukkit.getScheduler().runTask(this, () -> { if (!spoken(p, rest)) p.sendActionBar(ChatColor.RED + "They didn't understand: " + ChatColor.WHITE + rest); }); return; }
        boolean any = false; for (String x : w) if (ORDERS.contains(x)) { any = true; break; }
        if (!any) return;
        e.setCancelled(true);
        Bukkit.getScheduler().runTask(this, () -> spoken(p, text));
    }
    final Random rnd2 = new Random();
    void order(Player p, String[] w, String squad) {
        List<Bot> mine = new ArrayList<>(); for (Bot b : bots.values()) if (p.getName().equalsIgnoreCase(b.leader) && b.p.isOnline() && (squad == null || b.squad != null && b.squad.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "").equals(squad.replaceAll("[^a-z0-9]", "")))) mine.add(b);
        if (mine.isEmpty()) { p.sendActionBar(ChatColor.RED + "No bots follow you" + (squad != null ? " in " + squad : "")); return; }
        String rest = w.length > 1 ? String.join("", Arrays.copyOfRange(w, 1, w.length)) : "";
        org.bukkit.util.RayTraceResult rt = p.getWorld().rayTraceBlocks(p.getEyeLocation(), p.getEyeLocation().getDirection(), 120);
        Location look = rt != null && rt.getHitBlock() != null ? rt.getHitBlock().getLocation().add(0.5, 1, 0.5) : null;
        long until = ticks + 20L * 60;
        for (Bot b : mine) b.tgtNext = 0;
        mine.sort(Comparator.comparing(x -> x.name)); for (int i = 0; i < mine.size(); i++) { mine.get(i).lineIdx = i; mine.get(i).lineN = mine.size(); }
        for (Bot b : mine) {
            Runnable apply = () -> { if (!b.p.isOnline()) return; switch (w[0]) {
                case "attack", "charge", "kill", "surround", "push" -> {
                    b.mode = null; b.targets.clear(); b.forced = null;
                    if (!rest.isEmpty()) {
                        for (Bot o : bots.values()) if (o.squad != null && o.squad.replace(" ", "").equalsIgnoreCase(rest)) b.targets.add(o.name);
                        Store.Faction f = null; for (String k : store.factions.keySet()) if (k.replace(" ", "").equalsIgnoreCase(rest)) f = store.factions.get(k);
                        if (f != null) for (String m : f.members) b.targets.add(m);
                        if (b.targets.isEmpty()) { Player o = findPlayer(w[1]); if (o == null) o = findPlayer(rest); if (o != null) b.targets.add(o.getName()); }
                    } else {
                        Entity hit = null; double bd = 1e9;
                        for (Entity en : p.getNearbyEntities(60, 30, 60)) { if (!(en instanceof LivingEntity) || en == p || bot(en.getName()) != null && p.getName().equalsIgnoreCase(bot(en.getName()).leader)) continue;
                            org.bukkit.util.Vector to = en.getLocation().add(0, 1, 0).toVector().subtract(p.getEyeLocation().toVector()); double ang = to.angle(p.getEyeLocation().getDirection());
                            if (ang < 0.2 && to.length() < bd) { bd = to.length(); hit = en; } }
                        if (hit != null) b.forced = hit.getUniqueId();
                    }
                }
                case "destroy" -> { b.mode = "destroy"; b.digSpot = null; b.modeSpot = look != null ? look : p.getLocation(); b.modeUntil = until; b.targets.clear(); b.forced = null; }
                case "retreat", "fall", "back" -> { b.mode = "retreat"; b.modeUntil = ticks + 20L * 30; b.targets.clear(); b.forced = null; b.revenge = null; }
                case "follow", "form", "regroup", "come", "here" -> { b.mode = null; b.targets.clear(); b.forced = null; b.revenge = null; }
                case "stop", "hold", "stay", "freeze" -> { b.mode = "hold"; b.modeSpot = b.p.getLocation(); b.modeUntil = Long.MAX_VALUE / 4; b.targets.clear(); b.forced = null; }
                case "scatter" -> { b.mode = "scatter"; b.modeSpot = null; b.modeUntil = ticks + 20L * 8; }
                case "guard", "defend", "protect" -> { b.mode = "guard"; b.modeUntil = until * 10; b.targets.clear(); b.forced = null; }
                case "spread" -> b.spread = Math.min(4, b.spread * 1.5);
                case "tighten" -> b.spread = Math.max(0.5, b.spread / 1.5);
                case "wind" -> {   // everyone wind-charges themselves up and toward the leader, each at their own moment
                    Bukkit.getScheduler().runTaskLater(this, () -> { if (!b.p.isOnline() || b.p.isDead() || b.hidden) return;
                        World bw = b.p.getWorld(); Location bl = b.p.getLocation();
                        bw.playSound(bl, Sound.ENTITY_WIND_CHARGE_WIND_BURST, 1f, 0.9f + (float) Math.random() * 0.3f); bw.spawnParticle(Particle.GUST_EMITTER_SMALL, bl, 1);
                        org.bukkit.util.Vector tw = p.getWorld().equals(bw) ? p.getLocation().toVector().subtract(bl.toVector()).setY(0) : new org.bukkit.util.Vector();
                        if (tw.lengthSquared() > 0) tw.normalize().multiply(0.45 + Math.random() * 0.3);
                        b.p.setVelocity(tw.setY(1.25 + Math.random() * 0.3)); }, (long) (Math.random() * 14));
                }
                case "formation", "rows", "row" -> {
                    int cols = 0; for (String x : w) { String d = NUM.getOrDefault(x, x); if (d.matches("\\d+")) { cols = Integer.parseInt(d); break; } }
                    if (cols <= 0) cols = 5; cols = Math.min(cols, 60);
                    int i = b.lineIdx, r = i / cols, c = i % cols; double sp = 2.0 * Math.max(0.6, b.spread);
                    b.offRight = (c - (cols - 1) / 2.0) * sp; b.offBack = 3 + r * sp; b.mode = null; b.targets.clear(); b.forced = null;
                }
                case "go", "move", "there" -> { b.mode = "goto"; b.modeSpot = look != null ? look : p.getLocation(); b.modeUntil = until * 10; b.targets.clear(); b.forced = null; }
                case "hide", "vanish" -> hide(b, true);
                case "appear", "show" -> hide(b, false);
                case "heal", "eat" -> { b.mode = "heal"; b.modeUntil = ticks + 20L * 4; }
                case "jump" -> { if ("jump".equals(b.mode)) b.mode = null; else { b.mode = "jump"; b.modeUntil = ticks + 20L * 600; } }
                case "sneak", "crouch" -> b.p.setSneaking(!b.p.isSneaking());
                case "watch", "stare" -> { Player o = rest.isEmpty() ? null : findPlayer(rest); if (o == null && w.length > 1) o = findPlayer(w[w.length - 1]); b.watch = (o != null ? o : p).getName(); b.mode = "watch"; b.modeSpot = b.p.getLocation(); b.modeUntil = Long.MAX_VALUE / 4; b.targets.clear(); b.forced = null; }
                case "look" -> { b.mode = "look"; b.modeSpot = look != null ? look : p.getEyeLocation().add(p.getEyeLocation().getDirection().multiply(20)); b.modeUntil = ticks + 20L * 4; }
                case "line", "wall" -> { b.mode = "line"; b.modeUntil = until * 10; }
                case "dance" -> { b.mode = "dance"; b.modeUntil = ticks + 20L * 6; }
                case "cheer" -> { b.mode = "cheer"; b.modeUntil = ticks + 20L * 3; }
                case "mine", "dig" -> { b.mode = "destroy"; b.digSpot = null; b.modeSpot = look != null ? look : p.getLocation(); b.modeUntil = until; b.targets.clear(); b.forced = null; }
                case "sprint" -> b.walkOnly = false;
                case "walk" -> b.walkOnly = true;
                case "calm" -> b.rage = false;
                case "rage" -> { b.rage = true; b.mode = null; }
            }
            };
            long dly = (w[0].equals("hide") || w[0].equals("vanish") || w[0].equals("appear") || w[0].equals("show")) ? 0 : b.react + rnd2.nextInt(12);
            if (dly <= 0) apply.run(); else Bukkit.getScheduler().runTaskLater(this, apply, dly);
        }
        p.sendActionBar(ChatColor.GOLD + w[0].toUpperCase(Locale.ROOT) + ChatColor.GRAY + " → " + mine.size() + " bots" + (squad != null ? " (" + squad + ")" : ""));
        if (w[0].equals("pearl") && look != null) {
            ItemStack fake = pearlHorn(mine.size(), null); org.bukkit.event.player.PlayerInteractEvent ev = new org.bukkit.event.player.PlayerInteractEvent(p, org.bukkit.event.block.Action.RIGHT_CLICK_AIR, fake, null, org.bukkit.block.BlockFace.UP);
            onHorn(ev);
        }
    }
    // ================================================================ pearl horn
    final NamespacedKey HORN = new NamespacedKey(this, "pearl_horn"), HORN_SQ = new NamespacedKey(this, "pearl_horn_squad");
    ItemStack pearlHorn(int n, String squad) {
        ItemStack it = new ItemStack(Material.GOAT_HORN); org.bukkit.inventory.meta.ItemMeta m = it.getItemMeta();
        m.getPersistentDataContainer().set(HORN, org.bukkit.persistence.PersistentDataType.INTEGER, n);
        if (squad != null) m.getPersistentDataContainer().set(HORN_SQ, org.bukkit.persistence.PersistentDataType.STRING, squad);
        it.setItemMeta(m); return it;
    }
    @EventHandler public void onHorn(org.bukkit.event.player.PlayerInteractEvent e) {
        if (!e.getAction().isRightClick() || e.getItem() == null || !e.getItem().hasItemMeta()) return;
        var pdc = e.getItem().getItemMeta().getPersistentDataContainer();
        Integer n = pdc.get(HORN, org.bukkit.persistence.PersistentDataType.INTEGER); if (n == null) return;
        String squad = pdc.get(HORN_SQ, org.bukkit.persistence.PersistentDataType.STRING);
        Player p = e.getPlayer(); if (!allowed(p)) return;
        org.bukkit.util.RayTraceResult rt = p.getWorld().rayTraceBlocks(p.getEyeLocation(), p.getEyeLocation().getDirection(), 200);
        if (rt == null || rt.getHitBlock() == null) return;
        Location spot = rt.getHitBlock().getLocation().add(0.5, 1, 0.5);
        List<Bot> pick = new ArrayList<>();
        for (Bot b : bots.values()) {
            if (!b.p.isOnline() || b.p.isDead() || !b.p.getWorld().equals(p.getWorld())) continue;
            if (squad != null ? squad.equalsIgnoreCase(b.squad) : p.getName().equalsIgnoreCase(b.leader)) pick.add(b);
        }
        if (pick.isEmpty() && squad == null) for (Bot b : bots.values()) if (b.p.isOnline() && !b.p.isDead() && b.p.getWorld().equals(p.getWorld())) pick.add(b);
        pick.sort(Comparator.comparingDouble(b -> b.p.getLocation().distanceSquared(p.getLocation())));
        World w = p.getWorld();
        w.playSound(spot, Sound.ENTITY_ENDER_DRAGON_GROWL, 2f, 1.4f);
        for (int i = 0; i < Math.min(n, pick.size()); i++) { Bot b = pick.get(i); final int k = i;
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (!b.p.isOnline() || b.p.isDead()) return;
                if (b.hidden) hide(b, false);
                // orbital strike: ring 0 = 1 pearl, ring j = 6j pearls, every ring drops together straight down
                int ring = 0, left = k; while (left >= Math.max(1, 6 * ring)) { left -= Math.max(1, 6 * ring); ring++; }
                int inRing = Math.max(1, 6 * ring); double ang = 2 * Math.PI * left / inRing + ring * 0.3, r = ring * 1.8;
                Location sky = spot.clone().add(Math.cos(ang) * r, 90, Math.sin(ang) * r);
                org.bukkit.entity.EnderPearl pe = w.spawn(sky, org.bukkit.entity.EnderPearl.class);
                pe.setShooter(b.p); pe.setGravity(false); pe.setVelocity(new org.bukkit.util.Vector(0, -3.0, 0));
                w.spawnParticle(Particle.PORTAL, sky, 20, 0.2, 0.2, 0.2, 0.2);
                if (left == 0) { w.playSound(spot, Sound.ENTITY_TNT_PRIMED, 2f, 0.6f + ring * 0.05f); w.spawnParticle(Particle.END_ROD, spot.clone().add(0, 2, 0), 40, r * 0.5 + 0.2, 1.5, r * 0.5 + 0.2, 0.02); }
            }, ringOf(k) * 6L);
        }
    }
    static int ringOf(int k) { int ring = 0; while (k >= Math.max(1, 6 * ring)) { k -= Math.max(1, 6 * ring); ring++; } return ring; }
    final Map<String, String> leaderSquad = new HashMap<>(); final List<Player> real = new ArrayList<>();
    /** the squad a player is in: a bot's own squad, or the squad a real player leads */
    String squadOf(Player p) { Bot b = bot(p.getName()); return b != null ? b.squad : leaderSquad.get(p.getName().toLowerCase(Locale.ROOT)); }
    /** vanish a bot: gone from the world and tab for everyone, but still online. it wakes up when a horn calls it */
    void hide(Bot b, boolean h) {
        b.hidden = h;
        for (Player o : Bukkit.getOnlinePlayers()) if (o != b.p) { if (h) o.hidePlayer(this, b.p); else o.showPlayer(this, b.p); }
        b.p.setInvulnerable(h); b.p.setCollidable(!h);
        if (h) { b.forward = 0; b.strafe = 0; b.jump = false; b.curTarget = null; }
        // park them deep under the map so nick / nametag plugins can't show their names either
        if (h) { b.hideFrom = b.p.getLocation(); Location deep = b.hideFrom.clone(); deep.setY(b.p.getWorld().getMinHeight() + 5); b.p.teleport(deep); }
        else if (b.hideFrom != null) { if (b.p.getLocation().getY() < b.p.getWorld().getMinHeight() + 10) b.p.teleport(b.hideFrom); b.hideFrom = null; }
    }
    @EventHandler public void onJoinHide(org.bukkit.event.player.PlayerJoinEvent e) { for (Bot b : bots.values()) if (b.hidden && b.p != e.getPlayer()) e.getPlayer().hidePlayer(this, b.p); }
    @EventHandler public void onQuit(PlayerQuitEvent e) {
        Bot b = bot(e.getPlayer().getName());
        if (b != null && !b.removing) getLogger().warning("Bot " + b.name + " left on its own (" + e.getReason() + ")");
        bots.remove(e.getPlayer().getName().toLowerCase(Locale.ROOT));
    }
    /** bots never get kicked (timeouts, spam, flying checks...). Our own /pvpbot remove doesn't go through kicks. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onKick(org.bukkit.event.player.PlayerKickEvent e) {
        Bot b = bot(e.getPlayer().getName());
        if (b == null || b.removing) return;
        String why = org.bukkit.ChatColor.stripColor(e.getReason() == null ? "" : e.getReason()).toLowerCase(Locale.ROOT);
        boolean automatic = why.contains("timed out") || why.contains("timeout") || why.contains("flying") || why.contains("spam") || why.contains("too quickly")
                || why.contains("idle") || why.contains("invalid") || why.contains("illegal") || why.contains("keep") || why.isBlank();
        if (!automatic) { b.removing = true; return; } // /kick, death-kick plugins etc. work normally
        e.setCancelled(true);
        if (ticks - b.lastKickLog > 200) { b.lastKickLog = ticks; getLogger().info("Blocked a kick for bot " + b.name + ": " + org.bukkit.ChatColor.stripColor(e.getReason())); }
    }
    /** no cramming deaths when lots of bots stand together, and no suffocation/fall damage right after spawning */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onHurt(org.bukkit.event.entity.EntityDamageEvent e) {
        if (!(e.getEntity() instanceof Player p)) return;
        Bot b = bot(p.getName()); if (b == null) return;
        var c = e.getCause();
        if (c == org.bukkit.event.entity.EntityDamageEvent.DamageCause.CRAMMING) { e.setCancelled(true); return; }
        if (ticks - b.spawnedAt < 100 && c != org.bukkit.event.entity.EntityDamageEvent.DamageCause.ENTITY_ATTACK && c != org.bukkit.event.entity.EntityDamageEvent.DamageCause.ENTITY_SWEEP_ATTACK && c != org.bukkit.event.entity.EntityDamageEvent.DamageCause.PROJECTILE && c != org.bukkit.event.entity.EntityDamageEvent.DamageCause.KILL) e.setCancelled(true);
    }
    /** vanilla undoes melee knockback on players (their client is supposed to apply it). Bots have no client, so we apply it. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onKnockback(EntityDamageByEntityEvent e) {
        if (!store.b("knockback") || !(e.getEntity() instanceof Player v) || !(e.getDamager() instanceof Player a)) return;
        Bot b = bot(v.getName()); if (b == null) return;
        var c = e.getCause();
        if (c != org.bukkit.event.entity.EntityDamageEvent.DamageCause.ENTITY_ATTACK && c != org.bukkit.event.entity.EntityDamageEvent.DamageCause.ENTITY_SWEEP_ATTACK) return;
        double ax = a.getLocation().getX(), az = a.getLocation().getZ(); float yaw = a.getLocation().getYaw();
        boolean sprint = a.isSprinting() && c == org.bukkit.event.entity.EntityDamageEvent.DamageCause.ENTITY_ATTACK;
        int kb = a.getInventory().getItemInMainHand().getEnchantmentLevel(org.bukkit.enchantments.Enchantment.KNOCKBACK);
        Bukkit.getScheduler().runTask(this, () -> brain.knockback(b, ax, az, yaw, sprint, kb));
    }

    // ================================================================= names
    static final String[] A = {"Dark", "Shadow", "Crimson", "Frost", "Storm", "Iron", "Night", "Blaze", "Void", "Silent", "Swift", "Ghost", "Wolf", "Raven", "Steel", "Ash"};
    static final String[] B = {"Blade", "Hunter", "Knight", "Fang", "Strike", "Reaper", "Slayer", "Archer", "Rider", "Walker", "Edge", "Claw", "Storm", "Heart", "Born", "Bane"};
    void saveGraveyard() { try { java.nio.file.Files.write(new File(getDataFolder(), "graveyard.txt").toPath(), new ArrayList<>(graveyard)); } catch (Exception ignored) {} }
    /** remember a dead bot's name and nickname so no bot ever gets them again */
    void bury(Bot b) {
        if (!store.b("graveyard")) return;
        graveyard.add(b.name);
        String nick = ChatColor.stripColor(b.p.getDisplayName());
        if (nick != null && !nick.isBlank() && !nick.equalsIgnoreCase(b.name)) {
            graveyard.add(nick);
            if (Bukkit.getPluginManager().isPluginEnabled("NickPlugin")) Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "randomizenick bury " + nick);
        }
        saveGraveyard();
    }
    String randomName() {
        for (int k = 0; k < 50; k++) {
            String n = store.b("special-names") ? A[rnd.nextInt(A.length)] + B[rnd.nextInt(B.length)] + (rnd.nextInt(3) == 0 ? "" + rnd.nextInt(100) : "") : "Bot" + (1000 + rnd.nextInt(9000));
            if (n.length() <= 16 && bot(n) == null && Bukkit.getPlayerExact(n) == null && !pending.contains(n.toLowerCase(Locale.ROOT)) && !graveyard.contains(n)) return n;
        }
        return "Bot" + System.nanoTime() % 100000;
    }
}
