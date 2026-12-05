package me.wear;

import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.inventory.*;
import org.bukkit.inventory.*;
import org.bukkit.inventory.meta.*;
import org.bukkit.plugin.java.JavaPlugin;

import java.util.*;

/** /wear: a GUI showing armor + hotbar items. Click to wear an item down. Left +10%, right -10%, shift = 1%, middle/drop = random. */
public class WearDown extends JavaPlugin implements Listener {
    final Map<UUID, UUID> target = new HashMap<>();
    final Random rnd = new Random();
    static final String TITLE = "Wear down items";

    @Override public void onEnable() { getCommand("wear").setExecutor(this); getServer().getPluginManager().registerEvents(this, this); }

    @Override public boolean onCommand(CommandSender s, Command c, String l, String[] a) {
        if (!(s instanceof Player p)) { s.sendMessage("In game only."); return true; }
        Player t = a.length > 0 ? Bukkit.getPlayerExact(a[0]) : p;
        if (t == null) { p.sendMessage(ChatColor.RED + "Player not online."); return true; }
        target.put(p.getUniqueId(), t.getUniqueId()); open(p, t); return true;
    }

    // slots in the GUI -> slots in the player inventory
    static final int[] GUI = {1, 2, 3, 4, 6, 7, 18, 19, 20, 21, 22, 23, 24, 25, 26};
    static int invSlot(int i) { return switch (i) { case 0 -> 39; case 1 -> 38; case 2 -> 37; case 3 -> 36; case 4 -> 40; default -> i - 5; }; }   // helmet, chest, legs, boots, offhand, hotbar 0-8 (we show 9 of 10)
    void open(Player viewer, Player t) {
        Inventory inv = Bukkit.createInventory(null, 36, TITLE + (t == viewer ? "" : ": " + t.getName()));
        ItemStack pane = item(Material.BLACK_STAINED_GLASS_PANE, " "); for (int i = 0; i < 36; i++) inv.setItem(i, pane);
        for (int i = 0; i < GUI.length && i < 14; i++) { ItemStack it = t.getInventory().getItem(invSlot(i)); inv.setItem(GUI[i], show(it)); }
        inv.setItem(31, item(Material.ANVIL, ChatColor.GOLD + "Random wear on everything", ChatColor.GRAY + "Click: each item gets 20-70% worn", ChatColor.GRAY + "Shift-click: light wear 5-25%"));
        inv.setItem(35, item(Material.EXPERIENCE_BOTTLE, ChatColor.GREEN + "Repair everything"));
        inv.setItem(27, item(Material.PAPER, ChatColor.YELLOW + "How to use", ChatColor.GRAY + "Left click: +10% wear", ChatColor.GRAY + "Right click: -10% wear", ChatColor.GRAY + "Shift: 1% steps", ChatColor.GRAY + "Middle click / Q: random 10-80%"));
        viewer.openInventory(inv);
    }
    ItemStack show(ItemStack it) {
        if (it == null || it.getType().isAir()) return item(Material.GRAY_STAINED_GLASS_PANE, ChatColor.DARK_GRAY + "empty");
        ItemStack c = it.clone(); ItemMeta m = c.getItemMeta();
        if (m instanceof Damageable d && it.getType().getMaxDurability() > 0) {
            int max = it.getType().getMaxDurability(); int pct = Math.round(100f * d.getDamage() / max);
            List<String> lore = new ArrayList<>(); lore.add(ChatColor.GRAY + "Worn: " + bar(pct) + ChatColor.WHITE + " " + pct + "%"); lore.add(ChatColor.GRAY + "Durability: " + (max - d.getDamage()) + "/" + max);
            m.setLore(lore); c.setItemMeta(m);
        } else { m.setLore(List.of(ChatColor.DARK_GRAY + "can't be damaged")); c.setItemMeta(m); }
        return c;
    }
    static String bar(int pct) { int n = pct / 10; return (pct > 70 ? ChatColor.RED : pct > 40 ? ChatColor.GOLD : ChatColor.GREEN) + "|".repeat(n) + ChatColor.DARK_GRAY + "|".repeat(10 - n); }
    static ItemStack item(Material m, String name, String... lore) { ItemStack i = new ItemStack(m); ItemMeta mt = i.getItemMeta(); mt.setDisplayName(name); if (lore.length > 0) mt.setLore(Arrays.asList(lore)); i.setItemMeta(mt); return i; }

    /** set wear to pct (0..100, never fully broken) */
    void setWear(ItemStack it, int pct) {
        if (it == null || it.getType().getMaxDurability() <= 0 || !(it.getItemMeta() instanceof Damageable d)) return;
        int max = it.getType().getMaxDurability(); pct = Math.max(0, Math.min(99, pct));
        d.setDamage(Math.min(max - 1, Math.round(max * pct / 100f))); it.setItemMeta(d);
    }
    int wear(ItemStack it) { return it.getItemMeta() instanceof Damageable d && it.getType().getMaxDurability() > 0 ? Math.round(100f * d.getDamage() / it.getType().getMaxDurability()) : 0; }

    @EventHandler public void click(InventoryClickEvent e) {
        if (!e.getView().getTitle().startsWith(TITLE) || !(e.getWhoClicked() instanceof Player p)) return;
        e.setCancelled(true);
        if (e.getClickedInventory() != e.getView().getTopInventory()) return;
        Player t = Bukkit.getPlayer(target.getOrDefault(p.getUniqueId(), p.getUniqueId())); if (t == null) { p.closeInventory(); return; }
        int raw = e.getRawSlot();
        if (raw == 31 || raw == 35) {
            for (int i = 0; i < 14; i++) { ItemStack it = t.getInventory().getItem(invSlot(i)); if (it == null) continue;
                setWear(it, raw == 35 ? 0 : e.isShiftClick() ? 5 + rnd.nextInt(21) : 20 + rnd.nextInt(51)); }
            p.playSound(p.getLocation(), raw == 35 ? Sound.BLOCK_ANVIL_USE : Sound.ENTITY_ITEM_BREAK, 0.7f, 1f); open(p, t); return; }
        int idx = -1; for (int i = 0; i < GUI.length && i < 14; i++) if (GUI[i] == raw) idx = i; if (idx < 0) return;
        ItemStack it = t.getInventory().getItem(invSlot(idx)); if (it == null || it.getType().getMaxDurability() <= 0) return;
        int w = wear(it), step = e.isShiftClick() ? 1 : 10;
        switch (e.getClick()) {
            case LEFT, SHIFT_LEFT -> w += step;
            case RIGHT, SHIFT_RIGHT -> w -= step;
            case MIDDLE, DROP, CONTROL_DROP -> w = 10 + rnd.nextInt(71);
            default -> { return; }
        }
        setWear(it, w); p.playSound(p.getLocation(), Sound.ITEM_SHIELD_BLOCK, 0.4f, 1.6f);
        e.getView().getTopInventory().setItem(raw, show(it));
    }
    @EventHandler public void drag(InventoryDragEvent e) { if (e.getView().getTitle().startsWith(TITLE)) e.setCancelled(true); }
}
