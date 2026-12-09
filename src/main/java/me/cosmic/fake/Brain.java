package me.cosmic.fake;

import org.bukkit.*;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.data.type.RespawnAnchor;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.CrossbowMeta;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionType;
import org.bukkit.util.Vector;

import java.util.*;
import java.util.function.Predicate;

/** The PvP brain: targeting, melee with crits, shields, bows/crossbows, mace + wind charges, crystal and anchor PvP,
 *  auto armor/weapon/totem/shield/eat/potion/mend, retreat, cobwebs, bhop, idle wandering, path walking. */
final class Brain {
    final CosmicBots pl; final Store st; final Random rnd = new Random();
    Brain(CosmicBots pl) { this.pl = pl; this.st = pl.store; }

    // =================================================================== skill
    /** 0.01 - 1.0 : how good this bot is (per bot, else the global 'skill' setting) */
    double skill(Bot b) { int s = (b.skill > 0 ? b.skill : st.i("skill")) + (st.b("personalities") ? b.skillOff : 0); return Math.max(1, Math.min(100, s)) / 100.0; }
    /** difficulty 'marlowww' (101): combat grandmaster, no misses, no delay, every trick */
    boolean god(Bot b) { return (b.skill > 0 ? b.skill : st.i("skill")) >= 101; }
    boolean roll(double pct) { return rnd.nextDouble() * 100 < pct; }
    /** reaction delay in ticks: 0 for HT1, ~8 for a beginner */
    int react(Bot b) { return god(b) ? 0 : Math.max(0, (int) Math.round((1 - skill(b)) * 8) + (st.b("personalities") ? b.reactAdd : 0)); }
    double aimStep(Bot b) { return god(b) ? 120 : st.d("aim-speed") * (0.3 + 0.9 * skill(b)) * (st.b("personalities") ? b.aimMul : 1); }

    // =================================================================== main tick
    void tick(Bot b, long now) {
        Player p = b.p;
        int every = Math.max(1, pl.thinkEvery);
        if (every > 1 && (now + b.name.hashCode()) % every != 0) { b.jump = false; return; } // keep last move, think later
        b.forward = 0; b.strafe = 0; b.jump = false;
        if (now % 10 == 0) upkeep(b, now);
        retotem(b, now);
        if (webEscape(b, now)) return;
        if (b.mode != null && now > b.modeUntil) { b.mode = null; b.modeSpot = null; }
        if (b.mode != null && order(b, now)) return;
        LivingEntity t = st.b("combat") ? target(b, now) : null;
        b.curTarget = t == null ? null : t.getUniqueId();
        if (b.eatTicks > 0) {
            b.eatTicks--;
            if (!Nms.isUsing(b.nms)) b.eatTicks = 0;
            else {
                // keep eating, but back off and strafe like a real player
                if (t != null && dist(p, t) < 8) { aim(b, t, now); b.forward = -1; b.strafe = 0.7f * b.strafeDir; if (rnd.nextInt(25) == 0) b.strafeDir = -b.strafeDir; }
                return;
            }
        }
        if (t == null && b.leader != null) t = leaderTarget(b);
        if (t != null && st.b("personalities") && b.lastFoe == null && b.hesitate > 0 && b.hesitateUntil == 0) b.hesitateUntil = now + (long) (b.hesitate * 60);
        if (t != null && now < b.hesitateUntil) { aim(b, t, now); return; }
        if (t == null) b.hesitateUntil = 0;
        if (t != null) {
            if (b.lastFoe == null || !b.lastFoe.getUniqueId().equals(t.getUniqueId())) b.fightStart = now;
            b.lastFoe = t; b.lastFoeAt = now; b.killSpot = null; if (p.isSneaking()) p.setSneaking(false);
            fight(b, t, now); return;
        }
        if (b.lastFoe != null) {
            if (b.lastFoe.isDead() && now - b.lastFoeAt < 40) { b.killSpot = b.lastFoe.getLocation().clone(); b.killAt = now; }
            b.lastFoe = null; b.fightStart = 0;
        }
        if (afterKill(b, now)) return;
        if (b.leader != null && formation(b, now)) return;
        if (st.b("look-around") && b.path == null) lookAround(b, now);
        if (b.blocking) { Nms.stopUsing(b.nms); b.blocking = false; b.antiMace = false; }
        if (b.path != null) { walkPath(b, now); return; }
        if (st.b("idle")) idle(b, now);
    }

    // =================================================================== targeting
    /** target search is the expensive part with thousands of bots: reuse the answer for a few ticks */
    LivingEntity target(Bot b, long now) {
        if (now < b.tgtNext && (b.tgtCache == null || b.tgtCache.isValid() && !b.tgtCache.isDead())) return b.tgtCache;
        LivingEntity t = targetSlow(b, now);
        if (t != null && giveUp(b, t, now)) { b.ignore.put(t.getUniqueId(), now + 200); if (b.revenge != null && b.revenge.equals(t.getUniqueId())) b.revenge = null; b.warCache = null; t = targetSlow(b, now); }
        b.tgtCache = t; b.tgtNext = now + (t != null ? 4 : 10 + b.lod * 10) + (b.name.hashCode() & 3);
        return t;
    }
    /** stop chasing someone who ran far away, or who we can't reach (up on a wall) and aren't getting closer to */
    boolean giveUp(Bot b, LivingEntity t, long now) {
        boolean ordered = (b.forced != null && b.forced.equals(t.getUniqueId())) || (t instanceof Player tp && b.targets.stream().anyMatch(n -> n.equalsIgnoreCase(tp.getName())));
        if (ordered) return false;
        double d = dist(b.p, t);
        if (d > st.d("give-up-range")) return true;
        if (!t.getUniqueId().equals(b.progT)) { b.progT = t.getUniqueId(); b.progD = d; b.progAt2 = now; return false; }
        if (d < b.progD - 1.5 || d < 3.5) { b.progD = d; b.progAt2 = now; return false; }
        double dy = t.getLocation().getY() - b.p.getLocation().getY();
        if (now - b.progAt2 > (dy > 2 ? 140 : 400)) { b.progT = null; return true; }
        return false;
    }
    LivingEntity targetSlow(Bot b, long now) {
        Player p = b.p; double vd = st.d("view-distance");
        if (b.forced != null) { Entity e = Bukkit.getEntity(b.forced); if (e instanceof LivingEntity le && valid(b, le, vd * 4, true)) return le; b.forced = null; }
        // chosen targets (/pvpbot target): hunt the closest one
        if (!b.targets.isEmpty()) {
            LivingEntity best = null; double bd = 1e9;
            for (String n : b.targets) {
                Player o = pl.findPlayer(n); if (o == null || !valid(b, o, vd * 4, true)) continue;
                double d = dist(p, o); if (d < bd) { bd = d; best = o; }
            }
            if (best != null) return best;
        }
        if (b.revenge != null && st.b("revenge") && now - b.revengeAt < 300) { Entity e = Bukkit.getEntity(b.revenge); if (e instanceof LivingEntity le && valid(b, le, vd, true)) return le; }
        // war: find the closest enemy faction member, even far away
        Store.Faction myF = st.factionOf(b.name);
        if (myF != null && !myF.hostile.isEmpty()) {
            if (now - b.warAt < 20 && b.warCache != null && valid(b, b.warCache, 160, true)) return b.warCache;
            b.warAt = now + (Math.abs(b.name.hashCode()) % 7);
            LivingEntity foe = null; double fd = 1e9;
            for (Player o : p.getWorld().getPlayers()) {
                if (o == p || !st.hostile(b.name, o.getName()) || !valid(b, o, 160, true)) continue;
                double dd = score(b, o); if (dd < fd) { fd = dd; foe = o; }
            }
            b.warCache = foe;
            if (foe != null) return foe;
        }
        // teamwork: help a teammate who is already fighting
        if (st.b("teamwork")) {
            LivingEntity help = null; double hd = 1e9;
            for (Map.Entry<UUID, List<Bot>> sqe : pl.squads.entrySet()) {
                Bot o = null; for (Bot c : sqe.getValue()) if (c != b && team(b, c) && c.p.getWorld().equals(p.getWorld()) && dist(p, c.p) <= 24) { o = c; break; }
                if (o == null) continue;
                Entity e = Bukkit.getEntity(sqe.getKey());
                if (e instanceof LivingEntity le && !(le instanceof Player lp && pl.isBot(lp) && team(b, pl.bot(lp.getName()))) && valid(b, le, vd, true)) { double dd = dist(p, le); if (dd < hd) { hd = dd; help = le; } }
            }
            if (help != null) return help;
        }
        LivingEntity best = null; double bd = 1e9;
        for (Entity e : p.getNearbyEntities(vd, vd, vd)) {
            if (!(e instanceof LivingEntity le) || !valid(b, le, vd, false)) continue;
            boolean want = false;
            if (le instanceof Player o && st.hostile(b.name, o.getName())) want = true;
            else if (st.b("auto-target")) {
                if (le instanceof Player o) want = pl.isBot(o) ? st.b("target-bots") : st.b("target-players");
                else want = st.b("target-mobs") && le instanceof Enemy;
            }
            if (!want) continue;
            double d = score(b, le); if (d < bd) { bd = d; best = le; }
        }
        if (best != null) b.sticky = best;
        return best;
    }
    /** each bot picks targets its own way: nearest, weakest, stays on one, or whoever is on the leader */
    double score(Bot b, LivingEntity le) {
        double d = dist(b.p, le);
        if (!st.b("personalities")) return d;
        switch (b.pick) {
            case 1 -> { return d * 0.4 + le.getHealth() * 1.2; }
            case 2 -> { return b.sticky != null && b.sticky.equals(le) ? d - 12 : d; }
            case 3 -> { Entity ld = leaderEnt(b); return ld != null && ld.getWorld().equals(le.getWorld()) ? d * 0.4 + dist(ld, le) : d; }
            default -> { return d; }
        }
    }
    /** same faction, or both without a faction */
    boolean team(Bot a, Bot c) {
        if (a == null || c == null) return false;
        Store.Faction fa = st.factionOf(a.name), fc = st.factionOf(c.name);
        return fa == fc;
    }
    /** bots on our team fighting the same target, sorted by name so each one gets a fixed spot */
    List<Bot> squad(Bot b, LivingEntity t) {
        List<Bot> l = new ArrayList<>(); l.add(b);
        for (Bot o : pl.squads.getOrDefault(t.getUniqueId(), List.of())) if (o != b && team(b, o) && o.p.getWorld().equals(t.getWorld()) && dist(o.p, t) < 32) l.add(o);
        l.sort(Comparator.comparing(o -> o.name));
        return l;
    }
    boolean valid(Bot b, LivingEntity e, double range, boolean ordered) {
        if (e.equals(b.p) || e.isDead() || !e.isValid() || e instanceof ArmorStand || !e.getWorld().equals(b.p.getWorld())) return false;
        if (dist(b.p, e) > range) return false;
        if (!ordered) { Long ig = b.ignore.get(e.getUniqueId()); if (ig != null) { if (pl.ticks < ig) return false; b.ignore.remove(e.getUniqueId()); } }
        if (e instanceof Player o) {
            Bot ob = pl.bot(o.getName()); if (ob != null && ob.hidden) return false;
            if (b.squad != null && b.squad.equalsIgnoreCase(pl.squadOf(o))) return false;   // never our own squad or our leader
            if (!st.b("attack-invincible") && (o.getGameMode() == GameMode.CREATIVE || o.getGameMode() == GameMode.SPECTATOR)) return false;
            if (!ordered && st.sameFaction(b.name, o.getName()) && !st.b("friendly-fire")) return false;
        }
        return true;
    }

    // =================================================================== fighting
    /** the target's real speed, measured from its position each tick */
    void track(Bot b, LivingEntity t) {
        Location l = t.getLocation();
        if (t.getUniqueId().equals(b.tId) && b.tLast != null && b.tLast.getWorld().equals(l.getWorld())) {
            Vector now = l.toVector().subtract(b.tLast.toVector());
            if (now.lengthSquared() > 25) now.zero();
            b.tVel = b.tVel.multiply(0.5).add(now.multiply(0.5));
        } else b.tVel = new Vector();
        b.tId = t.getUniqueId(); b.tLast = l.clone();
    }
    Vector vel(Bot b, LivingEntity t) { return t instanceof Player o && !pl.isBot(o) ? b.tVel.clone() : t.getVelocity().clone(); }

