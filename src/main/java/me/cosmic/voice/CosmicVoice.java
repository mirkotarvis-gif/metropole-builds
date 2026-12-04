package me.cosmic.voice;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;
import org.vosk.Model;
import org.vosk.Recognizer;

import javax.sound.sampled.*;
import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** Hold the talk key (Caps Lock by default), say an order, let go: the words go to the server as /pb voice ... */
public class CosmicVoice implements ClientModInitializer {
    static CosmicVoice I;
    static final String MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip";
    static final List<String> WORDS = List.of("squad", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
            "attack", "charge", "kill", "destroy", "retreat", "fall", "back", "follow", "form", "up", "regroup", "stop", "hold", "scatter",
            "guard", "defend", "protect", "spread", "out", "tighten", "pearl", "wind", "formation", "row", "rows", "per", "wide", "of", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty", "thirty", "forty", "fifty", "go", "move", "there", "come", "here", "stay", "freeze", "hide", "vanish", "appear", "show", "heal", "eat", "jump", "sneak", "crouch", "look", "line", "wall", "surround", "dance", "cheer", "push", "mine", "dig", "sprint", "walk", "calm", "rage", "all", "everyone", "me");
    Path dir; Properties cfg = new Properties(); int key = GLFW.GLFW_KEY_CAPS_LOCK;
    volatile Model model; volatile boolean loading, talking; boolean wasDown; Thread mic; volatile String result;

    @Override public void onInitializeClient() {
        I = this;
        dir = FabricLoader.getInstance().getConfigDir().resolve("cosmicvoice");
        try { Files.createDirectories(dir); } catch (IOException ignored) {}
        Path cf = dir.resolve("cosmicvoice.properties");
        try { if (Files.exists(cf)) try (Reader r = Files.newBufferedReader(cf)) { cfg.load(r); } } catch (IOException ignored) {}
        cfg.putIfAbsent("key", String.valueOf(GLFW.GLFW_KEY_CAPS_LOCK));
        cfg.putIfAbsent("extra-words", "cinder crest");
        cfg.putIfAbsent("show-text", "true");
        cfg.putIfAbsent("mic", "");
        cfg.putIfAbsent("mode", "hold");
        cfg.putIfAbsent("understand", "anything");
        cfg.putIfAbsent("enabled", "true");
        save();
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    void save() {
        try { key = Integer.parseInt(cfg.getProperty("key").trim()); } catch (Exception ignored) {}
        try (Writer w = Files.newBufferedWriter(dir.resolve("cosmicvoice.properties"))) { cfg.store(w, "key = GLFW key code (280 = caps lock). mic = microphone name (empty = default). extra-words = squad / player names, comma separated"); } catch (IOException ignored) {}
    }
    static final AudioFormat FMT = new AudioFormat(16000f, 16, 1, true, false);
    /** every microphone the PC has */
    static List<String> mics() {
        List<String> out = new ArrayList<>(); DataLine.Info want = new DataLine.Info(TargetDataLine.class, FMT);
        for (Mixer.Info mi : AudioSystem.getMixerInfo()) try { if (AudioSystem.getMixer(mi).isLineSupported(want)) out.add(mi.getName()); } catch (Exception ignored) {}
        return out;
    }
    TargetDataLine openMic() throws LineUnavailableException {
        String name = cfg.getProperty("mic", "");
        if (!name.isEmpty()) for (Mixer.Info mi : AudioSystem.getMixerInfo()) if (mi.getName().equals(name)) try { return AudioSystem.getTargetDataLine(FMT, mi); } catch (Exception ignored) {}
        return AudioSystem.getTargetDataLine(FMT);
    }
    void say(Minecraft mc, String s) { if (mc.player != null) mc.player.displayClientMessage(Component.literal(s), true); }

    void tick(Minecraft mc) {
        if (result != null) {
            String r = result; result = null;
            if (!r.isBlank() && mc.player != null) {
                if (Boolean.parseBoolean(cfg.getProperty("show-text"))) say(mc, "§a🎤 §f" + r);
                mc.player.connection.sendCommand("pb voice " + r);
            } else say(mc, "§7🎤 didn't hear anything");
        }
        if (mc.player == null) return;
        long win = GLFW.glfwGetCurrentContext(); if (win == 0) return;
        boolean down = mc.screen == null && GLFW.glfwGetKey(win, key) == GLFW.GLFW_PRESS;
        if (!Boolean.parseBoolean(cfg.getProperty("enabled"))) { talking = false; wasDown = down; return; }
        if (cfg.getProperty("mode").equals("toggle")) {   // tap to start listening, tap again to send
            if (down && !wasDown) { if (!talking) start(mc); else talking = false; }
        } else {
            if (down && !talking) start(mc);
            else if (!down && talking) talking = false;   // the mic thread sees this and sends the result
        }
        wasDown = down;
    }

    void start(Minecraft mc) {
        if (model == null) { if (!loading) loadModel(mc); else say(mc, "§eCosmicVoice: still downloading the speech model..."); return; }
        if (mic != null && mic.isAlive()) return;
        talking = true; say(mc, "§a🎤 listening...");
        String grammar = grammar(mc);
        mic = new Thread(() -> listen(grammar), "CosmicVoice-mic"); mic.setDaemon(true); mic.start();
    }

    String grammar(Minecraft mc) {
        Set<String> w = new LinkedHashSet<>(WORDS);
        for (String x : cfg.getProperty("extra-words", "").toLowerCase(Locale.ROOT).split("[^a-z]+")) if (!x.isEmpty()) w.add(x);
        if (mc.level != null) for (var p : mc.level.players()) { String n = p.getName().getString().toLowerCase(Locale.ROOT).replaceAll("[^a-z]", ""); if (n.length() >= 3) w.add(n); }
        StringBuilder sb = new StringBuilder("[");
        for (String x : w) sb.append('"').append(x).append("\",");
        return sb.append("\"[unk]\"]").toString();
    }

    void listen(String grammar) {
        AudioFormat fmt = new AudioFormat(16000f, 16, 1, true, false);
        try (Recognizer rec = cfg.getProperty("understand").equals("commands") ? new Recognizer(model, 16000f, grammar) : new Recognizer(model, 16000f)) {
            TargetDataLine line = openMic(); line.open(fmt); line.start();
            byte[] buf = new byte[3200];
            try { while (talking) { int n = line.read(buf, 0, buf.length); if (n > 0) rec.acceptWaveForm(buf, n); } }
            finally { line.stop(); line.close(); }
            result = text(rec.getFinalResult());
        } catch (Throwable t) { result = ""; System.err.println("[CosmicVoice] mic error: " + t); }
    }

    static String text(String json) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"text\"\\s*:\\s*\"([^\"]*)\"").matcher(json);
        return m.find() ? m.group(1).replace("[unk]", "").trim() : "";
    }

