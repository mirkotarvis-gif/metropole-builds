package me.bridge;

import com.sk89q.worldedit.EditSession;
import com.sk89q.worldedit.WorldEdit;
import com.sk89q.worldedit.bukkit.BukkitAdapter;
import com.sk89q.worldedit.math.BlockVector3;
import com.sk89q.worldedit.util.SideEffectSet;
import com.sk89q.worldedit.world.block.BlockState;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.block.data.BlockData;

/** Pastes through FastAsyncWorldEdit: chunks are written directly and off the main thread, many times faster. */
final class FastPaste {
    private FastPaste() { }
    static boolean available() { return Bukkit.getPluginManager().getPlugin("FastAsyncWorldEdit") != null; }

    interface Report { void say(String m); }

    /** call from the main thread; returns at once, work happens async */
    static void paste(ClaudeBridge pl, World w, ClaudeBridge.Build b, BlockData[] pal, Report r, Runnable done) {
        BlockState[] wp = new BlockState[pal.length];
        for (int i = 0; i < pal.length; i++) if (pal[i] != null) wp[i] = BukkitAdapter.adapt(pal[i]);
        com.sk89q.worldedit.world.World ww = BukkitAdapter.adapt(w);
        Bukkit.getScheduler().runTaskAsynchronously(pl, () -> {
            long t0 = System.currentTimeMillis(), n = 0, total = Math.max(1, b.count()); int last = 0;
            try (EditSession es = WorldEdit.getInstance().newEditSessionBuilder().world(ww).maxBlocks(-1).build()) {
                es.setSideEffectApplier(SideEffectSet.none());
                ClaudeBridge.Cursor cur = new ClaudeBridge.Cursor(b.gz()); int[] q;
                while ((q = cur.next()) != null) {
                    BlockState st = wp[q[3]]; if (st == null) continue;
                    es.setBlock(BlockVector3.at(q[0], q[1], q[2]), st); n++;
                    int pct = (int) (100 * n / total); if (b.count() > 0 && pct / 10 != last / 10) { last = pct; r.say("§7" + b.title() + ": " + pct + "% (fast)"); }
                }
            } catch (Throwable e) { r.say("§cFast paste failed: " + e.getMessage()); return; }
            long s = (System.currentTimeMillis() - t0) / 1000;
            r.say("§a✔ Built " + b.title() + " §7(" + n + " blocks, " + s + "s, fast mode). §fUse WorldEdit's //undo to undo, or /claude fix for connections.");
            Bukkit.getScheduler().runTask(pl, done);
        });
    }
}
