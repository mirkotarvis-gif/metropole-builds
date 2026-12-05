package me.bridge;

import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.block.data.*;
import org.bukkit.block.data.type.*;

/** Makes placed blocks look like a player placed them: connections, stair corners, and nothing floating. */
final class Fixer {
    static final BlockFace[] H = {BlockFace.NORTH, BlockFace.EAST, BlockFace.SOUTH, BlockFace.WEST};
    private Fixer() { }

    /** pass 1: things that hang from or stand on something. returns what was done, or null */
    static String support(Block b) {
        Material m = b.getType(); if (m.isAir()) return null; BlockData d = b.getBlockData();
        if (d instanceof Lantern lt) {
            if (lt.isHanging()) { Block up = b.getRelative(BlockFace.UP); if (hangsOk(up)) return null;
                BlockData ud = up.getBlockData();
                if (ud instanceof Slab || ud instanceof Stairs) { Material full = fullOf(up.getType()); if (full != null) { up.setType(full, false); return "lantern brackets made solid so the lantern really hangs"; } }
                int top = -1; for (int k = 1; k <= 16; k++) { Block u = b.getRelative(0, k, 0); if (!u.getType().isAir()) { top = holds(u) ? k : -1; break; } }
                if (top > 1) { for (int k = 1; k < top; k++) b.getRelative(0, k, 0).setBlockData(chainY(), false); return "lanterns chained up to the ceiling"; }
                b.setType(Material.AIR, false); return "floating lanterns removed"; }
            if (!standOk(b)) { b.setType(Material.AIR, false); return "standing lanterns with nothing under them removed"; }
            return null;
        }
        if (m == Material.IRON_CHAIN && d instanceof Orientable o && o.getAxis() == Axis.Y) {
            Block dn = b.getRelative(BlockFace.DOWN);
            if (b.getRelative(BlockFace.UP).getType().isAir() && dn.getType().isAir()) { b.setType(Material.AIR, false); return "loose chains removed"; }
            return null;
        }
        String k = m.getKey().getKey();
        boolean floor = k.endsWith("carpet") || k.endsWith("candle") || m == Material.TORCH || m == Material.SOUL_TORCH || k.endsWith("_pressure_plate") || Tag.FLOWERS.isTagged(m) || Tag.SAPLINGS.isTagged(m) || m == Material.FLOWER_POT || k.startsWith("potted_");
        if (k.endsWith("carpet") ? b.getRelative(BlockFace.DOWN).getType().isAir() : floor && !standOk(b)) { b.setType(Material.AIR, false); return "floating carpets / candles / small decorations removed"; }
        if (d instanceof Door door) { Block o = b.getRelative(door.getHalf() == Bisected.Half.BOTTOM ? BlockFace.UP : BlockFace.DOWN);
            if (!(o.getBlockData() instanceof Door)) { b.setType(Material.AIR, false); return "half doors removed"; } return null; }
        if (d instanceof org.bukkit.block.data.type.Bed bed) { Block o = b.getRelative(bed.getPart() == org.bukkit.block.data.type.Bed.Part.HEAD ? bed.getFacing().getOppositeFace() : bed.getFacing());
            if (!(o.getBlockData() instanceof org.bukkit.block.data.type.Bed)) { b.setType(Material.AIR, false); return "half beds removed"; } }
        return null;
    }
    static BlockData chainY() { Orientable c = (Orientable) Material.IRON_CHAIN.createBlockData(); c.setAxis(Axis.Y); return c; }
    static boolean hangsOk(Block up) { Material m = up.getType(); if (m == Material.IRON_CHAIN) return true; if (m.isAir()) return false; return holds(up); }
    static boolean holds(Block u) { BlockData d = u.getBlockData();
        if (d instanceof Slab sl) return sl.getType() != Slab.Type.TOP;        // a bottom slab has a full underside
        if (d instanceof Stairs st) return st.getHalf() == Bisected.Half.BOTTOM;
        if (d instanceof Fence || d instanceof Wall || u.getType() == Material.IRON_CHAIN || u.getType() == Material.IRON_BARS) return true;
        return u.getType().isSolid() && !(d instanceof Lantern); }
    static boolean standOk(Block b) { Block dn = b.getRelative(BlockFace.DOWN); Material m = dn.getType(); if (m.isAir()) return false; BlockData d = dn.getBlockData();
        if (m.name().endsWith("CARPET") || d instanceof Lantern || m == Material.IRON_CHAIN) return false;
        if (d instanceof Slab sl) return sl.getType() != Slab.Type.BOTTOM;   // a bottom slab has no top face to stand on
        if (d instanceof Stairs st) return st.getHalf() == Bisected.Half.TOP;
        return m.isSolid() || d instanceof Fence || d instanceof Wall || m == Material.IRON_BARS; }