    void loadModel(Minecraft mc) {
        loading = true;
        Path md = dir.resolve("model");
        if (!Files.isDirectory(md)) say(mc, "§eCosmicVoice: downloading the speech model (~40 MB), one time only...");
        Thread t = new Thread(() -> {
            try {
                if (!Files.isDirectory(md)) {
                    Path zip = dir.resolve("model.zip");
                    HttpClient c = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.ALWAYS).build();
                    c.send(HttpRequest.newBuilder(URI.create(MODEL_URL)).build(), HttpResponse.BodyHandlers.ofFile(zip));
                    Path tmp = dir.resolve("model_tmp");
                    try (ZipInputStream z = new ZipInputStream(Files.newInputStream(zip))) {
                        for (ZipEntry e; (e = z.getNextEntry()) != null; ) {
                            String name = e.getName(); int cut = name.indexOf('/'); if (cut < 0) continue; name = name.substring(cut + 1); if (name.isEmpty()) continue;
                            Path out = tmp.resolve(name).normalize(); if (!out.startsWith(tmp)) continue;
                            if (e.isDirectory()) Files.createDirectories(out); else { Files.createDirectories(out.getParent()); Files.copy(z, out, StandardCopyOption.REPLACE_EXISTING); }
                        }
                    }
                    Files.move(tmp, md); Files.deleteIfExists(zip);
                }
                model = new Model(md.toString());
                mc.execute(() -> say(mc, "§aCosmicVoice ready: hold the talk key and give an order"));
            } catch (Throwable e) {
                System.err.println("[CosmicVoice] model error: " + e);
                mc.execute(() -> say(mc, "§cCosmicVoice: couldn't load the speech model (" + e.getMessage() + ")"));
            } finally { loading = false; }
        }, "CosmicVoice-model");
        t.setDaemon(true); t.start();
    }
}
