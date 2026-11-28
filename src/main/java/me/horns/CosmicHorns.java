package me.horns;

import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Goat;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDropItemEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.world.LootGenerateEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.MusicInstrumentMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;

/** Adds 8 new goat horns through a bundled datapack (instruments) + resource pack (sounds/textures). */
public final class CosmicHorns extends JavaPlugin implements Listener, TabExecutor {
    private final List<String> horns = new ArrayList<>();
    private static final Set<String> SCREAMING = Set.of("dread", "abyss", "howl", "siren");

    @Override public void onEnable() {
        saveDefaultConfig();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(getResource("horns.txt"), StandardCharsets.UTF_8))) {
            r.lines().map(String::trim).filter(s -> !s.isEmpty()).forEach(horns::add);
        } catch (IOException e) { getLogger().severe("horns.txt missing"); }
        boolean fresh = installDatapack();
        int found = (int) horns.stream().filter(h -> instrument(h) != null).count();
        if (found < horns.size())
            getLogger().warning((fresh ? "Installed the Cosmic Horns datapack. " : "") + "Only " + found + "/" + horns.size()
                    + " horns are loaded: RESTART the server once so Minecraft loads the new horns.");
        else getLogger().info("All " + found + " new goat horns are loaded.");
        getServer().getPluginManager().registerEvents(this, this);
        PluginCommand c = getCommand("horns"); if (c != null) { c.setExecutor(this); c.setTabCompleter(this); }
    }

    /** copies the datapack into the main world's datapacks folder. returns true if it was new or changed */
    private boolean installDatapack() {
        World w = Bukkit.getWorlds().get(0);
        Path dir = w.getWorldFolder().toPath().resolve("datapacks").resolve("cosmic_horns");
        boolean changed = false;
        List<String> files = new ArrayList<>(List.of("pack.mcmeta", "data/minecraft/tags/instrument/goat_horns.json",
                "data/minecraft/tags/instrument/regular_goat_horns.json", "data/minecraft/tags/instrument/screaming_goat_horns.json"));
        for (String h : horns) files.add("data/cosmic/instrument/" + h + ".json");
        for (String f : files) {
            try (InputStream in = getResource("datapack/" + f)) {
                if (in == null) continue;
                byte[] data = in.readAllBytes();
                Path out = dir.resolve(f);
                if (Files.exists(out) && Arrays.equals(Files.readAllBytes(out), data)) continue;
                Files.createDirectories(out.getParent()); Files.write(out, data); changed = true;
            } catch (IOException e) { getLogger().severe("Couldn't write datapack file " + f + ": " + e.getMessage()); }
        }
        return changed;
    }

    private MusicInstrument instrument(String horn) {
        try {
            return RegistryAccess.registryAccess().getRegistry(RegistryKey.INSTRUMENT).get(new NamespacedKey("cosmic", horn));
        } catch (Throwable t) { return null; }
    }

    private List<String> loaded() { return horns.stream().filter(h -> instrument(h) != null).collect(Collectors.toList()); }

    public ItemStack horn(String name) {
        MusicInstrument mi = instrument(name);
        if (mi == null) return null;
        ItemStack it = new ItemStack(Material.GOAT_HORN);
        MusicInstrumentMeta m = (MusicInstrumentMeta) it.getItemMeta();
        m.setInstrument(mi); it.setItemMeta(m);
        return it;
    }

    private String random(boolean screaming) {
        List<String> pool = loaded().stream().filter(h -> SCREAMING.contains(h) == screaming).collect(Collectors.toList());
        if (pool.isEmpty()) pool = loaded();
        return pool.isEmpty() ? null : pool.get(ThreadLocalRandom.current().nextInt(pool.size()));
    }

    // goats ramming a block can drop one of the new horns (screaming goats drop the scary ones)
    @EventHandler(ignoreCancelled = true)
    public void onGoatDrop(EntityDropItemEvent e) {
        if (!(e.getEntity() instanceof Goat g)) return;
        if (e.getItemDrop().getItemStack().getType() != Material.GOAT_HORN) return;
        if (ThreadLocalRandom.current().nextDouble() >= getConfig().getDouble("goat-drop-chance", 0.5)) return;
        String h = random(g.isScreaming()); if (h == null) return;
        ItemStack it = horn(h); if (it != null) e.getItemDrop().setItemStack(it);
    }

    // and they show up in some structure chests
    @EventHandler(ignoreCancelled = true)
    public void onLoot(LootGenerateEvent e) {
        String k = e.getLootTable().getKey().getKey();
        if (!(k.contains("pillager_outpost") || k.contains("ancient_city") || k.contains("woodland_mansion") || k.contains("trial_chambers/reward"))) return;
        if (ThreadLocalRandom.current().nextDouble() >= getConfig().getDouble("chest-chance", 0.35)) return;
        String h = random(ThreadLocalRandom.current().nextBoolean()); if (h == null) return;
        ItemStack it = horn(h); if (it != null) e.getLoot().add(it);
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        String url = getConfig().getString("resource-pack-url", "");
        if (url == null || url.isBlank()) return;
        String sha = getConfig().getString("resource-pack-sha1", "");
        byte[] hash = null;
        if (sha != null && sha.length() == 40) { hash = new byte[20]; for (int i = 0; i < 20; i++) hash[i] = (byte) Integer.parseInt(sha.substring(i * 2, i * 2 + 2), 16); }
        e.getPlayer().setResourcePack(url, hash, "Cosmic Horns: new goat horn sounds", getConfig().getBoolean("resource-pack-required", false));
    }

    @Override public boolean onCommand(CommandSender s, Command c, String l, String[] a) {
        if (a.length == 0 || a[0].equalsIgnoreCase("list")) {
            List<String> ok = loaded();
            s.sendMessage(ChatColor.GOLD + "Cosmic horns (" + ok.size() + "/" + horns.size() + " loaded): " + ChatColor.WHITE
                    + horns.stream().map(h -> (ok.contains(h) ? ChatColor.GREEN : ChatColor.RED) + h).collect(Collectors.joining(ChatColor.GRAY + ", ")));
            if (ok.size() < horns.size()) s.sendMessage(ChatColor.RED + "Restart the server once so the new horns load.");
            return true;
        }
        if (a[0].equalsIgnoreCase("give") && a.length >= 2) {
            Player p = Bukkit.getPlayerExact(a[1]);
            if (p == null) { s.sendMessage(ChatColor.RED + "Player not online."); return true; }
            String which = a.length >= 3 ? a[2].toLowerCase() : "random";
            List<String> give = which.equals("all") ? loaded() : List.of(which.equals("random") ? Objects.requireNonNullElse(random(ThreadLocalRandom.current().nextBoolean()), "") : which);
            int n = 0;
            for (String h : give) { ItemStack it = horn(h); if (it != null) { p.getInventory().addItem(it).values().forEach(x -> p.getWorld().dropItem(p.getLocation(), x)); n++; } }
            s.sendMessage(n > 0 ? ChatColor.GREEN + "Gave " + n + " horn(s) to " + p.getName() + "." : ChatColor.RED + "Unknown horn (or not loaded yet). Try /horns list");
            return true;
        }
        s.sendMessage(ChatColor.GRAY + "/horns list | /horns give <player> <horn|random|all>");
        return true;
    }

    @Override public List<String> onTabComplete(CommandSender s, Command c, String l, String[] a) {
        if (a.length == 1) return filter(List.of("list", "give"), a[0]);
        if (a.length == 2 && a[0].equalsIgnoreCase("give")) return null;
        if (a.length == 3 && a[0].equalsIgnoreCase("give")) { List<String> o = new ArrayList<>(horns); o.add("random"); o.add("all"); return filter(o, a[2]); }
        return List.of();
    }
    private static List<String> filter(List<String> o, String p) { return o.stream().filter(x -> x.startsWith(p.toLowerCase())).collect(Collectors.toList()); }
}
