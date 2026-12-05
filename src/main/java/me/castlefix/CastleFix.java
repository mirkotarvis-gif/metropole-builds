package me.castlefix;

import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.block.data.*;
import org.bukkit.block.data.type.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitRunnable;

import java.util.*;

/**
 * Walks every block in an area and fixes the mistakes a block-by-block build leaves behind:
 *  - hanging lanterns with nothing above: chain them up to the ceiling (or remove if there is no ceiling)
 *  - chains hanging in mid-air, standing lanterns / candles / carpets / torches / flowers with nothing under them
 *  - half doors and half beds
 *  - fences, walls, glass panes and iron bars with wrong connections
 *  - stairs with the wrong corner shape
 * "check" only counts, "fix" changes blocks. Work is spread over ticks so the server doesn't freeze.
 */
public class CastleFix extends JavaPlugin {
    static final BlockFace[] H = {BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST};

    @Override public void onEnable() { getCommand("castlefix").setExecutor(this); }

    @Override public boolean onCommand(CommandSender s, Command c, String l, String[] a) {
        if (a.length < 2) return false;
        boolean fix = a[0].equalsIgnoreCase("fix");
        if (!fix && !a[0].equalsIgnoreCase("check")) return false;
        World w; int x0, y0, z0, x1, y1, z1;
        try {
            if (a[1].equalsIgnoreCase("area")) {
                if (a.length < 8) return false;
                w = s instanceof Player p ? p.getWorld() : Bukkit.getWorlds().get(0);
                int[] v = new int[6]; for (int i = 0; i < 6; i++) v[i] = Integer.parseInt(a[2 + i]);
                x0 = Math.min(v[0], v[3]); x1 = Math.max(v[0], v[3]); y0 = Math.min(v[1], v[4]); y1 = Math.max(v[1], v[4]); z0 = Math.min(v[2], v[5]); z1 = Math.max(v[2], v[5]);
            } else {
                if (!(s instanceof Player p)) { s.sendMessage("Use the area form from console."); return true; }
                int r = Integer.parseInt(a[1]); Location o = p.getLocation(); w = p.getWorld();
                x0 = o.getBlockX() - r; x1 = o.getBlockX() + r; z0 = o.getBlockZ() - r; z1 = o.getBlockZ() + r;
                y0 = Math.max(w.getMinHeight(), o.getBlockY() - 30); y1 = Math.min(w.getMaxHeight() - 1, o.getBlockY() + 150);
            }
        } catch (NumberFormatException e) { s.sendMessage(ChatColor.RED + "Numbers only."); return true; }
        new Job(s, w, x0, y0, z0, x1, y1, z1, fix).start();
        return true;
    }

    class Job extends BukkitRunnable {
        final CommandSender s; final World w; final int x0, y0, z0, x1, y1, z1; final boolean fix;
        int pass = 0, cx, cz; final Map<String, Integer> n = new TreeMap<>();
        Job(CommandSender s, World w, int x0, int y0, int z0, int x1, int y1, int z1, boolean fix) { this.s = s; this.w = w; this.x0 = x0; this.y0 = y0; this.z0 = z0; this.x1 = x1; this.y1 = y1; this.z1 = z1; this.fix = fix; cx = x0; cz = z0; }
        void start() { s.sendMessage(ChatColor.GRAY + "CastleFix: " + (fix ? "fixing" : "checking") + " " + (x1 - x0 + 1) + "x" + (y1 - y0 + 1) + "x" + (z1 - z0 + 1) + "..."); runTaskTimer(CastleFix.this, 1, 1); }
        void count(String k) { n.merge(k, 1, Integer::sum); }

        @Override public void run() {
            long until = System.nanoTime() + 25_000_000L;   // ~25ms per tick
            while (System.nanoTime() < until) {
                for (int y = y0; y <= y1; y++) { Block b = w.getBlockAt(cx, y, cz); if (pass == 0) support(b); else shape(b); }
                if (++cz > z1) { cz = z0; if (++cx > x1) { cx = x0; if (++pass > 1) { done(); return; } } }
            }
        }
        void done() {
            cancel();
            if (n.isEmpty()) { s.sendMessage(ChatColor.GREEN + "CastleFix: nothing wrong found."); return; }
            s.sendMessage(ChatColor.GREEN + "CastleFix " + (fix ? "fixed" : "found") + ":");
            n.forEach((k, v) -> s.sendMessage(ChatColor.GRAY + "  " + k + ": " + ChatColor.WHITE + v));
        }