    /** pass 2: connections and stair corners. returns what was fixed, or null */
    static String shape(Block b) {
        BlockData d = b.getBlockData();
        if (d instanceof Stairs st) { Stairs.Shape want = stairShape(b, st); if (st.getShape() == want) return null; st.setShape(want); b.setBlockData(st, false); return "stair corners fixed"; }
        if (d instanceof Wall wl) { Wall nw = (Wall) wl.clone(); boolean[] c = new boolean[4]; int cnt = 0; Block up = b.getRelative(BlockFace.UP);
            for (int i = 0; i < 4; i++) { c[i] = wallJoins(b.getRelative(H[i]), H[i]); if (c[i]) cnt++; nw.setHeight(H[i], c[i] ? (up.getType().isSolid() ? Wall.Height.TALL : Wall.Height.LOW) : Wall.Height.NONE); }
            boolean straight = cnt == 2 && (c[0] && c[2] || c[1] && c[3]);
            nw.setUp(!straight || !up.getType().isAir());
            if (nw.equals(wl)) return null; b.setBlockData(nw, false); return "wall connections fixed"; }
        if (d instanceof MultipleFacing mf && (d instanceof Fence || d instanceof GlassPane || b.getType() == Material.IRON_BARS)) {
            MultipleFacing nf = (MultipleFacing) mf.clone();
            for (BlockFace f : H) if (nf.getAllowedFaces().contains(f)) nf.setFace(f, d instanceof Fence ? fenceJoins(b, b.getRelative(f), f) : paneJoins(b.getRelative(f)));
            if (nf.equals(mf)) return null; b.setBlockData(nf, false); return d instanceof Fence ? "fence connections fixed" : "glass pane / iron bar connections fixed"; }
        return null;
    }
    static boolean full(Block o) { Material m = o.getType(); BlockData d = o.getBlockData();
        if (d instanceof Slab || d instanceof Stairs) return false;
        return m.isSolid() && m.isOccluding() || m.name().endsWith("GLASS") || m == Material.GLOWSTONE || m == Material.SEA_LANTERN; }
    static boolean fenceJoins(Block me, Block o, BlockFace f) { BlockData d = o.getBlockData();
        if (d instanceof Fence) return (me.getType() == Material.NETHER_BRICK_FENCE) == (o.getType() == Material.NETHER_BRICK_FENCE);
        if (d instanceof Gate g) return g.getFacing() != f && g.getFacing() != f.getOppositeFace();
        return full(o); }
    static boolean paneJoins(Block o) { BlockData d = o.getBlockData(); return d instanceof GlassPane || o.getType() == Material.IRON_BARS || d instanceof Wall || full(o); }
    static boolean wallJoins(Block o, BlockFace f) { BlockData d = o.getBlockData(); if (d instanceof Wall || d instanceof GlassPane || o.getType() == Material.IRON_BARS) return true;
        if (d instanceof Gate g) return g.getFacing() != f && g.getFacing() != f.getOppositeFace(); return full(o); }
    static Stairs.Shape stairShape(Block b, Stairs st) {
        BlockFace dir = st.getFacing();
        if (b.getRelative(dir).getBlockData() instanceof Stairs fs && fs.getHalf() == st.getHalf()) { BlockFace d1 = fs.getFacing();
            if (axis(d1) != axis(dir) && canTake(b, st, d1.getOppositeFace())) return d1 == ccw(dir) ? Stairs.Shape.OUTER_LEFT : Stairs.Shape.OUTER_RIGHT; }
        if (b.getRelative(dir.getOppositeFace()).getBlockData() instanceof Stairs bs && bs.getHalf() == st.getHalf()) { BlockFace d2 = bs.getFacing();
            if (axis(d2) != axis(dir) && canTake(b, st, d2)) return d2 == ccw(dir) ? Stairs.Shape.INNER_LEFT : Stairs.Shape.INNER_RIGHT; }
        return Stairs.Shape.STRAIGHT;
    }
    static boolean canTake(Block b, Stairs st, BlockFace f) { return !(b.getRelative(f).getBlockData() instanceof Stairs os) || os.getFacing() != st.getFacing() || os.getHalf() != st.getHalf(); }
    static int axis(BlockFace f) { return f == BlockFace.NORTH || f == BlockFace.SOUTH ? 0 : 1; }
    static BlockFace ccw(BlockFace f) { return switch (f) { case NORTH -> BlockFace.WEST; case WEST -> BlockFace.SOUTH; case SOUTH -> BlockFace.EAST; default -> BlockFace.NORTH; }; }

    /** stone_brick_stairs -> stone_bricks, dark_oak_slab -> dark_oak_planks, smooth_stone_slab -> smooth_stone ... */
    static Material fullOf(Material m) {
        String k = m.getKey().getKey().replace("_stairs", "").replace("_slab", "");
        for (String c : new String[]{k, k + "s", k + "_planks", k.replace("_brick", "_bricks"), k.replace("_tile", "_tiles")}) { Material f = Material.matchMaterial(c); if (f != null && f.isBlock() && f.isSolid() && f.isOccluding()) return f; }
        return null;
    }
    /** block ids that were renamed: old name -> name on this server */
    static String rename(String id) {
        String base = id, rest = ""; int i = id.indexOf('['); if (i >= 0) { base = id.substring(0, i); rest = id.substring(i); }
        String b = base.replace("minecraft:", "");
        String nb = switch (b) { case "chain" -> "iron_chain"; case "grass" -> "short_grass"; case "grass_path" -> "dirt_path"; default -> null; };
        return nb == null ? null : "minecraft:" + nb + rest;
    }
}