    void fight(Bot b, LivingEntity t, long now) {
        Player p = b.p; double d = dist(p, t);
        track(b, t);
        double hp = p.getHealth(), max = maxHp(p);
        if (antiMace(b, t, now)) return;
        if (st.b("personalities") && !b.rage && b.brave < 0.3 && now - b.fightStart < 50 && d > 3.2 && d < 8 && squad(b, t).size() < 2) {
            aim(b, t, now); b.forward = d < 5 ? -0.4f : 0; b.strafe = 0.8f * b.strafeDir; if (rnd.nextInt(20) == 0) b.strafeDir = -b.strafeDir; return;   // waits for a teammate to go in first
        }
        if (placeStep(b, now)) { approach(b, t, d, st.d("melee-range"), now); return; }
        PlayerInventory inv = p.getInventory();
        // golden apple mid-fight when low (backs off while eating)
        if (st.b("auto-eat") && hp < max * 0.45 && now - b.lastGap > 70 && d > 2.2) {
            int g = slotOf(inv, s -> s.getType() == Material.ENCHANTED_GOLDEN_APPLE || s.getType() == Material.GOLDEN_APPLE);
            if (g >= 0 && !p.hasCooldown(inv.getItem(g).getType())) { if (b.blocking) { Nms.stopUsing(b.nms); b.blocking = false; } toHand(p, g); Nms.startUsing(b.nms, false); b.eatTicks = 34; b.lastGap = now; return; }
        }
        // ender pearl to close the gap
        if (st.b("pearls") && d > 14 && d < 45 && now - b.lastPearl > 80 && skill(b) >= 0.4 && has(inv, Material.ENDER_PEARL) && !p.hasCooldown(Material.ENDER_PEARL)) { pearl(b, t, now); return; }
        // retreat when low
        if (st.b("retreat") && !b.rage && hp < max * (st.b("personalities") ? b.hpBail : b.style.retreatHp * 1.2) && d < 10) {
            if (st.b("cobwebs") && d < 3.5) cobweb(b, t, now);
            Vector away = p.getLocation().toVector().subtract(t.getLocation().toVector()).setY(0);
            if (away.lengthSquared() < 0.01) away = new Vector(1, 0, 0);
            if (st.b("glance-back") && !god(b) && now >= b.nextGlance) { b.idleUntil = now + 4 + rnd.nextInt(4); b.nextGlance = now + 18 + rnd.nextInt(25); }
            if (now < b.idleUntil) face(b, t.getEyeLocation(), aimStep(b) * 2);
            else face(b, p.getLocation().clone().add(away.normalize().multiply(5)).add(0, 1.6, 0), aimStep(b) * 2);
            run(b, true, now);
            if (st.b("auto-shield") && d < 3.3 && t instanceof Player rp && facing(rp, p) && rp.getAttackCooldown() > 0.9f) shield(b, now, 10);
            return;
        }
        // pick a fighting style
        boolean canCrystal = st.b("crystal-pvp") && has(inv, Material.END_CRYSTAL) && has(inv, Material.OBSIDIAN) && d > 2.5 && d < 6;
        boolean canAnchor = st.b("anchor-pvp") && has(inv, Material.RESPAWN_ANCHOR) && has(inv, Material.GLOWSTONE) && p.getWorld().getEnvironment() != World.Environment.NETHER && d > 2.5 && d < 6;
        boolean canRanged = st.b("ranged") && (has(inv, Material.BOW) || has(inv, Material.CROSSBOW)) && hasArrows(inv) && d > st.d("ranged-min-range") && d < st.d("ranged-max-range");
        boolean canMace = st.b("mace") && has(inv, Material.MACE) && has(inv, Material.WIND_CHARGE) && d < 7;
        boolean canCart = st.b("cart-pvp") && skill(b) >= 0.5 && has(inv, s -> s.getType().name().endsWith("RAIL")) && has(inv, Material.TNT_MINECART)
                && (has(inv, Material.BOW) || has(inv, Material.CROSSBOW)) && hasArrows(inv) && d > 2.8 && d < 9 && now - b.lastCart > (god(b) ? 40 : 80);
        if (canCart && cart(b, t, now)) return;
        if (st.b("fullbox") && d < 5 && webbed(t)) fullbox(b, t, now);
        if (canCrystal && now - b.lastCrystal > 12) { crystal(b, t, now); return; }
        if (canAnchor && now - b.lastAnchor > 25) { anchor(b, t, now); return; }
        if (canRanged && !(d < st.d("melee-range") + 1)) { ranged(b, t, d, now); return; }
        if (canMace) { mace(b, t, d, now); return; }
        melee(b, t, d, now);
    }

    /** someone wind-charged up above us with a mace: look up and block with a shield (offhand, or pulled from the hotbar) */
    boolean antiMace(Bot b, LivingEntity t, long now) {
        Player p = b.p;
        boolean threat = false;
        if (st.b("anti-mace") && t instanceof Player o && !o.isOnGround()) {
            double dy = o.getLocation().getY() - p.getLocation().getY(), fl = flat(o.getLocation(), p.getLocation());
            boolean maceUser = o.getInventory().getItemInMainHand().getType() == Material.MACE || o.getInventory().contains(Material.MACE);
            boolean shieldReady = p.getCooldown(Material.SHIELD) == 0 && (hasOff(p, Material.SHIELD) || has(p.getInventory(), Material.SHIELD));
            threat = maceUser && shieldReady && dy > 2.2 && fl < 7 + dy * 0.3;
        }
        if (!threat) {
            if (b.antiMace) { Nms.stopUsing(b.nms); b.blocking = false; b.antiMace = false; }
            b.maceSeen = 0;
            return false;
        }
        if (b.maceSeen == 0) b.maceSeen = now;
        face(b, t.getLocation().clone().add(0, 0.9, 0), Math.max(aimStep(b) * 1.5, 25));
        if (now - b.maceSeen < react(b)) return false;
        if (!b.antiMace) {
            if (b.blocking) { Nms.stopUsing(b.nms); b.blocking = false; }
            if (hasOff(p, Material.SHIELD)) Nms.startUsing(b.nms, true);
            else { toHand(p, slotOf(p.getInventory(), s -> s.getType() == Material.SHIELD)); Nms.startUsing(b.nms, false); }
            b.blocking = true; b.antiMace = true; b.shieldUntil = now + 80;
        }
        p.setSprinting(false);
        b.forward = 0; b.strafe = 0.4f * b.strafeDir;
        return true;
    }

    void melee(Bot b, LivingEntity t, double d, long now) {
        Player p = b.p; double range = st.d("melee-range"), sk = skill(b);
        if (b.drawTicks > 0) { Nms.stopUsing(b.nms); b.drawTicks = 0; }
        // stun: the tick after the axe broke their shield, swap to the sword/mace and hit again
        if (b.stunAt > 0 && now >= b.stunAt) {
            b.stunAt = -1;
            hold(p, has(p.getInventory(), Material.MACE) && !st.b("prefer-sword") ? (s -> s.getType() == Material.MACE) : swordFirst());
            face(b, t.getLocation().clone().add(0, t.getHeight() * 0.75, 0), Math.max(aimStep(b) * 2, 45));
            if (d <= range + 0.4 && blocker(b, t) == null && looking(b, t, range)) { b.lastAttack = now; p.attack(t); p.swingMainHand(); }
            if (st.b("stun-web") && roll(sk * 100)) webUnder(b, t, now);
            return;
        }
        boolean blockingTarget = t instanceof Player o && o.isBlocking();
        boolean breakShield = st.b("shield-break") && blockingTarget && has(p.getInventory(), a -> a.getType().name().endsWith("_AXE"))
                && roll(st.i("shield-break-chance") * (0.4 + 0.6 * sk));
        if (st.b("auto-weapon")) hold(p, breakShield ? axe() : weapon());
        aim(b, t, now);
        // shields: block an incoming swing, a falling mace, or when low
        if ((hasOff(p, Material.SHIELD) || (st.b("auto-shield") && has(p.getInventory(), Material.SHIELD))) && p.getCooldown(Material.SHIELD) == 0) {
            // only block when the enemy can actually hit us: in their reach, looking at us, swing charged
            boolean canHitMe = t instanceof Player o && d <= 3.3 && facing(o, p) && o.getAttackCooldown() > 0.9f;
            boolean maceDrop = st.b("shield-mace") && t instanceof Player o2 && o2.getInventory().getItemInMainHand().getType() == Material.MACE && !o2.isOnGround() && vel(b, t).getY() < -0.1 && t.getLocation().getY() > p.getLocation().getY() + 1.5;
            boolean low = p.getHealth() < maxHp(p) * 0.4;
            if (!b.blocking && now >= b.shieldNext && (canHitMe || maceDrop)) {
                b.shieldNext = now + 8 + rnd.nextInt(8);   // decide once in a while, not every tick
                if (maceDrop || roll(20 + b.style.shield + (low ? 30 : 0))) { shield(b, now, maceDrop ? 30 : 8 + rnd.nextInt(8)); if (maceDrop) b.antiMace = true; }
            }
        }
        if (b.blocking) {
            boolean stillThreat = b.antiMace || (t instanceof Player o3 && d <= 3.6 && o3.getAttackCooldown() > 0.3f);
            if (now >= b.shieldUntil || !stillThreat) { Nms.stopUsing(b.nms); b.blocking = false; b.antiMace = false; b.shieldNext = now + 6; }
            else { approach(b, t, d, range, now); return; }
        }
        approach(b, t, d, range, now);
        // s-tap: tap S for a couple of ticks after a sprint hit, then sprint back in
        if (b.tapTicks > 0) { b.tapTicks--; b.forward = -1; p.setSprinting(false); }
        else if (b.wtapTicks > 0) { b.wtapTicks--; b.forward = 0; p.setSprinting(false); }
        // stun web: drop a web under them when they're close
        if (st.b("stun-web") && d < 3.2 && now - b.lastCobweb > 160 - 80 * sk && roll(3 + 5 * sk)) webUnder(b, t, now);
        if (d > range) { b.critWait = -1; return; }
        double need = god(b) ? b.needNext : Math.min(1, (0.55 + 0.4 * sk) * b.needNext); // varies every swing
        boolean ready = p.getAttackCooldown() >= need && now - b.lastAttack >= st.i("attack-cooldown");
        if (!ready) {
            if (st.b("air-swings") && !god(b) && d < range + 1.5 && b.critWait < 0 && roll(st.d("air-swing-chance") * (b.p.getHealth() < maxHp(b.p) * 0.3 && st.b("panic") ? 2.5 : 1))) p.swingMainHand();
            return;
        }
        // crit spam: jump, hit on the way down
        if (b.critWait < 0) {
            // crit spam unless they're running away (then sprint-hit + s-tap to keep up)
            Vector tv = vel(b, t); Vector away = t.getLocation().toVector().subtract(p.getLocation().toVector()).setY(0);
            boolean fleeing = away.lengthSquared() > 0.01 && tv.clone().setY(0).dot(away.normalize()) > 0.12;
            boolean webbedT = webbed(t);
            double chance = (god(b) ? (fleeing ? 25 : 100) : st.b("crit-spam") ? (fleeing ? 15 : 25 + 75 * sk) : 30 * sk) + b.style.crit;
            b.critPlan = st.b("criticals") && !breakShield && !p.isInWater() && p.getLocation().getBlock().getType() != Material.COBWEB && (webbedT || roll(chance));
        }
        if (b.critPlan) {
            if (b.critWait < 0) { if (Nms.onGround(b.nms)) { Nms.jumpNow(b.nms); b.critWait = st.i("crit-fall-ticks") + 6; } return; }
            b.critWait--;
            boolean falling = !Nms.onGround(b.nms) && p.getVelocity().getY() < 0;
            if (!falling && b.critWait > 0) return;
            p.setSprinting(false); // sprinting cancels crits
        }
        boolean sprintHit = p.isSprinting();
        long before = b.lastAttack;
        hit(b, t, now);
        if (b.lastAttack != before) b.needNext = god(b) ? 0.93 + rnd.nextDouble() * 0.07 : (st.b("panic") && p.getHealth() < maxHp(p) * 0.3 ? 0.6 + rnd.nextDouble() * 0.3 : 0.85 + rnd.nextDouble() * 0.2);
        b.critWait = -1;
        if (breakShield && st.b("stun") && roll(30 + 70 * sk)) b.stunAt = now + 1;
        if (sprintHit && (st.b("s-tap") || st.b("w-tap")) && (god(b) || roll(20 + 80 * sk + b.style.stap))) {
            boolean w = st.b("w-tap") && (!st.b("s-tap") || rnd.nextBoolean());
            if (w) b.wtapTicks = 1 + rnd.nextInt(2); else b.tapTicks = 2 + rnd.nextInt(2);
        }
    }