        // ---------------- pass 1: things that must hang from or stand on something
        void support(Block b) {
            Material m = b.getType(); if (m.isAir()) return; BlockData d = b.getBlockData();
            if (d instanceof Lantern lt) {
                if (lt.isHanging()) { if (hangsOk(b.getRelative(BlockFace.UP))) return;
                    int top = -1; for (int k = 1; k <= 16; k++) { Block u = b.getRelative(0, k, 0); if (!u.getType().isAir()) { top = solidBelowFace(u) ? k : -1; break; } }
                    if (top > 1) { count("lanterns chained up to the ceiling"); if (fix) for (int k = 1; k < top; k++) b.getRelative(0, k, 0).setBlockData(chainY(), false); }
                    else { count("floating lanterns removed"); if (fix) b.setType(Material.AIR, false); } }
                else if (!standOk(b)) { count("standing lanterns with nothing under them"); if (fix) b.setType(Material.AIR, false); }
                return;
            }
            if (m == Material.IRON_CHAIN && d instanceof Orientable o && o.getAxis() == Axis.Y) {
                Block up = b.getRelative(BlockFace.UP), dn = b.getRelative(BlockFace.DOWN);
                boolean topOk = hangsOk(up), hasLoad = dn.getType() == Material.IRON_CHAIN || dn.getBlockData() instanceof Lantern || !dn.getType().isAir();
                if (!topOk || !hasLoad) { count("loose chains removed"); if (fix) b.setType(Material.AIR, false); }
                return;
            }
            String k = m.getKey().getKey();
            boolean needsFloor = k.endsWith("carpet") || k.endsWith("candle") || m == Material.TORCH || m == Material.SOUL_TORCH || k.endsWith("_pressure_plate") || Tag.FLOWERS.isTagged(m) || Tag.SAPLINGS.isTagged(m) || m == Material.FLOWER_POT || k.startsWith("potted_") || k.endsWith("rail");
            if (needsFloor && !standOk(b)) { count("floating " + (k.endsWith("carpet") ? "carpet" : k.endsWith("candle") ? "candles" : "small decorations") + " removed"); if (fix) b.setType(Material.AIR, false); return; }
            if (d instanceof Door door) {
                Block other = b.getRelative(door.getHalf() == Bisected.Half.BOTTOM ? BlockFace.UP : BlockFace.DOWN);
                if (!(other.getBlockData() instanceof Door)) { count("half doors removed"); if (fix) b.setType(Material.AIR, false); }
                return;
            }
            if (d instanceof org.bukkit.block.data.type.Bed bed) {
                Block other = b.getRelative(bed.getPart() == org.bukkit.block.data.type.Bed.Part.HEAD ? bed.getFacing().getOppositeFace() : bed.getFacing());
                if (!(other.getBlockData() instanceof org.bukkit.block.data.type.Bed)) { count("half beds removed"); if (fix) b.setType(Material.AIR, false); }
            }
        }
        BlockData chainY() { Orientable c = (Orientable) Material.IRON_CHAIN.createBlockData(); c.setAxis(Axis.Y); return c; }
        boolean hangsOk(Block up) { Material m = up.getType(); if (m == Material.IRON_CHAIN) return true; if (m.isAir()) return false; return solidBelowFace(up) || up.getBlockData() instanceof Fence || up.getBlockData() instanceof Wall || m == Material.IRON_BARS; }
        boolean solidBelowFace(Block u) { BlockData d = u.getBlockData();
            if (d instanceof Slab sl) return sl.getType() != Slab.Type.BOTTOM;
            if (d instanceof Stairs st) return st.getHalf() == Bisected.Half.TOP;
            if (d instanceof Fence || d instanceof Wall || u.getType() == Material.IRON_CHAIN || u.getType() == Material.IRON_BARS) return true;
            return u.getType().isSolid() && u.getType().isOccluding() || u.getType().isSolid() && !(d instanceof Lantern); }
        boolean standOk(Block b) { Block dn = b.getRelative(BlockFace.DOWN); Material m = dn.getType(); if (m.isAir()) return false; BlockData d = dn.getBlockData();
            if (d instanceof Slab sl) return sl.getType() != Slab.Type.TOP || true;
            if (m.name().endsWith("CARPET") || d instanceof Lantern || m == Material.IRON_CHAIN && b.getType() != Material.LANTERN) return false;
            return m.isSolid() || d instanceof Fence || d instanceof Wall || m == Material.IRON_BARS || d instanceof Stairs; }

