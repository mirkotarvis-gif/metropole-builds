package me.cosmic.voice;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import javax.sound.sampled.TargetDataLine;
import java.util.List;

/** settings: microphone, talk key, mic test, extra words, show text */
public class VoiceScreen extends Screen {
    final Screen parent; final CosmicVoice v = CosmicVoice.I;
    Button micB, keyB, testB, showB; EditBox words; boolean waitKey; volatile String level; volatile boolean testing;

    public VoiceScreen(Screen parent) { super(Component.literal("CosmicVoice")); this.parent = parent; }

    String micName() { String m = v.cfg.getProperty("mic", ""); return m.isEmpty() ? "Default" : m; }
    static String keyName(int k) { String n = GLFW.glfwGetKeyName(k, 0); if (n != null) return n.toUpperCase(); return k == GLFW.GLFW_KEY_CAPS_LOCK ? "CAPS LOCK" : "key " + k; }

    String modeLabel() { return v.cfg.getProperty("mode").equals("toggle") ? "Listening: Toggle (tap to start, tap to send)" : "Listening: Hold to talk"; }
    String undLabel() { return v.cfg.getProperty("understand").equals("commands") ? "Hears: only command words (most accurate)" : "Hears: anything you say (talk normally)"; }
    String onLabel() { return Boolean.parseBoolean(v.cfg.getProperty("enabled")) ? "Voice orders: §aON" : "Voice orders: §cOFF"; }
    @Override protected void init() {
        int x = width / 2 - 150, y = height / 4;
        micB = addRenderableWidget(Button.builder(Component.literal("Mic: " + micName()), b -> {
            List<String> ms = CosmicVoice.mics(); ms.add(0, "");
            int i = ms.indexOf(v.cfg.getProperty("mic", "")); v.cfg.setProperty("mic", ms.get((i + 1) % ms.size()));
            b.setMessage(Component.literal("Mic: " + micName()));
        }).bounds(x, y, 300, 20).build());
        testB = addRenderableWidget(Button.builder(Component.literal("Test mic (talk for 3 sec)"), b -> test()).bounds(x, y + 24, 300, 20).build());
        keyB = addRenderableWidget(Button.builder(Component.literal("Talk key: " + keyName(v.key)), b -> { waitKey = true; b.setMessage(Component.literal("> press a key <")); }).bounds(x, y + 48, 300, 20).build());
        showB = addRenderableWidget(Button.builder(Component.literal("Show what I said: " + v.cfg.getProperty("show-text")), b -> {
            v.cfg.setProperty("show-text", String.valueOf(!Boolean.parseBoolean(v.cfg.getProperty("show-text"))));
            b.setMessage(Component.literal("Show what I said: " + v.cfg.getProperty("show-text")));
        }).bounds(x, y + 72, 300, 20).build());
        addRenderableWidget(Button.builder(Component.literal(modeLabel()), b -> {
            v.cfg.setProperty("mode", v.cfg.getProperty("mode").equals("toggle") ? "hold" : "toggle"); b.setMessage(Component.literal(modeLabel())); }).bounds(x, y - 48, 300, 20).build());
        addRenderableWidget(Button.builder(Component.literal(undLabel()), b -> {
            v.cfg.setProperty("understand", v.cfg.getProperty("understand").equals("commands") ? "anything" : "commands"); b.setMessage(Component.literal(undLabel())); }).bounds(x, y - 72, 300, 20).build());
        addRenderableWidget(Button.builder(Component.literal(onLabel()), b -> {
            v.cfg.setProperty("enabled", String.valueOf(!Boolean.parseBoolean(v.cfg.getProperty("enabled")))); b.setMessage(Component.literal(onLabel())); }).bounds(x, y - 24, 300, 20).build());
        words = new EditBox(font, x, y + 100, 300, 20, Component.literal("Extra words"));
        words.setMaxLength(1000); words.setValue(v.cfg.getProperty("extra-words", ""));
        addRenderableWidget(words);
        addRenderableWidget(Button.builder(Component.literal("↑ extra words: squad + player names, comma separated"), b -> {}).bounds(x, y + 122, 300, 20).build()).active = false;
        addRenderableWidget(Button.builder(Component.literal("Done"), b -> onClose()).bounds(x, y + 154, 300, 20).build());
    }

    void test() {
        if (testing) return; testing = true; level = "listening...";
        Thread t = new Thread(() -> {
            int peak = 0;
            try { TargetDataLine line = v.openMic(); line.open(CosmicVoice.FMT); line.start(); byte[] buf = new byte[3200]; long end = System.currentTimeMillis() + 3000;
                while (System.currentTimeMillis() < end) { int n = line.read(buf, 0, buf.length); int max = 0;
                    for (int i = 0; i + 1 < n; i += 2) max = Math.max(max, Math.abs((short) ((buf[i + 1] << 8) | (buf[i] & 0xff))));
                    peak = Math.max(peak, max); level = "level " + "|".repeat(Math.min(30, max * 30 / 32768)); }
                line.stop(); line.close();
                level = peak < 600 ? "heard nothing, pick another mic" : "works! peak " + (peak * 100 / 32768) + "%";
            } catch (Throwable e) { level = "can't open this mic"; }
            testing = false;
        }, "CosmicVoice-test"); t.setDaemon(true); t.start();
    }

    @Override public void tick() {
        super.tick();
        if (level != null) testB.setMessage(Component.literal("Test mic: " + level));
        if (waitKey) { long w = GLFW.glfwGetCurrentContext();
            for (int k = 32; k <= GLFW.GLFW_KEY_LAST; k++) if (GLFW.glfwGetKey(w, k) == GLFW.GLFW_PRESS) {
                if (k != GLFW.GLFW_KEY_ESCAPE) v.cfg.setProperty("key", String.valueOf(k));
                waitKey = false; v.save(); keyB.setMessage(Component.literal("Talk key: " + keyName(v.key))); break; } }
    }

    @Override public void onClose() {
        v.cfg.setProperty("extra-words", words.getValue()); v.save();
        minecraft.setScreen(parent);
    }
}