    /** keep a little room from teammates so they don't stack in one clump */
    void spread(Bot b) {
        Player p = b.p; Location l = p.getLocation(); double rx = 0, rz = 0;
        for (Entity e : p.getNearbyEntities(1.8, 1.5, 1.8)) {
            if (!(e instanceof Player o) || !pl.isBot(o)) continue;
            double dx = l.getX() - o.getLocation().getX(), dz = l.getZ() - o.getLocation().getZ(), dd = Math.max(0.15, Math.sqrt(dx * dx + dz * dz));
            double w = (1.8 - dd) / 1.8; rx += dx / dd * w; rz += dz / dd * w;
        }
        if (rx * rx + rz * rz < 0.01) return;
        double yaw = Math.toRadians(l.getYaw());
        double fwd = rx * -Math.sin(yaw) + rz * Math.cos(yaw), left = rx * Math.cos(yaw) + rz * Math.sin(yaw);
        b.forward = (float) Math.max(-1, Math.min(1, b.forward + fwd * 1.2));
        b.strafe = (float) Math.max(-1, Math.min(1, b.strafe + left * 1.2));
    }
    /** target is above us: find stairs/slabs/ladders nearby that go up toward them */
    Location climbGoal(Bot b, LivingEntity t, long now) {
        Player p = b.p;
        if (now < b.climbAt) return b.climb;
        b.climbAt = now + 8;
        Location me = p.getLocation(); int bx = me.getBlockX(), by = me.getBlockY(), bz = me.getBlockZ();
        double ty = t.getLocation().getY(); Location best = null; double bs = 1e9;
        for (int dx = -14; dx <= 14; dx++) for (int dz = -14; dz <= 14; dz++) for (int dy = -1; dy <= 2; dy++) {
            org.bukkit.block.Block k = p.getWorld().getBlockAt(bx + dx, by + dy, bz + dz);
            String n = k.getType().name();
            if (!(n.endsWith("_STAIRS") || n.endsWith("_SLAB") || n.equals("LADDER") || n.equals("SCAFFOLDING"))) continue;
            if (!k.getRelative(0, 1, 0).isPassable() || !k.getRelative(0, 2, 0).isPassable()) continue;
            if (k.getY() + 1 > ty + 0.5) continue;
            double score = Math.sqrt(dx * dx + dz * dz) + k.getLocation().distance(t.getLocation()) * 0.5 - dy * 3;
            if (score < bs) { bs = score; best = k.getLocation().add(0.5, 1, 0.5); }
        }
        return b.climb = best;
    }
    void approach(Bot b, LivingEntity t, double d, double range, long now) {
        Player p = b.p; double sk = skill(b);
        double above = t.getLocation().getY() - p.getLocation().getY();
        if (above > 1.8 && flat(p.getLocation(), t.getLocation()) < 24) {
            Location g = climbGoal(b, t, now);
            if (g != null) {
                face(b, g.clone().add(0, 1.4, 0), Math.max(aimStep(b) * 2, 30));
                b.forward = 1; b.strafe = 0; run(b, true, now);
                if (p.getLocation().getBlock().getType() == Material.LADDER || flat(p.getLocation(), g) < 1.2) b.jump = true;
                unstick(b); spread(b);
                return;
            }
        } else b.climb = null;
        range += b.prefRange * 0.5 + b.style.range;
        if (b.style == Style.RUSHER && d > range) { b.forward = 1; run(b, true, now); }
        if (now < b.pauseUntil && d < range + 3) { b.forward = 0; b.strafe = 0; return; } // a human-like hesitation
        if (!god(b) && d < range + 2 && rnd.nextInt(140) == 0) b.pauseUntil = now + 3 + rnd.nextInt(8);
        if (d > range - 0.6) { b.forward = 1; run(b, d > 6, now); if (st.b("personalities") && d > range + 3 && d < 18) b.strafe = (float) Math.max(-1, Math.min(1, b.flank * 0.5)); }
        else if (d < 1.2) b.forward = -0.5f;
        else b.forward = (float) (rnd.nextDouble() * 0.6 - 0.2); // small random in/out steps instead of standing still
        // strafe: random direction changes at random times, random strength
        if (now >= b.nextStrafeFlip) {
            if (rnd.nextInt(3) != 0) b.strafeDir = -b.strafeDir;
            b.strafeAmt = (float) (b.style.strafe * (0.6 + rnd.nextDouble() * 0.6) * (0.6 + 0.5 * sk));
            b.nextStrafeFlip = now + b.style.flipMin + rnd.nextInt(Math.max(1, b.style.flipMax - b.style.flipMin));
        }
        if (d < range + 2.5) b.strafe = (float) (b.strafeAmt * b.wobble) * b.strafeDir;
        // the odd random hop while circling
        if (d < range + 2 && now >= b.nextHop && Nms.onGround(b.nms) && b.critWait < 0) { if (rnd.nextDouble() < b.style.hop * 2) b.jump = true; b.nextHop = now + 10 + rnd.nextInt(40); }
        // teamwork: spread around the target instead of stacking on one side
        if (st.b("teamwork") && d < 32) {
            List<Bot> sq = squad(b, t);
            if (sq.size() > 1) {
                int idx = sq.indexOf(b);
                // each bot owns a fixed angle around the target, and fans out to it early so they don't arrive in one pack
                double base = (Math.floorMod(t.getUniqueId().getLeastSignificantBits(), 628L)) / 100.0;
                double ang = base + idx * 2 * Math.PI / sq.size() + Math.sin(now / 40.0 + idx) * 0.25;
                double r = Math.max(1.8, range - 0.5);
                if (d > range + 3) r = Math.min(Math.max(r, d * 0.6), 9);
                Location spot = t.getLocation().clone().add(Math.cos(ang) * r, 0, Math.sin(ang) * r);
                Vector go = spot.toVector().subtract(p.getLocation().toVector()).setY(0);
                if (go.lengthSquared() > 0.6) {
                    double yaw = Math.toRadians(p.getLocation().getYaw());
                    double fwd = go.getX() * -Math.sin(yaw) + go.getZ() * Math.cos(yaw), left = go.getX() * Math.cos(yaw) + go.getZ() * Math.sin(yaw);
                    double len = Math.max(Math.abs(fwd), Math.abs(left));
                    b.forward = (float) Math.max(-1, Math.min(1, b.forward * 0.4 + fwd / len * 0.8));
                    b.strafe = (float) Math.max(-1, Math.min(1, b.strafe * 0.3 + left / len * 0.9));
                }
                // don't stand right in front of a teammate's swing
                for (Bot o : sq) if (o != b && dist(o.p, p) < 1.3) { b.strafe = b.strafeDir; break; }
            }
        }
    }

    /** like a real crosshair: a web or wall between us and them eats the click */
    Block blocker(Bot b, LivingEntity t) {
        Location eye = b.p.getEyeLocation();
        Block first = null;
        for (double f : new double[]{0.85, 0.5, 0.2}) {
            Location aimAt = t.getLocation().clone().add(0, t.getHeight() * f, 0);
            Vector dir = aimAt.toVector().subtract(eye.toVector()); double len = dir.length(); if (len < 0.05) return null;
            org.bukkit.util.RayTraceResult r = eye.getWorld().rayTraceBlocks(eye, dir.normalize(), len, FluidCollisionMode.NEVER, false);
            Block hb = r == null ? null : r.getHitBlock();
            if (hb == null || !(hb.getType() == Material.COBWEB || hb.getType().isOccluding())) return null; // clear shot at this part of them
            if (first == null) first = hb;
        }
        return first;
    }
    /** is the crosshair actually on them? */
    boolean looking(Bot b, LivingEntity t, double reach) {
        Location eye = b.p.getEyeLocation();
        return t.getBoundingBox().expand(god(b) ? 0.2 : 0.1).rayTrace(eye.toVector(), eye.getDirection(), reach + 1) != null;
        spread(b);
    }
    void hit(Bot b, LivingEntity t, long now) {
        Player p = b.p;
        Material held = p.getInventory().getItemInMainHand().getType();
        if (held != b.lastHeld) { b.lastHeld = held; if (st.b("hotbar-delay") && !god(b)) b.switchReady = now + 1 + rnd.nextInt(2 + (int) ((1 - skill(b)) * 4)); }
        if (now < b.switchReady) return;
        if (!looking(b, t, st.d("melee-range"))) return; // keep turning, no silent aim
        Block wall = blocker(b, t);
        if (wall != null) { // can't hit through it: cut the web like a player would, otherwise just swing
            if (wall.getType() == Material.COBWEB && wall.getLocation().add(0.5, 0.5, 0.5).distance(p.getEyeLocation()) < 4.5) breakWeb(b, wall, now);
            return;
        }
        b.lastAttack = now;
        double miss = god(b) ? 0 : st.d("miss-chance") * (1.6 - 1.4 * skill(b));
        if (roll(miss)) { p.swingMainHand(); return; }
        p.attack(t); p.swingMainHand();
    }

    /** is o looking roughly at p */
    static boolean facing(Player o, Player p) {
        Vector to = p.getLocation().toVector().subtract(o.getLocation().toVector()).setY(0);
        if (to.lengthSquared() < 0.01) return true;
        Vector dir = o.getLocation().getDirection().setY(0);
        return dir.lengthSquared() > 0 && dir.normalize().dot(to.normalize()) > 0.6;
    }
    void shield(Bot b, long now, int ticks) {
        if (b.blocking) return;
        Player p = b.p;
        if (hasOff(p, Material.SHIELD)) Nms.startUsing(b.nms, true);
        else { int sl = slotOf(p.getInventory(), s -> s.getType() == Material.SHIELD); if (sl < 0) return; toHand(p, sl); Nms.startUsing(b.nms, false); } b.blocking = true; b.shieldUntil = now + Math.max(ticks, st.i("shield-raise-ticks"));
    }

    // ------------------------------------------------------------------- knockback (vanilla resets it for players; we put it back)
    void knockback(Bot b, double ax, double az, float yaw, boolean sprint, int kbLevel) {
        Player p = b.p; if (!p.isOnline() || p.isDead()) return;
        AttributeInstance kr = p.getAttribute(Attribute.KNOCKBACK_RESISTANCE);
        double res = 1 - Math.max(0, Math.min(1, kr == null ? 0 : kr.getValue()));
        if (res <= 0) return;
        Vector v = p.getVelocity(); boolean ground = Nms.onGround(b.nms);
        double dx = ax - p.getLocation().getX(), dz = az - p.getLocation().getZ(), len = Math.hypot(dx, dz);
        if (len < 1e-4) { dx = rnd.nextDouble() - 0.5; dz = rnd.nextDouble() - 0.5; len = Math.hypot(dx, dz); }
        double s = 0.4 * res;
        double vx = v.getX() / 2 - dx / len * s, vz = v.getZ() / 2 - dz / len * s, vy = ground ? Math.min(0.4, v.getY() / 2 + s) : v.getY();
        double extra = ((sprint ? 1 : 0) + kbLevel) * 0.5 * res;
        if (extra > 0) {
            double r = Math.toRadians(yaw);
            vx = vx / 2 - Math.sin(r) * extra; vz = vz / 2 + Math.cos(r) * extra;
            if (ground) vy = Math.min(0.4, vy / 2 + extra);
        }
        // jump reset: jump the moment you get hit to take less knockback
        if (ground && st.b("jump-reset") && (god(b) || roll(85 * skill(b) + b.style.jumpReset))) { vy = 0.42; vx *= 0.65; vz *= 0.65; }
        p.setVelocity(new Vector(vx, vy, vz));
    }

