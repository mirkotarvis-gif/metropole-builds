package me.cosmic.fake;

import de.maxhenkel.voicechat.api.BukkitVoicechatService;
import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent;
import de.maxhenkel.voicechat.api.opus.OpusDecoder;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.vosk.LibVosk;
import org.vosk.LogLevel;
import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.*;
import java.net.URL;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** Leader voice orders through Simple Voice Chat, recognised offline with Vosk ("squad one destroy", "attack cinder crest"). */
final class Voice implements VoicechatPlugin {
    static final String MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip";
    final CosmicBots pl; VoicechatApi api; volatile Model model;
    final ExecutorService exec = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "cosmicbots-voice"); t.setDaemon(true); return t; });
    final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    static final class Session { OpusDecoder dec; Recognizer rec; long last; }

    Voice(CosmicBots pl) { this.pl = pl; }

    static boolean start(CosmicBots pl) {
        BukkitVoicechatService svc = Bukkit.getServer().getServicesManager().load(BukkitVoicechatService.class);
        if (svc == null) return false;
        Voice v = new Voice(pl); svc.registerPlugin(v); v.loadModel();
        pl.voice = v;
        Executors.newSingleThreadScheduledExecutor(r -> { Thread t = new Thread(r, "cosmicbots-voice-timer"); t.setDaemon(true); return t; })
                .scheduleAtFixedRate(v::flushIdle, 200, 200, TimeUnit.MILLISECONDS);
        return true;
    }

    @Override public String getPluginId() { return "cosmicbots"; }
    @Override public void initialize(VoicechatApi api) { this.api = api; }
    @Override public void registerEvents(EventRegistration r) { r.registerEvent(MicrophonePacketEvent.class, this::onMic); }

    void loadModel() {
        exec.execute(() -> {
            try {
                LibVosk.setLogLevel(LogLevel.WARNINGS);
                File dir = new File(pl.getDataFolder(), "voice-model");
                File marker = new File(dir, "am");
                if (!findModelRoot(dir).exists() || !new File(findModelRoot(dir), "am").exists()) {
                    pl.getLogger().info("Downloading the voice model (~40 MB, one time)...");
                    dir.mkdirs();
                    try (ZipInputStream z = new ZipInputStream(new BufferedInputStream(new URL(MODEL_URL).openStream()))) {
                        ZipEntry e;
                        while ((e = z.getNextEntry()) != null) {
                            File out = new File(dir, e.getName());
                            if (!out.getCanonicalPath().startsWith(dir.getCanonicalPath())) continue;
                            if (e.isDirectory()) { out.mkdirs(); continue; }
                            out.getParentFile().mkdirs(); Files.copy(z, out.toPath(), StandardCopyOption.REPLACE_EXISTING);
                        }
                    }
                }
                model = new Model(findModelRoot(dir).getAbsolutePath());
                pl.getLogger().info("Voice orders ready: leaders can talk to their squads in Simple Voice Chat.");
            } catch (Throwable t) { pl.getLogger().warning("Voice orders disabled, couldn't load the voice model: " + t); }
        });
    }
    static File findModelRoot(File dir) {
        File[] subs = dir.listFiles(File::isDirectory);
        if (subs != null) for (File f : subs) if (new File(f, "am").exists()) return f;
        return dir;
    }

    /** words the recogniser may hear: order words, numbers, squad names */
    String grammar() {
        Set<String> w = new LinkedHashSet<>(List.of("squad", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
                "attack", "charge", "kill", "destroy", "retreat", "fall", "back", "follow", "form", "up", "regroup", "stop", "hold", "scatter",
                "guard", "defend", "protect", "spread", "out", "tighten", "pearl", "wind", "formation", "row", "rows", "per", "wide", "of", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty", "thirty", "forty", "fifty", "go", "move", "there", "come", "here", "stay", "freeze", "hide", "vanish", "appear", "show", "heal", "eat", "jump", "sneak", "crouch", "look", "line", "wall", "surround", "dance", "cheer", "push", "mine", "dig", "sprint", "walk", "calm", "rage", "all", "everyone"));
        for (Bot b : pl.bots.values()) if (b.squad != null) for (String p : b.squad.toLowerCase(Locale.ROOT).split("[^a-z]+")) if (!p.isEmpty()) w.add(p);
        for (String f : pl.store.factions.keySet()) for (String p : f.toLowerCase(Locale.ROOT).split("[^a-z]+")) if (!p.isEmpty()) w.add(p);
        for (Player o : Bukkit.getOnlinePlayers()) { String n = o.getName().toLowerCase(Locale.ROOT).replaceAll("[^a-z]", ""); if (n.length() >= 3 && pl.bot(o.getName()) == null) w.add(n); }
        StringBuilder sb = new StringBuilder("[");
        for (String x : w) sb.append('"').append(x).append("\",");
        return sb.append("\"[unk]\"]").toString();
    }

    void onMic(MicrophonePacketEvent e) {
        if (model == null || e.getSenderConnection() == null) return;
        UUID id = e.getSenderConnection().getPlayer().getUuid();
        if (!pl.isLeader(id)) return;
        byte[] opus = e.getPacket().getOpusEncodedData();
        exec.execute(() -> {
            try {
                Session s = sessions.computeIfAbsent(id, k -> new Session());
                if (s.dec == null) s.dec = api.createDecoder();
                if (s.rec == null) s.rec = new Recognizer(model, 16000f, grammar());
                s.last = System.currentTimeMillis();
                short[] pcm = opus.length == 0 ? new short[960] : s.dec.decode(opus);
                short[] down = new short[pcm.length / 3];
                for (int i = 0; i < down.length; i++) down[i] = (short) ((pcm[i * 3] + pcm[i * 3 + 1] + pcm[i * 3 + 2]) / 3);
                if (s.rec.acceptWaveForm(down, down.length)) heard(id, s.rec.getResult());
            } catch (Throwable ignored) { }
        });
    }
    void flushIdle() {
        long now = System.currentTimeMillis();
        for (Map.Entry<UUID, Session> en : sessions.entrySet()) {
            Session s = en.getValue();
            if (s.rec != null && now - s.last > 500) {
                UUID id = en.getKey();
                exec.execute(() -> { try { if (s.rec != null) { heard(id, s.rec.getFinalResult()); s.rec.close(); s.rec = null; } } catch (Throwable ignored) { } });
            }
        }
    }
    void heard(UUID id, String json) {
        int i = json.indexOf("\"text\""); if (i < 0) return;
        int a = json.indexOf('"', json.indexOf(':', i) + 1), b = json.indexOf('"', a + 1); if (a < 0 || b < 0) return;
        String text = json.substring(a + 1, b).replace("[unk]", "").trim();
        if (text.isEmpty()) return;
        Bukkit.getScheduler().runTask(pl, () -> { Player p = Bukkit.getPlayer(id); if (p != null) pl.spoken(p, text); });
    }
}
