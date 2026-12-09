package me.cosmic.fake;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;

import java.util.*;
import java.util.function.Consumer;

/** /pb  ->  simple control panel. Every button just runs the normal command, so nothing new can break. */
final class Panel implements Listener {
    final CosmicBots pl;
    final Map<UUID, Consumer<String>> ask = new HashMap<>();
    Panel(CosmicBots pl) { this.pl = pl; }

    static final class H implements InventoryHolder {
        final String screen, squad; final Map<Integer, Consumer<Player>> act = new HashMap<>(); Inventory inv;
        H(String screen, String squad) { this.screen = screen; this.squad = squad; }
        public Inventory getInventory() { return inv; }
    }
    static ItemStack it(Material m, String name, String... lore) {
        ItemStack i = new ItemStack(m); ItemMeta mt = i.getItemMeta(); mt.setDisplayName(ChatColor.RESET + name);
        List<String> l = new ArrayList<>(); for (String s : lore) l.add(ChatColor.GRAY + s); mt.setLore(l); mt.addItemFlags(ItemFlag.values()); i.setItemMeta(mt); return i;
    }
    void put(H h, int slot, ItemStack i, Consumer<Player> a) { h.inv.setItem(slot, i); h.act.put(slot, a); }
    void run(Player p, String cmd) { p.performCommand("pb " + cmd); p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.5f, 1.3f); }
    void prompt(Player p, String q, Consumer<String> then) { p.closeInventory(); ask.put(p.getUniqueId(), then); p.sendMessage(ChatColor.GOLD + q + ChatColor.GRAY + " (type it in chat, or 'cancel')"); }
    Inventory make(H h, int rows, String title) { h.inv = Bukkit.createInventory(h, rows * 9, title); ItemStack bg = it(Material.GRAY_STAINED_GLASS_PANE, " "); for (int i = 0; i < rows * 9; i++) h.inv.setItem(i, bg); return h.inv; }

    Map<String, int[]> squads() {   // name -> {bots, alive}
        Map<String, int[]> m = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (Bot b : pl.bots.values()) if (b.squad != null) m.computeIfAbsent(b.squad, k -> new int[2])[0]++;
        return m;
    }
    static String clean(String n) { n = n.trim().replaceAll("[^A-Za-z0-9_-]", "_"); return n.isEmpty() ? "army" : n; }
    /** spawn n bots and put them all in squad sq with x as leader, once the last one is online */
    void spawnInto(Player x, String n, String sq) {
        int k; try { k = Integer.parseInt(n.trim()); } catch (NumberFormatException e) { x.sendMessage(ChatColor.RED + "That's not a number"); return; }
        String name = sq == null ? nextName() : clean(sq);
        run(x, "mass-spawn " + k); sel.put(x.getUniqueId(), name);
        x.sendMessage(ChatColor.GRAY + "They'll join " + ChatColor.WHITE + name + ChatColor.GRAY + " and follow you when they're all in.");
        Bukkit.getScheduler().runTaskLater(pl, () -> { if (!x.isOnline()) return; run(x, "squad " + name + " all " + x.getName());
            if (x.getOpenInventory().getTopInventory().getHolder() instanceof H) simple(x); }, 2L * k + 30);
    }
    String nextName() { Map<String, int[]> m = squads(); if (!m.containsKey("army")) return "army"; for (int i = 2; ; i++) if (!m.containsKey("army" + i)) return "army" + i; }
    int free() { int n = 0; for (Bot b : pl.bots.values()) if (b.squad == null) n++; return n; }

    // ---------------- the simple screen: pick a squad on top, big buttons below
    final Map<UUID, String> sel = new HashMap<>();
    void simple(Player p) {
        H h = new H("simple", null); make(h, 6, "Bot control panel");
        Map<String, int[]> sq = squads(); String cur = sel.get(p.getUniqueId());
        if (cur == null || !sq.containsKey(cur)) { cur = sq.isEmpty() ? null : sq.keySet().iterator().next(); if (cur != null) sel.put(p.getUniqueId(), cur); }
        final String c = cur;
        // row 1: squads (click to pick) + new squad
        int slot = 0;
        for (Map.Entry<String, int[]> e : sq.entrySet()) { if (slot > 7) break; String n = e.getKey(); boolean on = n.equalsIgnoreCase(c);
            ItemStack i = it(on ? Material.LIME_BANNER : Material.WHITE_BANNER, (on ? ChatColor.GREEN + "▶ " : ChatColor.WHITE + "") + n, e.getValue()[0] + " bots", on ? "selected" : "click to select");
            put(h, slot++, i, x -> { sel.put(x.getUniqueId(), n); simple(x); }); }
        put(h, 8, it(Material.EGG, ChatColor.AQUA + "+ New squad", "spawns bots and makes a squad"), x -> prompt(x, "Squad name?", name -> prompt(x, "How many bots?", num -> spawnInto(x, num, name))));
        if (c == null) { put(h, 13, it(Material.LIME_CONCRETE, ChatColor.GREEN + "Start: spawn 10 bots", "they spawn around you, join a squad", "and follow you. That's it."), x -> spawnInto(x, "10", null)); tools(h, p); p.openInventory(h.inv); return; }
        // row 2-3: big orders
        Object[][] b = {{Material.IRON_SWORD, ChatColor.RED + "Attack", "what you look at", "attack"}, {Material.LEAD, ChatColor.GREEN + "Follow", "", "follow"},
                {Material.FEATHER, ChatColor.YELLOW + "Retreat", "", "retreat"}, {Material.COBWEB, ChatColor.WHITE + "Stay", "", "hold"},
                {Material.COMPASS, ChatColor.AQUA + "Go there", "where you look", "go"}, {Material.SHIELD, ChatColor.BLUE + "Guard me", "", "guard"},
                {Material.TNT, ChatColor.DARK_RED + "Destroy", "where you look", "destroy"}};
        for (int i = 0; i < b.length; i++) { Object[] o = b[i]; String w = (String) o[3];
            put(h, 10 + i, it((Material) o[0], (String) o[1], (String) o[2]), x -> { lead(x, c); x.closeInventory(); pl.order(x, new String[]{w}, c); }); }
        Bot any = null; for (Bot o : pl.bots.values()) if (c.equalsIgnoreCase(o.squad)) { any = o; break; }
        put(h, 9, it(Material.BOOK, ChatColor.YELLOW + c, sq.get(c)[0] + " bots", "leader: " + (any == null || any.leader == null ? "nobody" : any.leader), "doing: " + (any == null || any.mode == null ? "following / fighting" : any.mode)), x -> {});
        put(h, 16, it(Material.ARMOR_STAND, ChatColor.YELLOW + "Formation", "type how many per row"), x -> prompt(x, "How many per row?", s2 -> { lead(x, c); pl.order(x, new String[]{"formation", s2.trim()}, c); }));
        put(h, 18, it(Material.SUGAR, ChatColor.YELLOW + "Scatter"), x -> { lead(x, c); pl.order(x, new String[]{"scatter"}, c); });
        put(h, 26, it(Material.ENDER_EYE, ChatColor.AQUA + "Look at me", "left: stare at you", "right: pick who they stare at"), x -> { lead(x, c); pl.order(x, new String[]{"watch"}, c); });
        put(h, 17, it(Material.RABBIT_FOOT, ChatColor.GREEN + "Jump", "jump in place, each at its own pace", "click again to stop"), x -> { lead(x, c); pl.order(x, new String[]{"jump"}, c); });
        put(h, 19, it(Material.ENDER_PEARL, ChatColor.LIGHT_PURPLE + "Bring here", "teleport to you"), x -> { lead(x, c); run(x, "squad " + c + " tp"); });
        put(h, 20, it(Material.GLASS, ChatColor.GRAY + "Hide"), x -> run(x, "hide " + c));
        put(h, 21, it(Material.GLOWSTONE, ChatColor.GOLD + "Show"), x -> run(x, "show " + c));
        put(h, 22, it(Material.GOAT_HORN, ChatColor.GOLD + "Horn", "pearl drop"), x -> run(x, "pearlhorn " + sq.get(c)[0] + " " + c));
        put(h, 23, it(Material.CHEST, ChatColor.GOLD + "Kit"), x -> kitPick(x, c));
        put(h, 24, it(Material.BLAZE_POWDER, ChatColor.RED + "Rage"), x -> { lead(x, c); pl.order(x, new String[]{"rage"}, c); });
        put(h, 25, it(Material.GOLDEN_APPLE, ChatColor.GREEN + "Heal"), x -> { lead(x, c); pl.order(x, new String[]{"heal"}, c); });
        tools(h, p);
        put(h, 45, it(Material.BARRIER, ChatColor.RED + "Delete " + c, "removes the squad AND its bots", "shift-click"), null); h.act.put(45, null);
        put(h, 53, it(Material.COMPARATOR, ChatColor.GRAY + "More..."), this::main);
        p.openInventory(h.inv);
    }

    /** rows 4-5 of the panel: spawning, kits and the main settings */
    void tools(H h, Player p) {
        String into = sel.get(p.getUniqueId()); String where = into == null ? "into a new squad" : "into " + into;
        put(h, 27, it(Material.EGG, ChatColor.GREEN + "Spawn 10", where), x -> spawnInto(x, "10", into));
        put(h, 28, it(Material.EGG, ChatColor.GREEN + "Spawn 50", where), x -> spawnInto(x, "50", into));
        put(h, 29, it(Material.EGG, ChatColor.GREEN + "Spawn 100", where), x -> spawnInto(x, "100", into));
        put(h, 30, it(Material.WRITABLE_BOOK, ChatColor.GREEN + "Spawn ...", "type a number", where), x -> prompt(x, "How many bots?", n -> spawnInto(x, n, into)));
        put(h, 32, it(Material.ENDER_CHEST, ChatColor.GOLD + "Save kit", "your inventory becomes a kit"), x -> prompt(x, "Kit name?", n -> { run(x, "create-kit " + n.trim()); simple(x); }));
        put(h, 33, it(Material.CHEST, ChatColor.GOLD + "Kits", "give or delete kits"), this::kits);
        put(h, 35, it(Material.TNT, ChatColor.RED + "Remove all bots", "shift-click"), null); h.act.put(35, null);
        // settings row
        int skill = num("skill");
        put(h, 36, it(Material.RED_DYE, ChatColor.RED + "Skill -10"), x -> { run(x, "settings skill " + Math.max(0, skill - 10)); simple(x); });
        put(h, 37, it(Material.NETHERITE_SWORD, ChatColor.WHITE + "Skill: " + ChatColor.YELLOW + skill, "how good the bots are"), x -> {});
        put(h, 38, it(Material.LIME_DYE, ChatColor.GREEN + "Skill +10"), x -> { run(x, "settings skill " + Math.min(101, skill + 10)); simple(x); });
        String[][] tg = {{"personalities", "Own brain per bot", "ARMOR_STAND"}, {"retreat", "Run when low", "FEATHER"}, {"pearls", "Use pearls", "ENDER_PEARL"},
                         {"friendly-fire", "Hit own team", "FLINT_AND_STEEL"}, {"human-aim", "Human-like aim", "SPYGLASS"}};
        for (int i = 0; i < tg.length; i++) { String k = tg[i][0]; boolean on = flag(k);
            put(h, 39 + i, it(Material.valueOf(tg[i][2]), (on ? ChatColor.GREEN + "ON  " : ChatColor.RED + "OFF ") + ChatColor.WHITE + tg[i][1], "click to switch"), x -> { run(x, "settings " + k + " " + (on ? "off" : "on")); simple(x); }); }
        put(h, 44, it(Material.REDSTONE_TORCH, ChatColor.WHITE + "All settings"), x -> pl.gui.open(x, 0));
    }
    void later(Player p) { Bukkit.getScheduler().runTaskLater(pl, () -> { if (p.getOpenInventory().getTopInventory().getHolder() instanceof H) simple(p); }, 40L); }
    boolean flag(String k) { Object v = pl.store.set.get(k); return v instanceof Boolean b && b; }
    int num(String k) { Object v = pl.store.set.get(k); return v instanceof Number n ? n.intValue() : 0; }

    // ---------------- main screen
    void main(Player p) {
        H h = new H("main", null); make(h, 5, "Bots");
        int total = pl.bots.size();
        put(h, 4, it(Material.PLAYER_HEAD, ChatColor.YELLOW + "" + total + " bots", free() + " not in a squad"), x -> {});
        put(h, 10, it(Material.EGG, ChatColor.GREEN + "Spawn 10 bots", "around you"), x -> { run(x, "mass-spawn 10"); });
        put(h, 11, it(Material.EGG, ChatColor.GREEN + "Spawn 50 bots"), x -> run(x, "mass-spawn 50"));
        put(h, 12, it(Material.EGG, ChatColor.GREEN + "Spawn 100 bots"), x -> run(x, "mass-spawn 100"));
        put(h, 13, it(Material.WRITABLE_BOOK, ChatColor.GREEN + "Spawn a number...", "type how many"), x -> prompt(x, "How many bots?", s -> run(x, "mass-spawn " + s.trim())));
        put(h, 15, it(Material.WHITE_BANNER, ChatColor.AQUA + "New squad", "puts free bots in a squad", "and makes you the leader"), x -> prompt(x, "Squad name?", name -> prompt(x, "How many bots? (number or 'all')", n -> { String nm = clean(name); run(x, "squad " + nm + " " + n.trim() + " " + x.getName()); squad(x, nm); })));
        // squad list
        int slot = 19;
        for (Map.Entry<String, int[]> e : squads().entrySet()) { if (slot > 34) break; if (slot % 9 == 8) slot += 2;
            String n = e.getKey(); put(h, slot++, it(Material.RED_BANNER, ChatColor.GOLD + n, e.getValue()[0] + " bots", "click to control"), x -> squad(x, n)); }
        if (squads().isEmpty()) put(h, 22, it(Material.BARRIER, ChatColor.GRAY + "No squads yet", "click 'New squad' above"), x -> {});
        put(h, 36, it(Material.COMPARATOR, ChatColor.WHITE + "All settings", "the old big settings menu"), x -> pl.gui.open(x, 0));
        put(h, 40, it(Material.CHEST, ChatColor.WHITE + "Kits", "save your inventory as a kit"), this::kits);
        put(h, 44, it(Material.TNT, ChatColor.RED + "Remove ALL bots", "shift-click to confirm"), x -> {});
        h.act.put(44, null);
        p.openInventory(h.inv);
    }

    // ---------------- one squad
    void squad(Player p, String sq) {
        H h = new H("squad", sq); make(h, 6, "Squad: " + sq);
        int n = squads().getOrDefault(sq, new int[1])[0];
        put(h, 4, it(Material.RED_BANNER, ChatColor.GOLD + sq, n + " bots"), x -> {});
        // orders (row 2)
        Object[][] orders = {{Material.IRON_SWORD, "Attack", "what you're looking at", "attack"}, {Material.LEAD, "Follow me", "", "follow"},
                {Material.FEATHER, "Retreat", "fall back to you", "retreat"}, {Material.SHIELD, "Guard me", "", "guard"},
                {Material.COBWEB, "Hold position", "stand still", "hold"}, {Material.COMPASS, "Go there", "where you're looking", "go"},
                {Material.TNT, "Destroy", "dig up where you're looking", "destroy"}, {Material.SUGAR, "Scatter", "", "scatter"},
                {Material.GOLDEN_APPLE, "Heal", "eat now", "heal"}};
        for (int i = 0; i < orders.length; i++) { Object[] o = orders[i]; String w = (String) o[3];
            put(h, 18 + i, it((Material) o[0], ChatColor.GREEN + (String) o[1], (String) o[2]), x -> { lead(x, sq); x.closeInventory(); pl.order(x, new String[]{w}, sq); }); }
        // style (row 3)
        Object[][] more = {{Material.BLAZE_POWDER, "Rage", "never retreat", "rage"}, {Material.SNOWBALL, "Calm", "normal again", "calm"},
                {Material.STONE_BRICK_WALL, "Line up", "wall in front of you", "line"}, {Material.WIND_CHARGE, "Wind charge up", "out of a hole", "wind"},
                {Material.LEATHER_BOOTS, "Walk", "quiet, no sprint", "walk"}, {Material.GOLDEN_BOOTS, "Sprint", "", "sprint"}};
        for (int i = 0; i < more.length; i++) { Object[] o = more[i]; String w = (String) o[3];
            put(h, 27 + i, it((Material) o[0], ChatColor.YELLOW + (String) o[1], (String) o[2]), x -> { lead(x, sq); pl.order(x, new String[]{w}, sq); }); }
        put(h, 34, it(Material.ARMOR_STAND, ChatColor.YELLOW + "Formation", "type how many per row"), x -> prompt(x, "How many per row?", s -> Bukkit.getScheduler().runTask(pl, () -> { lead(x, sq); pl.order(x, new String[]{"formation", s.trim()}, sq); })));
        // squad tools (row 4)
        put(h, 36, it(Material.PLAYER_HEAD, ChatColor.AQUA + "Make me leader"), x -> { lead(x, sq); x.sendMessage(ChatColor.GREEN + "You lead " + sq); });
        put(h, 37, it(Material.ENDER_PEARL, ChatColor.AQUA + "Teleport to me"), x -> run(x, "squad " + sq + " tp"));
        put(h, 38, it(Material.GOAT_HORN, ChatColor.AQUA + "Get pearl horn", "orbital pearl drop of this squad"), x -> run(x, "pearlhorn " + n + " " + sq));
        put(h, 39, it(Material.GLASS, ChatColor.AQUA + "Hide", "invisible, still online"), x -> run(x, "hide " + sq));
        put(h, 40, it(Material.GLOWSTONE, ChatColor.AQUA + "Show"), x -> run(x, "show " + sq));
        put(h, 41, it(Material.CHEST, ChatColor.AQUA + "Give a kit", "pick from your saved kits"), x -> kitPick(x, sq));
        put(h, 42, it(Material.EGG, ChatColor.AQUA + "Add free bots", "type how many"), x -> prompt(x, "How many free bots to add?", s -> run(x, "squad " + sq + " " + s.trim() + " " + x.getName())));
        put(h, 45, it(Material.ARROW, ChatColor.WHITE + "Back"), this::main);
        put(h, 52, it(Material.BARRIER, ChatColor.RED + "Delete squad", "bots stay, just free", "shift-click"), null); h.act.put(52, null);
        put(h, 53, it(Material.LAVA_BUCKET, ChatColor.DARK_RED + "Delete squad + bots", "shift-click"), null); h.act.put(53, null);
        p.openInventory(h.inv);
    }
    void lead(Player p, String sq) { if (sq == null) return; for (Bot b : pl.bots.values()) if (sq.equalsIgnoreCase(b.squad)) b.leader = p.getName(); }

    // ---------------- kits
    void kits(Player p) {
        H h = new H("kits", null); make(h, 4, "Kits");
        put(h, 4, it(Material.WRITABLE_BOOK, ChatColor.GREEN + "Save my inventory as a kit", "type a name"), x -> prompt(x, "Kit name?", s -> run(x, "create-kit " + s.trim())));
        int slot = 9; for (String k : new TreeSet<>(pl.store.kits.keySet())) { if (slot > 26) break; put(h, slot++, it(Material.CHEST, ChatColor.GOLD + k, "shift-click to delete"), x -> {}); }
        put(h, 27, it(Material.ARROW, ChatColor.WHITE + "Back"), this::simple);
        p.openInventory(h.inv);
    }
    void kitPick(Player p, String sq) {
        H h = new H("kitpick", sq); make(h, 4, "Kit for " + sq);
        int slot = 9; for (String k : new TreeSet<>(pl.store.kits.keySet())) { if (slot > 26) break;
            put(h, slot++, it(Material.CHEST, ChatColor.GOLD + k, "left: whole squad", "right: type how many"), x -> run(x, "squad " + sq + " kit " + k)); }
        if (pl.store.kits.isEmpty()) put(h, 13, it(Material.BARRIER, ChatColor.GRAY + "No kits saved", "main menu > Kits"), x -> {});
        put(h, 27, it(Material.ARROW, ChatColor.WHITE + "Back"), this::simple);
        p.openInventory(h.inv);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void click(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof H h) || !(e.getWhoClicked() instanceof Player p)) return;
        e.setCancelled(true); if (e.getClickedInventory() != e.getView().getTopInventory()) return;
        int s = e.getRawSlot();
        if (h.screen.equals("simple") && s == 45) { if (!e.isShiftClick()) { p.sendMessage(ChatColor.RED + "Shift-click to delete"); return; } String c = sel.get(p.getUniqueId()); if (c != null) run(p, "squad " + c + " delete bots"); sel.remove(p.getUniqueId()); simple(p); return; }
        if (h.screen.equals("simple") && s == 35) { if (e.isShiftClick()) { run(p, "removeall"); simple(p); } else p.sendMessage(ChatColor.RED + "Shift-click to remove every bot"); return; }
        if (h.screen.equals("main") && s == 44) { if (e.isShiftClick()) { run(p, "removeall"); p.closeInventory(); } else p.sendMessage(ChatColor.RED + "Shift-click to remove every bot"); return; }
        if (h.screen.equals("squad") && (s == 52 || s == 53)) { if (!e.isShiftClick()) { p.sendMessage(ChatColor.RED + "Shift-click to confirm"); return; } run(p, "squad " + h.squad + " delete" + (s == 53 ? " bots" : "")); main(p); return; }
        if (h.screen.equals("kits") && e.isShiftClick() && s >= 9 && s <= 26) { ItemStack i = e.getCurrentItem(); if (i != null && i.getType() == Material.CHEST) { run(p, "delete-kit " + ChatColor.stripColor(i.getItemMeta().getDisplayName())); kits(p); } return; }
        if (h.screen.equals("kitpick") && e.isRightClick() && s >= 9 && s <= 26) { ItemStack i = e.getCurrentItem(); if (i != null && i.getType() == Material.CHEST) { String k = ChatColor.stripColor(i.getItemMeta().getDisplayName()); prompt(p, "How many bots get " + k + "?", n -> run(p, "squad " + h.squad + " kit " + k + " " + n.trim())); } return; }
        if (e.isRightClick() && e.getCurrentItem() != null && e.getCurrentItem().getType() == Material.ENDER_EYE) {
            String c = sel.get(p.getUniqueId()); if (c == null) return;
            prompt(p, "Who should they look at? Type a player name", n -> { lead(p, c); pl.order(p, new String[]{"watch", n.trim()}, c); });
            return;
        }
        Consumer<Player> a = h.act.get(s); if (a != null) a.accept(p);
    }
    @EventHandler public void drag(InventoryDragEvent e) { if (e.getInventory().getHolder() instanceof H) e.setCancelled(true); }
    @EventHandler(priority = EventPriority.LOWEST)
    public void chat(AsyncPlayerChatEvent e) {
        Consumer<String> c = ask.remove(e.getPlayer().getUniqueId()); if (c == null) return;
        e.setCancelled(true); String m = e.getMessage();
        if (m.equalsIgnoreCase("cancel")) { e.getPlayer().sendMessage(ChatColor.GRAY + "Cancelled"); return; }
        Bukkit.getScheduler().runTask(pl, () -> c.accept(m));
    }
}