        // ---------------- pass 2: connections and stair shapes
        void shape(Block b) {
            BlockData d = b.getBlockData();
            if (d instanceof Stairs st) { Stairs.Shape want = stairShape(b, st); if (st.getShape() != want) { count("stair corners fixed"); if (fix) { st.setShape(want); b.setBlockData(st, false); } } return; }
            if (d instanceof Wall wl) { Wall nw = (Wall) wl.clone(); boolean[] c = new boolean[4]; int cnt = 0;
                for (int i = 0; i < 4; i++) { Block o = b.getRelative(H[i]); c[i] = wallJoins(o, H[i]); if (c[i]) cnt++;
                    boolean tall = c[i] && !b.getRelative(BlockFace.UP).getType().isAir() && b.getRelative(BlockFace.UP).getType().isSolid();
                    nw.setHeight(H[i], c[i] ? (tall ? Wall.Height.TALL : Wall.Height.LOW) : Wall.Height.NONE); }
                boolean straight = cnt == 2 && (c[0] && c[2] || c[1] && c[3]);
                nw.setUp(!straight || !b.getRelative(BlockFace.UP).getType().isAir());
                if (!nw.equals(wl)) { count("wall connections fixed"); if (fix) b.setBlockData(nw, false); } return; }
            if (d instanceof MultipleFacing mf && (d instanceof Fence || d instanceof GlassPane || b.getType() == Material.IRON_BARS)) {
                MultipleFacing nf = (MultipleFacing) mf.clone();
                for (BlockFace f : H) if (nf.getAllowedFaces().contains(f)) nf.setFace(f, d instanceof Fence ? fenceJoins(b, b.getRelative(f), f) : paneJoins(b.getRelative(f)));
                if (!nf.equals(mf)) { count((d instanceof Fence ? "fence" : "pane / iron bar") + " connections fixed"); if (fix) b.setBlockData(nf, false); } }
        }
        boolean full(Block o) { Material m = o.getType(); if (!m.isSolid() || !m.isOccluding()) return m.name().endsWith("GLASS") || m == Material.GLOWSTONE || m == Material.SEA_LANTERN || m.name().contains("LEAVES") && false; return !(o.getBlockData() instanceof Slab) && !(o.getBlockData() instanceof Stairs); }
        boolean fenceJoins(Block me, Block o, BlockFace f) { BlockData d = o.getBlockData();
            if (d instanceof Fence) return (me.getType() == Material.NETHER_BRICK_FENCE) == (o.getType() == Material.NETHER_BRICK_FENCE);
            if (d instanceof Gate g) return g.getFacing() == f || g.getFacing() == f.getOppositeFace() ? false : true;
            return full(o); }
        boolean paneJoins(Block o) { BlockData d = o.getBlockData(); return d instanceof GlassPane || o.getType() == Material.IRON_BARS || d instanceof Wall || full(o); }
        boolean wallJoins(Block o, BlockFace f) { BlockData d = o.getBlockData(); if (d instanceof Wall || d instanceof GlassPane || o.getType() == Material.IRON_BARS) return true;
            if (d instanceof Gate g) return g.getFacing() != f && g.getFacing() != f.getOppositeFace(); return full(o); }

        Stairs.Shape stairShape(Block b, Stairs st) {
            BlockFace dir = st.getFacing();
            BlockData front = b.getRelative(dir).getBlockData();
            if (front instanceof Stairs fs && fs.getHalf() == st.getHalf()) { BlockFace d1 = fs.getFacing();
                if (axis(d1) != axis(dir) && canTake(b, st, d1.getOppositeFace())) return d1 == ccw(dir) ? Stairs.Shape.OUTER_LEFT : Stairs.Shape.OUTER_RIGHT; }
            BlockData back = b.getRelative(dir.getOppositeFace()).getBlockData();
            if (back instanceof Stairs bs && bs.getHalf() == st.getHalf()) { BlockFace d2 = bs.getFacing();
                if (axis(d2) != axis(dir) && canTake(b, st, d2)) return d2 == ccw(dir) ? Stairs.Shape.INNER_LEFT : Stairs.Shape.INNER_RIGHT; }
            return Stairs.Shape.STRAIGHT;
        }
        boolean canTake(Block b, Stairs st, BlockFace f) { BlockData o = b.getRelative(f).getBlockData(); return !(o instanceof Stairs os) || os.getFacing() != st.getFacing() || os.getHalf() != st.getHalf(); }
        int axis(BlockFace f) { return f == BlockFace.NORTH || f == BlockFace.SOUTH ? 0 : 1; }
        BlockFace ccw(BlockFace f) { return switch (f) { case NORTH -> BlockFace.WEST; case WEST -> BlockFace.SOUTH; case SOUTH -> BlockFace.EAST; default -> BlockFace.NORTH; }; }
    }
}
