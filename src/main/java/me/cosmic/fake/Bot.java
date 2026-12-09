package me.cosmic.fake;

import org.bukkit.Location;
import org.bukkit.entity.LivingEntity;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** one fake player and everything its brain remembers */
final class Bot {
    final String name; Object nms; Player p;
    Bot(String name, Object nms, Player p) { this.name = name; this.nms = nms; this.p = p; this.home = p.getLocation(); }

    // ---- manual (/player) actions
    static final class Act { final boolean once; final int interval; int left; Act(boolean once, int interval) { this.once = once; this.interval = Math.max(1, interval); } }
    final Map<String, Act> acts = new HashMap<>();
    float manualForward, manualStrafe; Block mining; float progress;

    // ---- movement output for this tick
    float forward, strafe; boolean jump;

    // ---- brain memory
    Location home;
    UUID forced;                 // /pvpbot attack target
    UUID revenge; long revengeAt;
    long lastAttack, lastCobweb, lastCrystal, lastAnchor, lastPotion, lastMend, lastWind, nextIdle, shieldUntil, strafeSwitch;
    int critWait = -1, drawTicks, eatTicks, stuck, macePhase;
    float strafeDir = 1;
    Location idleGoal, lastPos;
    String path; int pathIdx; int pathDir = 1;
    boolean blocking;

    // ---- pvp skill (1-100, -1 = use the global 'skill' setting) and chosen targets
    int skill = -1;
    final java.util.LinkedHashSet<String> targets = new java.util.LinkedHashSet<>();
    int tapTicks, webTicks; long stunAt = -1, lastPearl, lastGap, maceSeen, retotemAt, spawnedAt;
    boolean critPlan, antiMace, removing; long lastKickLog = -1000;
    org.bukkit.util.Vector tVel = new org.bukkit.util.Vector(); Location tLast; java.util.UUID tId; int webBreak;
    java.util.UUID curTarget; long lastCart, lastBox, nextStrafeFlip, nextHop; float strafeAmt = 0.5f; double jitterYaw, jitterPitch;
    // pending block placement: hold the item, turn to the spot, place only when actually looking at it
    org.bukkit.block.Block placeSpot; Material placeMat; long placeUntil; Runnable placeAfter;
    // personality, so every bot plays a bit differently
    final double prefRange = -0.45 + Math.random() * 0.6, wobble = 0.6 + Math.random() * 0.8;
    double needNext = 0.95; long pauseUntil, diedAt = -1000;
    Style style = Style.random();
    // ---- personality: every bot is a different "person"
    final java.util.Random pr = new java.util.Random();
    final double aimMul = 0.65 + pr.nextDouble() * 0.7, idleSpeed = 0.35 + pr.nextDouble() * 0.6, jumpHabit = pr.nextDouble() < 0.35 ? pr.nextDouble() * 0.04 : 0,
        sneakHabit = pr.nextDouble() < 0.25 ? pr.nextDouble() * 0.02 : 0, lookHabit = 0.5 + pr.nextDouble() * 1.5, hesitate = pr.nextDouble() * 0.15, scrollHabit = pr.nextDouble() * 0.01;
    final int skillOff = pr.nextInt(36) - 20, reactAdd = pr.nextInt(6) - 1;
    final boolean sprintLover = pr.nextBoolean();
    long hesitateUntil;
    // ---- formation / squad
    String squad; String leader; double offRight, offBack;
    double bestD = 1e9; long progAt, escapeAt; int escapeTry;
    String mode, watch; long shieldNext; java.util.Map<java.util.UUID, Long> ignore = new java.util.HashMap<>(); org.bukkit.Location climb; long climbAt, progAt2; double progD = 1e9; java.util.UUID progT; long modeUntil; Location modeSpot; double spread = 1;
    boolean asleep; LivingEntity warCache; long warAt = -100;
    // ---- human feel
    final java.util.ArrayDeque<Location> hist = new java.util.ArrayDeque<>(); // where the target was over the last ticks (reaction lag)
    double flickOver; Material lastHeld; long switchReady, fightStart, glanceUntil, nextGlance, killAt = -1000, lookUntil;
    // ---- hidden (vanished but still online) + own brain
    boolean hidden, walkOnly, rage; Location stuckPos; long stuckChk; int lineIdx, lineN = 1; Location hideFrom, digSpot; long digNext;
    LivingEntity tgtCache; long tgtNext; int lod; String kit;
    final int pick = pr.nextInt(4);                 // 0 nearest, 1 weakest, 2 sticks to one target, 3 protects the leader first
    final double slack = 0.6 + pr.nextDouble() * 1.8, drift = pr.nextDouble() * 1000, lazy = pr.nextDouble();
    final int react = 3 + pr.nextInt(26); long idleUntil; Location idleLook;
    final double brave = pr.nextDouble(), flank = (pr.nextDouble() - 0.5) * 2.4, hpBail = 0.25 + pr.nextDouble() * 0.3;
    LivingEntity sticky;
    int wtapTicks; LivingEntity lastFoe; long lastFoeAt; Location killSpot, lookGoal;
}