    // ------------------------------------------------------------------- cobweb escape with a water bucket
    boolean webEscape(Bot b, long now) {
        Player p = b.p; Block feet = p.getLocation().getBlock(), head = feet.getRelative(0, 1, 0);
        Block web = feet.getType() == Material.COBWEB ? feet : head.getType() == Material.COBWEB ? head : null;
        if (web == null) { b.webTicks = 0; return false; }
        PlayerInventory inv = p.getInventory();
        if (!st.b("web-escape")) return false;
        if (!has(inv, Material.WATER_BUCKET)) { if (++b.webTicks >= 2 + react(b)) { breakWeb(b, web, now); return true; } return false; }
        if (++b.webTicks < 2 + react(b)) return false;
        b.webTicks = 0;
        if (b.blocking) { Nms.stopUsing(b.nms); b.blocking = false; b.antiMace = false; }
        face(b, feet.getLocation().add(0.5, 0.1, 0.5), 180);
        toHand(p, slotOf(inv, s -> s.getType() == Material.WATER_BUCKET));
        ItemStack hand = inv.getItemInMainHand();
        if (hand.getType() != Material.WATER_BUCKET) return false;
        if (hand.getAmount() > 1) { hand.setAmount(hand.getAmount() - 1); inv.setItemInMainHand(hand); inv.addItem(new ItemStack(Material.BUCKET)); }
        else inv.setItemInMainHand(new ItemStack(Material.BUCKET));
        if (head.getType() == Material.COBWEB && head != web) head.setType(Material.AIR);
        if (feet.getType() == Material.COBWEB && feet != web) feet.setType(Material.AIR);
        web.setType(Material.WATER);
        p.swingMainHand();
        final Block w = web;
        // pick the water back up a moment later
        Bukkit.getScheduler().runTaskLater(pl, () -> {
            if (w.getType() == Material.WATER && w.getBlockData() instanceof org.bukkit.block.data.Levelled lv && lv.getLevel() == 0) w.setType(Material.AIR);
            if (!p.isOnline()) return;
            int sl = slotOf(p.getInventory(), s -> s.getType() == Material.BUCKET);
            if (sl >= 0) { ItemStack bk = p.getInventory().getItem(sl); bk.setAmount(bk.getAmount() - 1); p.getInventory().setItem(sl, bk.getAmount() > 0 ? bk : null); p.getInventory().addItem(new ItemStack(Material.WATER_BUCKET)); }
        }, 12L + rnd.nextInt(6));
        return true;
    }

    // ------------------------------------------------------------------- fast re-totem after a pop
    void retotem(Bot b, long now) {
        Player p = b.p; PlayerInventory inv = p.getInventory();
        if (!st.b("auto-totem") || inv.getItemInOffHand().getType() == Material.TOTEM_OF_UNDYING || !has(inv, Material.TOTEM_OF_UNDYING) || b.antiMace) { b.retotemAt = 0; return; }
        if (!(st.b("totem-priority") || inv.getItemInOffHand().getType().isAir() || p.getHealth() < maxHp(p) * 0.5)) return;
        if (b.retotemAt == 0) { b.retotemAt = now + 1 + react(b); return; }
        if (now >= b.retotemAt) { if (b.blocking) { Nms.stopUsing(b.nms); b.blocking = false; } toOff(p, Material.TOTEM_OF_UNDYING); b.retotemAt = 0; }
    }

    // ------------------------------------------------------------------- ender pearl
    void pearl(Bot b, LivingEntity t, long now) {
        Player p = b.p; Location e = p.getEyeLocation(), to = t.getLocation();
        double dx = to.getX() - e.getX(), dz = to.getZ() - e.getZ(), x = Math.hypot(dx, dz), y = to.getY() - e.getY();
        double v = 1.5, g = 0.03, disc = v * v * v * v - g * (g * x * x + 2 * y * v * v);
        b.lastPearl = now;
        if (disc < 0) return;
        double ang = Math.atan((v * v - Math.sqrt(disc)) / (g * x)) * (1 + x * 0.004); // a bit higher for air drag
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz)), pitch = (float) -Math.toDegrees(ang);
        look(b, yaw, pitch);
        hold(p, s -> s.getType() == Material.ENDER_PEARL);
        p.launchProjectile(EnderPearl.class);
        take(p.getInventory(), Material.ENDER_PEARL);
        p.setCooldown(Material.ENDER_PEARL, 20);
        p.swingMainHand();
    }

    /** the block at their feet, only if they're standing on something solid (no webs in mid-air) */
    static Block feetSpot(LivingEntity t) {
        Block f = t.getLocation().getBlock();
        if (!f.getType().isAir()) return null;
        Block below = f.getRelative(0, -1, 0);
        if (!below.getType().isSolid() || t.getLocation().getY() - f.getY() > 0.3) return null;
        return f;
    }
    void breakWeb(Bot b, Block w, long now) {
        Player p = b.p;
        face(b, w.getLocation().add(0.5, 0.5, 0.5), 180);
        boolean sword = p.getInventory().getItemInMainHand().getType().name().endsWith("_SWORD") || p.getInventory().getItemInMainHand().getType() == Material.SHEARS;
        if (!sword) hold(p, s -> s.getType().name().endsWith("_SWORD") || s.getType() == Material.SHEARS);
        p.swingMainHand();
        if (++b.webBreak >= (sword ? 4 : 18)) { b.webBreak = 0; p.breakBlock(w); }
    }
    static boolean webbed(LivingEntity t) {
        Block f = t.getLocation().getBlock();
        return f.getType() == Material.COBWEB || f.getRelative(0, 1, 0).getType() == Material.COBWEB;
    }
    static boolean buildBlock(ItemStack s) {
        Material m = s.getType();
        if (!m.isBlock() || !m.isSolid() || m.hasGravity() || m.isInteractable()) return false;
        String n = m.name();
        return m == Material.OBSIDIAN || m == Material.CRYING_OBSIDIAN || n.endsWith("_PLANKS") || n.contains("COBBLE") || n.endsWith("STONE") || n.endsWith("DEEPSLATE")
                || m == Material.DIRT || m == Material.NETHERRACK || n.endsWith("_BRICKS") || n.equals("BLACKSTONE") || n.endsWith("TERRACOTTA") || n.endsWith("_CONCRETE");
    }
    /** they're stuck in a web: the closest teammate boxes them in (sides + roof), leaving our hitting side open at the feet */
    void fullbox(Bot b, LivingEntity t, long now) {
        Player p = b.p; PlayerInventory inv = p.getInventory();
        if (now - b.lastBox < (god(b) ? 1 : 3) || !has(inv, Brain::buildBlock)) return;
        for (Bot o : pl.squads.getOrDefault(t.getUniqueId(), List.of())) if (o != b && team(b, o) && dist(o.p, t) < dist(p, t) - 0.3) return; // a closer teammate builds
        Block f = t.getLocation().getBlock();
        Vector me = p.getLocation().toVector().subtract(t.getLocation().toVector()).setY(0);
        int ox = 0, oz = 0;
        if (Math.abs(me.getX()) > Math.abs(me.getZ())) ox = me.getX() > 0 ? 1 : -1; else oz = me.getZ() > 0 ? 1 : -1;
        int[][] sides = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        List<Block> want = new ArrayList<>();
        for (int[] sd : sides) want.add(f.getRelative(sd[0], 1, sd[1]));          // head level, all sides
        want.add(f.getRelative(0, 2, 0));                                        // roof
        for (int[] sd : sides) if (sd[0] != ox || sd[1] != oz) want.add(f.getRelative(sd[0], 0, sd[1])); // feet level except our side
        for (Block w : want) {
            if (!(w.getType().isAir() || w.getType() == Material.WATER || w.getType() == Material.SHORT_GRASS)) continue;
            if (w.getLocation().add(0.5, 0.5, 0.5).distance(p.getEyeLocation()) > 4.6) continue;
            if (!w.getWorld().getNearbyEntities(w.getBoundingBox(), e -> e instanceof LivingEntity).isEmpty()) continue;
            int sl = slotOf(inv, s -> s.getType() == Material.OBSIDIAN); if (sl < 0) sl = slotOf(inv, Brain::buildBlock);
            if (sl < 0) break;
            if (plan(b, w, inv.getItem(sl).getType(), now, null)) b.lastBox = now;
            break;
        }
    }
    /** crossbow cart / bow insta-cart: rail + TNT minecart at their feet, then a flaming arrow into it */
    boolean cart(Bot b, LivingEntity t, long now) {
        Player p = b.p; PlayerInventory inv = p.getInventory();
        Block spot = feetSpot(t);
        if (spot == null) { Block g = t.getLocation().getBlock(); Vector dir = p.getLocation().toVector().subtract(t.getLocation().toVector()).setY(0);
            if (dir.lengthSquared() > 0.01) { dir.normalize(); Block n = g.getRelative((int) Math.round(dir.getX()), 0, (int) Math.round(dir.getZ())); if (n.getType().isAir() && n.getRelative(0, -1, 0).getType().isSolid()) spot = n; } }
        if (spot == null || spot.getLocation().add(0.5, 0.5, 0.5).distance(p.getEyeLocation()) > 5.5) return false;
        b.lastCart = now;
        boolean crossbow = has(inv, Material.CROSSBOW) && (!has(inv, Material.BOW) || rnd.nextBoolean());
        Material railType = inv.getItem(slotOf(inv, s -> s.getType().name().endsWith("RAIL"))).getType();
        final Block rail = spot;
        return plan(b, spot, railType, now, () -> Bukkit.getScheduler().runTaskLater(pl, () -> {
            if (!p.isOnline() || p.isDead() || !rail.getType().name().endsWith("RAIL") || !has(inv, Material.TNT_MINECART)) return;
            hold(p, s -> s.getType() == Material.TNT_MINECART);
            face(b, rail.getLocation().add(0.5, 0.1, 0.5), 180);
            org.bukkit.entity.minecart.ExplosiveMinecart cart = rail.getWorld().spawn(rail.getLocation().add(0.5, 0.1, 0.5), org.bukkit.entity.minecart.ExplosiveMinecart.class);
            take(inv, Material.TNT_MINECART); p.swingMainHand();
            Bukkit.getScheduler().runTaskLater(pl, () -> {
                if (!p.isOnline() || !cart.isValid()) return;
                hold(p, s -> s.getType() == (crossbow ? Material.CROSSBOW : Material.BOW));
                Location eye = p.getEyeLocation(); Vector to = cart.getLocation().add(0, 0.3, 0).toVector().subtract(eye.toVector());
                float yaw = (float) Math.toDegrees(Math.atan2(-to.getX(), to.getZ())), pitch = (float) -Math.toDegrees(Math.atan2(to.getY(), Math.hypot(to.getX(), to.getZ())));
                look(b, yaw, pitch);
                Arrow ar = p.launchProjectile(Arrow.class, to.normalize().multiply(crossbow ? 3.15 : 3.0));
                ar.setFireTicks(200); ar.setPickupStatus(AbstractArrow.PickupStatus.CREATIVE_ONLY);
                takeArrow(inv);
                Bukkit.getScheduler().runTaskLater(pl, () -> { if (cart.isValid()) cart.explode(); }, 4L);
            }, god(b) ? 1L : 2L);
        }, 1L));
    }
    static void takeArrow(PlayerInventory inv) {
        for (int i = 0; i < 36; i++) { ItemStack s = inv.getItem(i); if (s != null && s.getType().name().endsWith("ARROW")) { s.setAmount(s.getAmount() - 1); inv.setItem(i, s.getAmount() > 0 ? s : null); return; } }
    }

    /** queue a block to place: the bot switches to it, looks at it, then places it (no silent placing) */
    boolean plan(Bot b, Block spot, Material item, long now, Runnable after) {
        if (b.placeSpot != null || spot == null || !has(b.p.getInventory(), item)) return false;
        b.placeSpot = spot; b.placeMat = item; b.placeUntil = now + 14; b.placeAfter = after;
        hold(b.p, s -> s.getType() == item);
        return true;
    }
    boolean placeStep(Bot b, long now) {
        if (b.placeSpot == null) return false;
        Player p = b.p; Block spot = b.placeSpot; Material m = b.placeMat;
        boolean free = spot.getType().isAir() || spot.getType() == Material.SHORT_GRASS || spot.getType() == Material.WATER;
        if (now > b.placeUntil || !free || !has(p.getInventory(), m) || spot.getLocation().add(0.5, 0.5, 0.5).distance(p.getEyeLocation()) > 5) { b.placeSpot = null; b.placeAfter = null; return false; }
        if (p.getInventory().getItemInMainHand().getType() != m) { hold(p, s -> s.getType() == m); return true; } // switch first, place next tick
        Location c = spot.getLocation().add(0.5, m == Material.COBWEB ? 0.5 : 0.15, 0.5);
        face(b, c, Math.max(aimStep(b) * 1.4, 20));
        Vector want = c.toVector().subtract(p.getEyeLocation().toVector()).normalize();
        if (p.getEyeLocation().getDirection().angle(want) > Math.toRadians(god(b) ? 14 : 9)) return true; // still turning
        Material put = m.name().endsWith("RAIL") ? m : m == Material.TNT_MINECART ? null : m;
        if (put != null) spot.setType(put);
        take(p.getInventory(), m); p.swingMainHand();
        if (m == Material.COBWEB) b.lastCobweb = now;
        Runnable after = b.placeAfter; b.placeSpot = null; b.placeAfter = null;
        if (after != null) after.run();
        return true;
    }
    /** a free ground spot one block from the target on the side away from `from` (where knockback will push them) */
    static Block behind(LivingEntity t, Location from) {
        Block g = t.getLocation().getBlock();
        Vector dir = t.getLocation().toVector().subtract(from.toVector()).setY(0);
        if (dir.lengthSquared() < 0.01) return null;
        dir.normalize();
        int[][] tries = {{(int) Math.round(dir.getX()), (int) Math.round(dir.getZ())}, {(int) Math.signum(dir.getX()), 0}, {0, (int) Math.signum(dir.getZ())}};
        for (int[] o : tries) {
            if (o[0] == 0 && o[1] == 0) continue;
            for (int dy = 0; dy >= -1; dy--) {
                Block s = g.getRelative(o[0], dy, o[1]);
                if (s.getType().isAir() && s.getRelative(0, -1, 0).getType().isSolid() && s.getRelative(0, 1, 0).isPassable()) return s;
            }
        }
        return null;
    }
    void webUnder(Bot b, LivingEntity t, long now) {
        // not right under them: next to them, on the side our hits knock them into
        if (now - b.lastCobweb < 40) return;
        plan(b, behind(t, b.p.getLocation()), Material.COBWEB, now, null);
    }
    void webUnderOld(Bot b, LivingEntity t, long now) {
        if (!has(b.p.getInventory(), Material.COBWEB)) return;
        Block f = feetSpot(t);
        if (f == null) return;
        f.setType(Material.COBWEB); take(b.p.getInventory(), Material.COBWEB); b.p.swingMainHand(); b.lastCobweb = now;
    }

    // ------------------------------------------------------------------- ranged
    void ranged(Bot b, LivingEntity t, double d, long now) {
        Player p = b.p; PlayerInventory inv = p.getInventory();
        boolean bow = has(inv, Material.BOW);
        hold(p, s -> s.getType() == (bow ? Material.BOW : Material.CROSSBOW));
        // keep the best distance, strafe
        double opt = st.d("ranged-optimal-range");
        if (d < opt - 3 && st.b("ranged-retreat")) b.forward = -1; else if (d > opt + 4) { b.forward = 1; run(b, d > opt + 10, now); }
        if (st.b("ranged-strafe")) { if (now > b.strafeSwitch) { b.strafeDir = -b.strafeDir; b.strafeSwitch = now + 25 + rnd.nextInt(40); } b.strafe = 0.8f * b.strafeDir; }
        Location aimAt = lead(b, t, d);
        face(b, aimAt, st.d("aim-speed"));
        if (bow) {
            if (!Nms.isUsing(b.nms)) { Nms.startUsing(b.nms, false); b.drawTicks = 0; }
            if (++b.drawTicks >= st.i("bow-draw-ticks")) { face(b, aimAt, 180); Nms.releaseUsing(b.nms); b.drawTicks = 0; b.lastAttack = now; }
        } else {
            ItemStack cb = inv.getItemInMainHand();
            boolean loaded = cb.getItemMeta() instanceof CrossbowMeta cm && cm.hasChargedProjectiles();
            if (loaded) { face(b, aimAt, 180); try { Nms.invoke(Nms.getField(b.nms, "gameMode"), "useItem", b.nms, Nms.invoke(b.nms, "level"), Nms.invoke(b.nms, "getItemInHand", Nms.hand(false)), Nms.hand(false)); } catch (Throwable ignored) {} b.lastAttack = now; }
            else { if (!Nms.isUsing(b.nms)) { Nms.startUsing(b.nms, false); b.drawTicks = 0; } if (++b.drawTicks >= 27) { Nms.releaseUsing(b.nms); b.drawTicks = 0; } }
        }
    }
    /** where to aim: the target's chest, moved forward by its speed and raised for the arrow drop */
    Location lead(Bot b, LivingEntity t, double d) {
        Location l = t.getLocation().clone().add(0, t.getHeight() * 0.6, 0);
        if (st.b("arrow-prediction")) {
            double ticks = d / 2.6;
            Vector v = vel(b, t); v.setY(Math.max(v.getY(), -0.1));
            l.add(v.multiply(ticks));
            l.add(0, 0.012 * ticks * ticks + d * 0.012, 0);
        }
        return l;
    }

    // ------------------------------------------------------------------- mace + wind charge
    void mace(Bot b, LivingEntity t, double d, long now) {
        Player p = b.p;
        if (b.macePhase == 0) {
            approach(b, t, d, 2.5, now);
            if (Nms.onGround(b.nms) && d < 5 && now - b.lastWind > 12) {
                hold(p, s -> s.getType() == Material.WIND_CHARGE);
                look(b, p.getLocation().getYaw(), 90);
                try { Nms.invoke(Nms.getField(b.nms, "gameMode"), "useItem", b.nms, Nms.invoke(b.nms, "level"), Nms.invoke(b.nms, "getItemInHand", Nms.hand(false)), Nms.hand(false)); } catch (Throwable ignored) {}
                Nms.jumpNow(b.nms);
                b.lastWind = now; b.macePhase = 1;
            } else { hold(p, weapon()); aim(b, t, now); if (d < st.d("melee-range") && p.getAttackCooldown() >= 0.95f) hit(b, t, now); }
            return;
        }
        hold(p, s -> s.getType() == Material.MACE);
        aim(b, t, now);
        Vector to = t.getLocation().toVector().subtract(p.getLocation().toVector()).setY(0);
        if (to.lengthSquared() > 1) b.forward = 1;
        boolean falling = p.getVelocity().getY() < 0 && !Nms.onGround(b.nms);
        if (falling && d < st.d("melee-range") + 0.8) { hit(b, t, now); b.macePhase = 0; }
        if (Nms.onGround(b.nms) && now - b.lastWind > 30) b.macePhase = 0;
    }

    // ------------------------------------------------------------------- crystal + anchor PvP
    void crystal(Bot b, LivingEntity t, long now) {
        Player p = b.p; World w = p.getWorld();
        aim(b, t, now);
        for (Entity e : t.getNearbyEntities(4, 3, 4)) if (e instanceof EnderCrystal c && dist(p, c) < 5) { face(b, c.getLocation(), 180); p.attack(c); p.swingMainHand(); b.lastCrystal = now; return; }
        Block base = spot(p, t); if (base == null) { melee(b, t, dist(p, t), now); return; }
        if (base.getType() != Material.OBSIDIAN && base.getType() != Material.BEDROCK) { base.setType(Material.OBSIDIAN); take(p.getInventory(), Material.OBSIDIAN); }
        w.spawn(base.getLocation().add(0.5, 1, 0.5), EnderCrystal.class, c -> c.setShowingBottom(false));
        take(p.getInventory(), Material.END_CRYSTAL);
        p.swingMainHand(); b.lastCrystal = now - 8;
    }
    void anchor(Bot b, LivingEntity t, long now) {
        Player p = b.p; aim(b, t, now);
        Block base = spot(p, t); if (base == null) { melee(b, t, dist(p, t), now); return; }
        Block a = base.getRelative(0, 1, 0);
        a.setType(Material.RESPAWN_ANCHOR);
        if (a.getBlockData() instanceof RespawnAnchor ra) { ra.setCharges(1); a.setBlockData(ra); }
        take(p.getInventory(), Material.RESPAWN_ANCHOR); take(p.getInventory(), Material.GLOWSTONE);
        p.swingMainHand();
        Location c = a.getLocation().add(0.5, 0.5, 0.5);
        Bukkit.getScheduler().runTaskLater(pl, () -> { if (a.getType() == Material.RESPAWN_ANCHOR) { a.setType(Material.AIR); c.getWorld().createExplosion(c, 5f, true, true, p); } }, 3L);
        b.lastAnchor = now;
    }
    /** a solid block next to the target (on its side towards the bot) with 2 air blocks above it */
    Block spot(Player p, LivingEntity t) {
        Location tl = t.getLocation();
        Vector dir = p.getLocation().toVector().subtract(tl.toVector()).setY(0);
        if (dir.lengthSquared() < 0.01) dir = new Vector(1, 0, 0);
        dir.normalize();
        int[][] tries = {{(int) Math.round(dir.getX()), (int) Math.round(dir.getZ())}, {1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {-1, -1}};
        for (int[] o : tries) {
            Block g = tl.getBlock().getRelative(o[0], -1, o[1]);
            if ((g.getType().isSolid() || g.getType() == Material.OBSIDIAN) && g.getRelative(0, 1, 0).isPassable() && g.getRelative(0, 2, 0).isPassable() && g.getRelative(0, 1, 0).getType() != Material.WATER) return g;
        }
        return null;
    }
    /** retreating: drop a web between us and the chaser */
    void cobweb(Bot b, LivingEntity t, long now) {
        if (now - b.lastCobweb < 200 || !has(b.p.getInventory(), Material.COBWEB)) return;
        Block mine = b.p.getLocation().getBlock();
        Vector dir = t.getLocation().toVector().subtract(b.p.getLocation().toVector()).setY(0);
        if (dir.lengthSquared() < 0.01) return;
        dir.normalize();
        Block s = mine.getRelative((int) Math.round(dir.getX()), 0, (int) Math.round(dir.getZ()));
        if (s.getType().isAir() && s.getRelative(0, -1, 0).getType().isSolid() && s.getLocation().add(0.5, 0, 0.5).distance(t.getLocation()) > 0.9) plan(b, s, Material.COBWEB, now, null);
    }

    // =================================================================== upkeep (every 10 ticks)
    void upkeep(Bot b, long now) {
        Player p = b.p; PlayerInventory inv = p.getInventory();
        if (st.b("auto-armor")) armor(p);
        if (st.b("auto-totem") && has(inv, Material.TOTEM_OF_UNDYING) && inv.getItemInOffHand().getType() != Material.TOTEM_OF_UNDYING
                && (st.b("totem-priority") || inv.getItemInOffHand().getType().isAir() || p.getHealth() < maxHp(p) * 0.5)) toOff(p, Material.TOTEM_OF_UNDYING);
        else if (st.b("auto-shield") && inv.getItemInOffHand().getType().isAir() && has(inv, Material.SHIELD)) toOff(p, Material.SHIELD);
        if (st.b("drop-weapon")) dropWorse(p, s -> s.getType().name().endsWith("_SWORD"));
        if (st.b("drop-weapon")) dropWorse(p, s -> s.getType().name().endsWith("_AXE"));
        boolean calm = nearestEnemy(b) > 6;
        // pick up dropped items within drop-distance
        double pr = st.d("drop-distance");
        for (Entity e : p.getNearbyEntities(pr, 2, pr)) if (e instanceof Item it && it.getPickupDelay() <= 0 && calm) it.teleport(p.getLocation());
        // eat
        if (st.b("auto-eat") && b.eatTicks == 0 && calm && (p.getFoodLevel() < 17 || (p.getHealth() < maxHp(p) * 0.6 && p.getFoodLevel() < 20))) {
            int slot = bestFood(inv, p.getHealth() < maxHp(p) * 0.5);
            if (slot >= 0) { toHand(p, slot); Nms.startUsing(b.nms, false); b.eatTicks = 40; }
        }
        // potions
        if (st.b("auto-potion") && now - b.lastPotion > 30) potions(b, now);
        // mend armor with xp bottles
        if (st.b("auto-mend") && calm && now - b.lastMend > 5 && damagedMending(p) && has(inv, Material.EXPERIENCE_BOTTLE)) {
            look(b, p.getLocation().getYaw(), 90);
            p.launchProjectile(ThrownExpBottle.class); take(inv, Material.EXPERIENCE_BOTTLE); b.lastMend = now;
        }
    }
    double nearestEnemy(Bot b) { double m = 1e9; for (Entity e : b.p.getNearbyEntities(8, 4, 8)) if (e instanceof Player || e instanceof Enemy) m = Math.min(m, dist(b.p, e)); return m; }

    void potions(Bot b, long now) {
        Player p = b.p; PlayerInventory inv = p.getInventory();
        boolean low = p.getHealth() < maxHp(p) * 0.5, fight = nearestEnemy(b) < 12, burning = p.getFireTicks() > 0;
        String want = low ? "HEAL" : burning && !p.hasPotionEffect(PotionEffectType.FIRE_RESISTANCE) ? "FIRE" : fight && !p.hasPotionEffect(PotionEffectType.STRENGTH) ? "STRENGTH" : fight && !p.hasPotionEffect(PotionEffectType.SPEED) ? "SWIFT" : null;
        if (want == null) return;
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getItem(i); if (s == null || !(s.getItemMeta() instanceof PotionMeta pm)) continue;
            PotionType ty = pm.getBasePotionType(); String n = ty == null ? "" : ty.name();
            if (!n.contains(want) && !(want.equals("HEAL") && n.contains("REGEN"))) continue;
            if (s.getType() == Material.SPLASH_POTION || s.getType() == Material.LINGERING_POTION) {
                look(b, p.getLocation().getYaw(), 90);
                ThrownPotion tp = p.launchProjectile(ThrownPotion.class); ItemStack one = s.clone(); one.setAmount(1); tp.setItem(one);
                s.setAmount(s.getAmount() - 1); inv.setItem(i, s.getAmount() > 0 ? s : null);
            } else if (s.getType() == Material.POTION) { toHand(p, i); Nms.startUsing(b.nms, false); b.eatTicks = 36; }
            b.lastPotion = now; return;
        }
    }

    // =================================================================== paths + idle
    void walkPath(Bot b, long now) {
        Store.PathDef pd = st.paths.get(b.path.toLowerCase(Locale.ROOT));
        if (pd == null || pd.points.isEmpty()) { b.path = null; return; }
        if (b.pathIdx < 0 || b.pathIdx >= pd.points.size()) b.pathIdx = 0;
        Location goal = pd.points.get(b.pathIdx);
        if (!goal.getWorld().equals(b.p.getWorld())) { b.p.teleport(goal); return; }
        if (flat(b.p.getLocation(), goal) < 1.3) {
            int n = pd.points.size();
            switch (pd.loop) {
                case "circle" -> b.pathIdx = (b.pathIdx + 1) % n;
                case "backforth" -> { if (b.pathIdx + b.pathDir < 0 || b.pathIdx + b.pathDir >= n) b.pathDir = -b.pathDir; b.pathIdx += b.pathDir; }
                default -> { if (b.pathIdx + 1 >= n) { b.path = null; return; } b.pathIdx++; }
            }
            return;
        }
        face(b, goal.clone().add(0, 1.6, 0), st.d("aim-speed") * 2);
        b.forward = 1;
        b.p.setSprinting(!pd.walk.equals("walk"));
        if (pd.walk.equals("bhop") && Nms.onGround(b.nms)) b.jump = true;
        unstick(b);
    }
    void idle(Bot b, long now) {
        if (b.idleGoal == null || now > b.nextIdle || flat(b.p.getLocation(), b.idleGoal) < 1.2) {
            if (b.idleGoal != null && flat(b.p.getLocation(), b.idleGoal) < 1.2) { b.idleGoal = null; b.nextIdle = now + 40 + rnd.nextInt(100); }
            if (now < b.nextIdle) return;
            double r = st.d("idle-radius"), a = rnd.nextDouble() * Math.PI * 2, rr = rnd.nextDouble() * r;
            b.idleGoal = b.home.clone().add(Math.cos(a) * rr, 0, Math.sin(a) * rr); b.nextIdle = now + 200;
        }
        face(b, b.idleGoal.clone().add(0, 1.6, 0), st.d("aim-speed") * (st.b("personalities") ? b.lookHabit : 1));
        b.forward = st.b("personalities") ? (float) b.idleSpeed : 0.6f; b.p.setSprinting(st.b("personalities") && b.sprintLover && b.forward > 0.7f); unstick(b);
        habits(b);
    }

    /** little human habits: random jumps, crouch taps, hotbar scrolling */
    void habits(Bot b) {
        if (!st.b("personalities")) return;
        if (b.jumpHabit > 0 && rnd.nextDouble() < b.jumpHabit && Nms.onGround(b.nms)) b.jump = true;
        if (b.sneakHabit > 0 && rnd.nextDouble() < b.sneakHabit) b.p.setSneaking(!b.p.isSneaking()); else if (b.p.isSneaking() && rnd.nextInt(6) == 0) b.p.setSneaking(false);
        if (rnd.nextDouble() < b.scrollHabit) b.p.getInventory().setHeldItemSlot(rnd.nextInt(9));
    }
    // =================================================================== formation / leader
    Entity leaderEnt(Bot b) { Player lp = pl.findPlayer(b.leader); return lp != null && lp != b.p && lp.isOnline() && !lp.isDead() ? lp : null; }
    LivingEntity leaderTarget(Bot b) {
        Entity le = leaderEnt(b); if (le == null) return null;
        Bot lb = pl.bot(le.getName());
        java.util.UUID id = lb != null ? lb.curTarget : pl.leaderHit(le.getUniqueId());
        if (id == null) return null; Entity e = Bukkit.getEntity(id);
        return e instanceof LivingEntity l && valid(b, l, 160, true) ? l : null;
    }
    /** keep our slot in the formation around the leader. returns true while moving into place */
    boolean formation(Bot b, long now) {
        Entity le = leaderEnt(b); if (le == null || !le.getWorld().equals(b.p.getWorld())) return false;
        Location L = le.getLocation(); double yaw = Math.toRadians(L.getYaw());
        double fx = -Math.sin(yaw), fz = Math.cos(yaw), rx = -fz, rz = fx;            // forward + right vectors
        Location slot = L.clone().add((rx * b.offRight - fx * b.offBack) * b.spread, 0, (rz * b.offRight - fz * b.offBack) * b.spread);
        if (st.b("personalities")) slot.add(Math.sin((now + b.drift) / 90.0) * 0.9, 0, Math.cos((now + b.drift * 1.3) / 110.0) * 0.9);   // nobody holds a perfect spot
        double d = flat(b.p.getLocation(), slot);
        if (escape(b, slot, d, now)) { escapeStep(b, slot); return true; }
        double slack = st.b("personalities") ? b.slack : 0.6;
        if (d < slack) { idle(b, now, fx, fz); habits(b); return true; }
        face(b, slot.clone().add(0, 1.6, 0), aimStep(b)); b.forward = d < slack + 1.5 ? 0.6f : 1;
        double runAt = 4 + b.lazy * 6;
        if (d > runAt) run(b, d > runAt + 6, now); else { b.p.setSprinting(false); unstick(b); }
        return true;
    }
    /** standing around like a player: glance at things, look around, the odd jump or crouch */
    void idle(Bot b, long now, double fx, double fz) {
        Player p = b.p;
        if (b.idleLook == null || now >= b.idleUntil) {
            int r = rnd.nextInt(100); Location e = p.getEyeLocation();
            if (r < 45) { double a = Math.atan2(fz, fx) + (rnd.nextDouble() - 0.5) * 2.2; b.idleLook = e.clone().add(Math.cos(a) * 6, (rnd.nextDouble() - 0.6) * 2, Math.sin(a) * 6); }
            else if (r < 75) { Player near = null; double bd = 20; for (Player o : p.getWorld().getPlayers()) { if (o == p) continue; double dd = o.getLocation().distance(p.getLocation()); if (dd < bd && rnd.nextBoolean()) { bd = dd; near = o; } }
                b.idleLook = near != null ? near.getEyeLocation() : e.clone().add(fx * 6, 0, fz * 6); }
            else b.idleLook = e.clone().add((rnd.nextDouble() - 0.5) * 12, -1.5 - rnd.nextDouble() * 2, (rnd.nextDouble() - 0.5) * 12);
            b.idleUntil = now + 30 + rnd.nextInt(140);
        }
        face(b, b.idleLook, aimStep(b) * (0.25 + rnd.nextDouble() * 0.3));
        if (rnd.nextInt(900) == 0 && Nms.onGround(b.nms)) b.jump = true;
        if (rnd.nextInt(1400) == 0) { p.setSneaking(true); Bukkit.getScheduler().runTaskLater(pl, () -> p.setSneaking(false), 4 + rnd.nextInt(10)); }
    }
    /** leader orders: retreat, hold, destroy, scatter, guard */
    boolean order(Bot b, long now) {
        Player p = b.p; Entity le = leaderEnt(b);
        switch (b.mode) {
            case "retreat" -> {
                if (le == null) return false;
                Location L = le.getLocation(); Vector back = L.getDirection().setY(0); if (back.lengthSquared() < 1e-4) back = new Vector(0, 0, 1); back.normalize();
                double ang = (b.offRight * 0.7 + b.offBack * 1.3); Location goal = L.clone().add(Math.cos(ang) * 2.5, 0, Math.sin(ang) * 2.5).add(back.multiply(-2));
                double d = flat(p.getLocation(), goal);
                if (escape(b, goal, d, now)) { escapeStep(b, goal); return true; }
                if (d > 1.2) { face(b, goal.clone().add(0, 1.6, 0), aimStep(b) * 2); b.forward = 1; run(b, true, now); }
                else face(b, p.getEyeLocation().add(L.getDirection().multiply(5)), aimStep(b));
                if (p.getHealth() < maxHp(p) * 0.5 && b.eatTicks == 0) upkeep(b, now);
                return true;
            }
            case "goto" -> {
                Location g = b.modeSpot.clone().add((b.offRight) * b.spread, 0, (b.offBack) * b.spread); double d = flat(p.getLocation(), g);
                if (escape(b, g, d, now)) { escapeStep(b, g); return true; }
                if (d > 1.2) { face(b, g.clone().add(0, 1.6, 0), aimStep(b)); b.forward = 1; if (d > 6 && !b.walkOnly) run(b, true, now); else unstick(b); return true; }
                return false;   // arrived: fight anyone who comes close, otherwise stand there
            }
            case "heal" -> {
                if (b.eatTicks > 0) return false;
                int g = slotOf(p.getInventory(), s -> s.getType() == Material.ENCHANTED_GOLDEN_APPLE || s.getType() == Material.GOLDEN_APPLE || s.getType().isEdible());
                if (g >= 0 && !p.hasCooldown(p.getInventory().getItem(g).getType())) { toHand(p, g); Nms.startUsing(b.nms, false); b.eatTicks = 34; b.lastGap = now; }
                b.mode = null; return false;
            }
            case "jump" -> { int per = 8 + (int) (b.drift % 14); if (Nms.onGround(b.nms) && (now + (long) b.drift) % per == 0) b.jump = true; b.forward = 0; b.strafe = 0; return true; }
            case "look" -> { face(b, b.modeSpot, aimStep(b)); return true; }
            case "dance" -> { Nms.rotate(b.nms, (float) ((now * 25 + b.name.hashCode()) % 360), 0); if (now % 4 == 0) p.setSneaking(!p.isSneaking()); if (Nms.onGround(b.nms) && rnd.nextInt(8) == 0) b.jump = true; if (now >= b.modeUntil - 1) p.setSneaking(false); return true; }
            case "cheer" -> { if (le != null) face(b, le.getLocation().add(0, 1.6, 0), aimStep(b)); if (Nms.onGround(b.nms)) b.jump = true; if (rnd.nextInt(6) == 0) p.swingMainHand(); return true; }
            case "line" -> {
                if (le == null) return false; LivingEntity t = target(b, now); if (t != null && dist(p, t) < 6) return false;
                Location L = le.getLocation(); double yaw = Math.toRadians(L.getYaw()); double fx = -Math.sin(yaw), fz = Math.cos(yaw);
                double off = (b.lineIdx - (b.lineN - 1) / 2.0) * 1.1, row = 3 + (b.lineIdx / 40) * 1.5; off = ((b.lineIdx % 40) - (Math.min(40, b.lineN) - 1) / 2.0) * 1.1;
                Location g = L.clone().add(fx * row - fz * off, 0, fz * row + fx * off); double d = flat(p.getLocation(), g);
                if (escape(b, g, d, now)) { escapeStep(b, g); return true; }
                if (d > 0.7) { face(b, g.clone().add(0, 1.6, 0), aimStep(b)); b.forward = 1; if (d > 6) run(b, true, now); else unstick(b); }
                else face(b, p.getEyeLocation().add(fx * 10, 0, fz * 10), aimStep(b));
                return true;
            }
            case "watch" -> {   // stand still and keep eyes on one player
                Player w = b.watch == null ? null : org.bukkit.Bukkit.getPlayerExact(b.watch);
                b.forward = 0; b.strafe = 0; b.jump = false;
                if (w != null && w.getWorld() == p.getWorld()) face(b, w.getEyeLocation(), aimStep(b) * 3);
                return true;
            }
            case "hold" -> {   // stay put: only fight someone who comes right up to them, never follow the leader
                if (b.modeSpot == null) b.modeSpot = p.getLocation();
                LivingEntity t = st.b("combat") ? target(b, now) : null;
                if (t != null && dist(p, t) < 5 && flat(p.getLocation(), b.modeSpot) < 6) { b.curTarget = t.getUniqueId(); fight(b, t, now); return true; }
                double d = flat(p.getLocation(), b.modeSpot);
                if (d > 1) { face(b, b.modeSpot.clone().add(0, 1.6, 0), aimStep(b)); b.forward = d > 3 ? 1 : 0.5f; unstick(b); }
                else { Location e = p.getEyeLocation(); double yaw = Math.toRadians(e.getYaw()); idle(b, now, -Math.sin(yaw), Math.cos(yaw)); }
                return true;
            }
            case "scatter" -> {
                if (b.modeSpot == null) { double a = rnd.nextDouble() * Math.PI * 2; b.modeSpot = p.getLocation().add(Math.cos(a) * 30, 0, Math.sin(a) * 30); }
                face(b, b.modeSpot.clone().add(0, 1.6, 0), aimStep(b) * 2); b.forward = 1; run(b, true, now); return true;
            }
            case "guard" -> {
                if (le == null) return false; LivingEntity t = target(b, now);
                if (t != null && dist(le, t) < 10) return false;
                double ang = (b.offRight * 1.7 + b.offBack) % (Math.PI * 2); Location goal = le.getLocation().add(Math.cos(ang) * 4, 0, Math.sin(ang) * 4);
                double d = flat(p.getLocation(), goal); if (d > 1) { face(b, goal.clone().add(0, 1.6, 0), aimStep(b)); b.forward = 1; if (d > 5) run(b, true, now); else unstick(b); }
                else face(b, p.getEyeLocation().add(goal.clone().subtract(le.getLocation()).toVector().multiply(3)), aimStep(b) * 0.5);
                return true;
            }
            case "destroy" -> {
                if (b.modeSpot == null) return false;
                // everyone gets their own patch of the area, so the whole place gets dug up, not one hole
                double R = Math.min(40, 6 + Math.sqrt(Math.max(1, b.lineN)) * 3);
                if (b.digSpot == null || now >= b.digNext || !b.digSpot.getWorld().equals(p.getWorld())) {
                    double a = rnd.nextDouble() * Math.PI * 2, rr = Math.sqrt(rnd.nextDouble()) * R;
                    b.digSpot = b.modeSpot.clone().add(Math.cos(a) * rr, 0, Math.sin(a) * rr); b.digNext = now + 160 + rnd.nextInt(240);
                    b.digSpot.setY(p.getWorld().getHighestBlockYAt(b.digSpot) + 1);
                }
                Block best = null; double bd = 1e9; Location me = p.getEyeLocation();
                for (int dx = -4; dx <= 4; dx++) for (int dy = -2; dy <= 4; dy++) for (int dz = -4; dz <= 4; dz++) {
                    Block x = me.getBlock().getRelative(dx, dy, dz); Material m = x.getType();
                    if (!m.isSolid() || m.getHardness() < 0 || m == Material.BEDROCK || x.getLocation().distance(b.modeSpot) > R + 4) continue;
                    double dd = x.getLocation().add(0.5, 0.5, 0.5).distanceSquared(me); if (dd < bd && dd < 20) { bd = dd; best = x; } }
                if (best != null) { face(b, best.getLocation().add(0.5, 0.5, 0.5), aimStep(b) * 2); if (now % 4 == b.name.hashCode() % 4 + 0 || rnd.nextInt(3) == 0) { best.breakNaturally(); p.swingMainHand(); } }
                double d = flat(p.getLocation(), b.digSpot);
                if (best == null && d < 3) b.digNext = 0;   // patch done: pick a new one
                if (d > 5 || best == null) { face(b, b.digSpot.clone().add(0, 1.6, 0), aimStep(b)); b.forward = 1; if (d > 10) run(b, true, now); else unstick(b); }
                return true;
            }
        }
        return false;
    }
    /** stuck in a hole or a cave: pearl, wind charge, pillar or mine out */
    boolean escape(Bot b, Location goal, double d, long now) {
        Player p = b.p; double dy = goal.getY() - p.getLocation().getY(); Location l = p.getLocation();
        // leader in creative / spectator / flying: just walk under him, no pillars or pearls
        if (leaderEnt(b) instanceof Player lp && (lp.getGameMode() == org.bukkit.GameMode.CREATIVE || lp.getGameMode() == org.bukkit.GameMode.SPECTATOR || lp.isFlying())) { b.bestD = 1e9; b.progAt = now; b.stuckPos = null; if (p.isSneaking()) p.setSneaking(false); b.escapeTry = -1; return false; }
        // only when we've fallen behind: close enough = just walk, no tricks
        if (d < 7 && Math.abs(dy) < 3) { b.bestD = 1e9; b.progAt = now; b.stuckPos = null; if (b.escapeTry == 4 && p.isSneaking()) p.setSneaking(false); b.escapeTry = -1; return false; }
        if (d + Math.abs(dy) < b.bestD - 1) { b.bestD = d + Math.abs(dy); b.progAt = now; }
        // still moving fine = not stuck (the leader may just be walking away)
        if (b.stuckPos == null || !b.stuckPos.getWorld().equals(l.getWorld())) { b.stuckPos = l.clone(); b.stuckChk = now; }
        else if (now - b.stuckChk >= 20) { if (b.stuckPos.distanceSquared(l) > 2.5) b.progAt = now; b.stuckPos = l.clone(); b.stuckChk = now; }
        if (now - b.progAt < 50) return false;
        if (now < b.escapeAt) return b.escapeTry >= 2;
        // pick the move that fits: wall ahead = mine, gap ahead = bridge, goal above = pillar / wind charge, very far = pearl
        org.bukkit.util.Vector to = goal.toVector().subtract(l.toVector()); Location lk = l.clone(); lk.setDirection(to);
        Block feet = l.getBlock(), ahead = feet.getRelative(yawFace(lk.getYaw()));
        boolean wall = ahead.getType().isSolid() || ahead.getRelative(0, 1, 0).getType().isSolid();
        boolean gap = ahead.getRelative(0, -1, 0).isPassable() && ahead.getRelative(0, -2, 0).isPassable() && dy > -4;
        if (d > 30 && has(p.getInventory(), Material.ENDER_PEARL) && rnd.nextInt(3) == 0) b.escapeTry = 0;
        else if (dy > 2.5) b.escapeTry = rnd.nextBoolean() ? 1 : 2;
        else if (gap) b.escapeTry = 4;
        else if (wall) b.escapeTry = 3;
        else b.escapeTry = rnd.nextBoolean() ? 1 : 3;
        b.escapeAt = now + (b.escapeTry >= 2 ? 60 : 30); b.progAt = now - 30;
        World w = p.getWorld();
        switch (b.escapeTry) {
            case 0 -> { // pearl toward the goal
                take(p.getInventory(), Material.ENDER_PEARL);
                org.bukkit.util.Vector v = goal.toVector().subtract(p.getEyeLocation().toVector()); double h = Math.hypot(v.getX(), v.getZ());
                Location look = l.clone(); look.setDirection(v); Nms.rotate(b.nms, look.getYaw(), -35);
                org.bukkit.entity.EnderPearl pe = p.launchProjectile(org.bukkit.entity.EnderPearl.class);
                double sp = Math.min(2.6, 0.8 + h * 0.04); pe.setVelocity(new org.bukkit.util.Vector(v.getX() / Math.max(1, h) * sp, 0.9 + Math.max(0, dy) * 0.05, v.getZ() / Math.max(1, h) * sp)); p.swingMainHand();
            }
            case 1 -> { // wind charge jump
                Nms.rotate(b.nms, l.getYaw(), 90); p.swingMainHand();
                w.playSound(l, Sound.ENTITY_WIND_CHARGE_WIND_BURST, 1f, 1f); w.spawnParticle(Particle.GUST_EMITTER_SMALL, l, 1);
                org.bukkit.util.Vector tw = goal.toVector().subtract(l.toVector()).setY(0); if (tw.lengthSquared() > 0) tw.normalize().multiply(0.6);
                p.setVelocity(tw.setY(1.35));
            }
            default -> {}
        }
        return b.escapeTry >= 2;
    }
    /** pillar up (2) or mine forward/up (3) while an escape is running */
    void escapeStep(Bot b, Location goal) {
        Player p = b.p; Location l = p.getLocation();
        if (b.escapeTry == 2) {
            Nms.rotate(b.nms, l.getYaw(), 90);
            if (Nms.onGround(b.nms)) b.jump = true;
            else if (p.getVelocity().getY() < 0.1) { Block under = l.clone().add(0, -1, 0).getBlock(); if (under.isPassable() && !l.getBlock().getRelative(0, 2, 0).getType().isSolid()) { under.setType(Material.COBBLESTONE); p.swingMainHand(); } }
        } else if (b.escapeTry == 3) {
            org.bukkit.util.Vector to = goal.toVector().subtract(l.toVector()); boolean up = to.getY() > 1.5;
            Location look = l.clone(); look.setDirection(to); Nms.rotate(b.nms, look.getYaw(), up ? -60 : 0);
            Block feet = l.getBlock(); org.bukkit.block.BlockFace f = yawFace(look.getYaw());
            for (Block x : new Block[]{feet.getRelative(f), feet.getRelative(f).getRelative(0, 1, 0), up ? feet.getRelative(0, 2, 0) : null, up ? feet.getRelative(f).getRelative(0, 2, 0) : null})
                if (x != null && x.getType().isSolid() && x.getType().getHardness() >= 0 && x.getType() != Material.BEDROCK) { x.breakNaturally(); p.swingMainHand(); break; }
            b.forward = 1; if (up && Nms.onGround(b.nms)) b.jump = true;
        } else if (b.escapeTry == 4) {   // bridge: crouch to the edge and place under the next block
            org.bukkit.util.Vector to = goal.toVector().subtract(l.toVector()); Location look = l.clone(); look.setDirection(to);
            Nms.rotate(b.nms, look.getYaw(), 75); p.setSneaking(true);
            Block next = l.getBlock().getRelative(yawFace(look.getYaw())).getRelative(0, -1, 0);
            if (next.isPassable()) { next.setType(Material.COBBLESTONE); p.swingMainHand(); }
            b.forward = 0.6f;
            if (!l.getBlock().getRelative(yawFace(look.getYaw())).getRelative(0, -1, 0).isPassable() && flat(l, goal) < 4) p.setSneaking(false);
        }
    }
    org.bukkit.block.BlockFace yawFace(float yaw) { int i = Math.floorMod(Math.round(yaw / 90f), 4); return new org.bukkit.block.BlockFace[]{org.bukkit.block.BlockFace.SOUTH, org.bukkit.block.BlockFace.WEST, org.bukkit.block.BlockFace.NORTH, org.bukkit.block.BlockFace.EAST}[i]; }
    // =================================================================== movement helpers
    void run(Bot b, boolean far, long now) {
        if (b.walkOnly) { b.p.setSprinting(false); unstick(b); return; }
        b.p.setSprinting(true);
        if (st.b("bhop") && far && Nms.onGround(b.nms)) b.jump = true;
        unstick(b);
    }
    void unstick(Bot b) {
        Player p = b.p; Location l = p.getLocation();
        Vector f = l.getDirection().setY(0); if (f.lengthSquared() < 1e-4) return; f.normalize();
        Block ahead = l.clone().add(f.clone().multiply(0.8)).getBlock();
        if (ahead.getType().isSolid() && ahead.getRelative(0, 1, 0).isPassable() && ahead.getRelative(0, 2, 0).isPassable()) b.jump = true;
        if (b.lastPos != null && b.lastPos.getWorld().equals(l.getWorld()) && b.lastPos.distanceSquared(l) < 0.002 && b.forward != 0) { if (++b.stuck > 8) { b.jump = true; b.stuck = 0; b.strafe = rnd.nextBoolean() ? 1 : -1; } } else b.stuck = 0;
        b.lastPos = l.clone();
    }
    /** after a kill: maybe crouch spam over them, then walk over the loot */
    boolean afterKill(Bot b, long now) {
        if (b.killSpot == null) return false;
        Player p = b.p; long since = now - b.killAt;
        if (since > 140 || !b.killSpot.getWorld().equals(p.getWorld())) { b.killSpot = null; p.setSneaking(false); return false; }
        if (st.b("taunt") && since < 30) { p.setSneaking((since / 3) % 2 == 0); face(b, b.killSpot.clone().add(0, 0.2, 0), aimStep(b)); return true; }
        if (p.isSneaking()) p.setSneaking(false);
        if (!st.b("loot-after-kill")) { b.killSpot = null; return false; }
        double d = flat(p.getLocation(), b.killSpot);
        if (d < 0.8) { if (since > 60) b.killSpot = null; return true; }
        face(b, b.killSpot.clone().add(0, 0.5, 0), aimStep(b)); b.forward = 1; run(b, d > 4, now);
        return true;
    }
    /** idle: glance at nearby players or just look around now and then */
    void lookAround(Bot b, long now) {
        Player p = b.p;
        if (now >= b.lookUntil) {
            b.lookUntil = now + 30 + rnd.nextInt(90);
            Player near = null; double nd = 12;
            for (Player o : p.getWorld().getPlayers()) if (o != p && !pl.isBot(o) && o.getGameMode() != GameMode.SPECTATOR) { double dd = dist(p, o); if (dd < nd) { nd = dd; near = o; } }
            if (near != null && rnd.nextInt(3) != 0) b.lookGoal = near.getEyeLocation();
            else { double yaw = Math.toRadians(p.getLocation().getYaw() + rnd.nextGaussian() * 70); b.lookGoal = p.getEyeLocation().clone().add(-Math.sin(yaw) * 6, rnd.nextGaussian() * 1.5, Math.cos(yaw) * 6); }
        }
        if (b.lookGoal != null && b.lookGoal.getWorld().equals(p.getWorld())) face(b, b.lookGoal, 6 + rnd.nextDouble() * 6);
    }
    void aim(Bot b, LivingEntity t, long now) {
        Location l = t.getLocation().clone().add(0, t.getHeight() * 0.75, 0);
        if (st.b("reaction-lag") && !god(b)) {
            b.hist.addFirst(l.clone()); while (b.hist.size() > 12) b.hist.removeLast();
            int lag = (int) Math.round((1 + (1 - skill(b)) * 5) * st.d("reaction-scale") / 100.0);
            Location old = null; int i = 0; for (Location h : b.hist) { old = h; if (i++ >= lag) break; }
            if (old != null && old.getWorld().equals(l.getWorld())) {
                // humans lead a moving target a bit, but late: blend old spot + part of the motion
                Vector mv = l.toVector().subtract(old.toVector()).multiply(0.4 + 0.5 * skill(b));
                l = old.clone().add(mv);
            }
        }
        if (!god(b) && roll(st.d("mistake-chance") * (1.6 - 1.4 * skill(b)))) l.add(rnd.nextGaussian() * 1.2, rnd.nextGaussian() * 0.4, rnd.nextGaussian() * 1.2);
        // small human-like wobble on the aim, smoothed so it drifts instead of shaking
        double wob = god(b) ? 0.08 : 0.15 + (1 - skill(b)) * 0.5;
        if (st.b("panic") && !god(b) && b.p.getHealth() < maxHp(b.p) * 0.3) wob *= 1.8;
        b.jitterYaw = b.jitterYaw * 0.85 + rnd.nextGaussian() * wob * 0.15; b.jitterPitch = b.jitterPitch * 0.85 + rnd.nextGaussian() * wob * 0.08;
        l.add(b.jitterYaw, b.jitterPitch, b.jitterYaw * 0.5);
        double step = aimStep(b);
        if (st.b("fatigue") && !god(b) && b.fightStart > 0) step *= Math.max(0.8, 1 - (now - b.fightStart) / 12000.0);
        face(b, l, step);
    }
    /** turn towards a point, at most maxStep degrees per tick */
    void face(Bot b, Location to, double maxStep) {
        Location e = b.p.getEyeLocation();
        double dx = to.getX() - e.getX(), dy = to.getY() - e.getY(), dz = to.getZ() - e.getZ();
        float wantYaw = (float) Math.toDegrees(Math.atan2(-dx, dz)), wantPitch = (float) -Math.toDegrees(Math.atan2(dy, Math.hypot(dx, dz)));
        Location cur = b.p.getLocation();
        float dyaw = wrap(wantYaw - cur.getYaw()), dp = wantPitch - cur.getPitch();
        float step = (float) maxStep;
        if (st.b("human-aim") && !god(b)) {
            // a flick that's going to land too far (then comes back), like a real mouse
            if (Math.abs(dyaw) > 30 && b.flickOver == 0 && roll(st.d("overshoot-chance"))) b.flickOver = Math.signum(dyaw) * (2 + rnd.nextDouble() * 6);
            if (Math.abs(dyaw) < 8) b.flickOver *= 0.55; if (Math.abs(b.flickOver) < 0.3) b.flickOver = 0;
            dyaw += (float) b.flickOver;
            // ease in: fast when far off, slow and fine at the end
            double ease = 1 - st.d("aim-smoothing") / 100.0 * 0.8;
            float sy = (float) Math.min(step, Math.abs(dyaw) * ease + 0.6), sp = (float) Math.min(step, Math.abs(dp) * ease + 0.4);
            float yaw = cur.getYaw() + Math.max(-sy, Math.min(sy, dyaw)), pitch = cur.getPitch() + Math.max(-sp, Math.min(sp, dp));
            look(b, yaw, Math.max(-90, Math.min(90, pitch)));
            return;
        }
        float yaw = cur.getYaw() + Math.max(-step, Math.min(step, dyaw)), pitch = cur.getPitch() + Math.max(-step, Math.min(step, dp));
        look(b, yaw, Math.max(-90, Math.min(90, pitch)));
    }
    void look(Bot b, float yaw, float pitch) { Nms.rotate(b.nms, yaw, pitch); }
    static float wrap(float a) { a %= 360; if (a > 180) a -= 360; if (a < -180) a += 360; return a; }
    static double dist(Entity a, Entity b) { return a.getLocation().distance(b.getLocation()); }
    static double flat(Location a, Location b) { return Math.hypot(a.getX() - b.getX(), a.getZ() - b.getZ()); }
    static double maxHp(Player p) { AttributeInstance ai = p.getAttribute(Attribute.MAX_HEALTH); return ai == null ? 20 : ai.getValue(); }

    // =================================================================== inventory helpers
    static boolean has(PlayerInventory inv, Material m) { if (inv.getItemInOffHand().getType() == m) return true; for (ItemStack s : inv.getStorageContents()) if (s != null && s.getType() == m) return true; return false; }
    static boolean hasOff(Player p, Material m) { return p.getInventory().getItemInOffHand().getType() == m; }
    static boolean hasArrows(PlayerInventory inv) { for (ItemStack s : inv.getStorageContents()) if (s != null && (s.getType() == Material.ARROW || s.getType() == Material.SPECTRAL_ARROW || s.getType() == Material.TIPPED_ARROW)) return true; return inv.getItemInOffHand().getType().name().endsWith("ARROW"); }
    static void take(PlayerInventory inv, Material m) {
        for (int i = 0; i < 36; i++) { ItemStack s = inv.getItem(i); if (s != null && s.getType() == m) { s.setAmount(s.getAmount() - 1); inv.setItem(i, s.getAmount() > 0 ? s : null); return; } }
        ItemStack o = inv.getItemInOffHand(); if (o.getType() == m) { o.setAmount(o.getAmount() - 1); inv.setItemInOffHand(o.getAmount() > 0 ? o : null); }
    }
    static int tier(Material m) {
        String n = m.name();
        if (n.startsWith("NETHERITE")) return 6; if (n.startsWith("DIAMOND")) return 5; if (n.startsWith("IRON")) return 4;
        if (n.startsWith("CHAINMAIL") || n.startsWith("TURTLE") || n.startsWith("STONE")) return 3; if (n.startsWith("GOLDEN") || n.startsWith("COPPER")) return 2; if (n.startsWith("LEATHER") || n.startsWith("WOODEN")) return 1;
        return 0;
    }
    static double score(ItemStack s) {
        if (s == null || s.getType().isAir()) return -1;
        double v = tier(s.getType()) * 10;
        for (Map.Entry<Enchantment, Integer> e : s.getEnchantments().entrySet()) v += e.getValue();
        return v;
    }
    Predicate<ItemStack> weapon() {
        boolean sword = st.b("prefer-sword");
        return s -> { String n = s.getType().name(); return n.endsWith("_SWORD") || n.endsWith("_AXE") || (!sword && n.equals("MACE")); };
    }
    Predicate<ItemStack> swordFirst() { return s -> s.getType().name().endsWith("_SWORD") || (s.getType() == Material.MACE); }
    static int slotOf(PlayerInventory inv, Predicate<ItemStack> want) { for (int i = 0; i < 36; i++) { ItemStack s = inv.getItem(i); if (s != null && !s.getType().isAir() && want.test(s)) return i; } return -1; }
    static boolean has(PlayerInventory inv, Predicate<ItemStack> want) { return slotOf(inv, want) >= 0; }
    static Predicate<ItemStack> axe() { return s -> s.getType().name().endsWith("_AXE"); }
    /** put the best matching item into the main hand (hotbar swap if needed) */
    void hold(Player p, Predicate<ItemStack> want) {
        PlayerInventory inv = p.getInventory();
        int best = -1; double bs = -1; boolean sword = st.b("prefer-sword");
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getItem(i); if (s == null || s.getType().isAir() || !want.test(s)) continue;
            double sc = score(s) + (sword && s.getType().name().endsWith("_SWORD") ? 5 : 0);
            if (sc > bs) { bs = sc; best = i; }
        }
        if (best >= 0 && best != inv.getHeldItemSlot()) toHand(p, best);
    }
    static void toHand(Player p, int slot) {
        if (slot < 0) return;
        PlayerInventory inv = p.getInventory();
        if (slot < 9) { inv.setHeldItemSlot(slot); return; }
        int h = inv.getHeldItemSlot(); ItemStack a = inv.getItem(h), s = inv.getItem(slot);
        inv.setItem(h, s); inv.setItem(slot, a);
    }
    static void toOff(Player p, Material m) {
        PlayerInventory inv = p.getInventory();
        for (int i = 0; i < 36; i++) { ItemStack s = inv.getItem(i); if (s != null && s.getType() == m) { ItemStack o = inv.getItemInOffHand(); inv.setItemInOffHand(s); inv.setItem(i, o.getType().isAir() ? null : o); return; } }
    }
    void armor(Player p) {
        PlayerInventory inv = p.getInventory();
        String[] suf = {"_HELMET", "_CHESTPLATE", "_LEGGINGS", "_BOOTS"};
        ItemStack[] cur = {inv.getHelmet(), inv.getChestplate(), inv.getLeggings(), inv.getBoots()};
        for (int k = 0; k < 4; k++) {
            final String sfx = suf[k];
            int best = -1; double bs = score(cur[k]);
            for (int i = 0; i < 36; i++) { ItemStack s = inv.getItem(i); if (s == null || !s.getType().name().endsWith(sfx) && !(k == 0 && s.getType() == Material.TURTLE_HELMET)) continue; double sc = score(s); if (sc > bs) { bs = sc; best = i; } }
            if (best < 0) continue;
            ItemStack nw = inv.getItem(best), old = cur[k];
            switch (k) { case 0 -> inv.setHelmet(nw); case 1 -> inv.setChestplate(nw); case 2 -> inv.setLeggings(nw); default -> inv.setBoots(nw); }
            inv.setItem(best, null);
            if (old != null && !old.getType().isAir()) {
                if (st.b("drop-armor")) drop(p, old); else inv.setItem(best, old);
            }
        }
    }
    void dropWorse(Player p, Predicate<ItemStack> kind) {
        PlayerInventory inv = p.getInventory(); int best = -1; double bs = -1;
        for (int i = 0; i < 36; i++) { ItemStack s = inv.getItem(i); if (s != null && kind.test(s) && score(s) > bs) { bs = score(s); best = i; } }
        for (int i = 0; i < 36; i++) { ItemStack s = inv.getItem(i); if (i != best && s != null && kind.test(s)) { drop(p, s); inv.setItem(i, null); } }
    }
    void drop(Player p, ItemStack s) {
        Location l = p.getLocation().add(p.getLocation().getDirection().setY(0).normalize().multiply(st.d("drop-distance")));
        p.getWorld().dropItemNaturally(l, s);
    }
    static int bestFood(PlayerInventory inv, boolean low) {
        int best = -1; int bs = -1;
        for (int i = 0; i < 36; i++) {
            ItemStack s = inv.getItem(i); if (s == null || !s.getType().isEdible()) continue;
            String n = s.getType().name(); if (n.contains("ROTTEN") || n.contains("SPIDER") || n.contains("PUFFER") || n.contains("CHORUS")) continue;
            int sc = n.contains("GOLDEN_APPLE") ? (low ? 100 : 5) : n.contains("STEAK") || n.contains("PORKCHOP") || n.contains("GOLDEN_CARROT") ? 30 : 10;
            if (sc > bs) { bs = sc; best = i; }
        }
        return best;
    }
    static boolean damagedMending(Player p) {
        for (ItemStack s : p.getInventory().getArmorContents()) {
            if (s == null) continue; ItemMeta m = s.getItemMeta();
            if (m instanceof Damageable d && d.getDamage() > 0 && s.containsEnchantment(Enchantment.MENDING)) return true;
        }
        return false;
    }
}
