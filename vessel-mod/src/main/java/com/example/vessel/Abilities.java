package com.example.vessel;

import net.minecraft.command.argument.EntityAnchorArgumentType;
import net.minecraft.entity.Entity;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.damage.DamageSource;
import net.minecraft.entity.decoration.ArmorStandEntity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.network.packet.s2c.play.EntityVelocityUpdateS2CPacket;
import net.minecraft.particle.DustParticleEffect;
import net.minecraft.particle.ParticleEffect;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.tag.DamageTypeTags;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvent;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Hand;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;

import java.util.*;

/**
 * All Vessel move logic. Damage numbers are the Roblox values multiplied by SCALE
 * (Roblox Vessel has 85 HP; vanilla players have 20).
 */
public final class Abilities {
    private Abilities() {}

    public static final float SCALE = 0.3f;
    static final ParticleEffect RED = new DustParticleEffect(new Vector3f(0.75f, 0.02f, 0.02f), 1.4f);
    static final ParticleEffect DARK = new DustParticleEffect(new Vector3f(0.05f, 0.0f, 0.05f), 1.6f);

    // base cooldown seconds for awakened moves (used by World Cutting Slash)
    static final Map<String, Integer> AWAKENED_CD = Map.of(
            "cleave", 12, "dismantle", 13, "open", 40, "rush", 15, "shrine", 120);

    static long now() { return VesselMod.tick; }

    // ------------------------------------------------------------------ dispatch
    public static void use(ServerPlayerEntity p, VesselState s, int id) {
        switch (id) {
            case 0 -> special(p, s);
            case 1 -> { if (s.awakened) dismantle(p, s); else cursedStrikes(p, s); }
            case 2 -> { if (s.awakened) open(p, s); else crushingBlow(p, s); }
            case 3 -> { if (s.awakened) rush(p, s); else divergentFist(p, s); }
            case 4 -> { if (s.awakened) shrine(p, s); else manji(p, s); }
            case 5 -> awaken(p, s);
            case 6 -> { if (s.awakened) slash(p, s); }
            default -> {}
        }
    }

    // ------------------------------------------------------------------ helpers
    static boolean ready(VesselState s, String key) {
        Long r = s.cd.get(key);
        return r == null || r <= now();
    }

    static boolean busy(VesselState s) { return s.currentMove != null; }

    static boolean can(VesselState s, String key) { return ready(s, key) && !busy(s); }

    static void cooldown(VesselState s, String key, double sec) { s.cd.put(key, now() + (long) (sec * 20)); }

    static void begin(VesselState s, String move, int ticks) {
        s.currentMove = move;
        s.after(ticks, "end:" + move, () -> { if (move.equals(s.currentMove)) s.currentMove = null; });
    }

    static boolean valid(Entity self, LivingEntity e) {
        return e != self && e.isAlive() && !(e instanceof ArmorStandEntity)
                && !(e instanceof PlayerEntity pl && pl.isSpectator());
    }

    static List<LivingEntity> near(ServerPlayerEntity p, Vec3d c, double r) {
        return p.getServerWorld().getEntitiesByClass(LivingEntity.class, new Box(c, c).expand(r),
                e -> valid(p, e) && e.getPos().squaredDistanceTo(c) <= r * r);
    }

    static List<LivingEntity> around(ServerPlayerEntity p, double r) { return near(p, p.getPos(), r); }

    static LivingEntity nearest(ServerPlayerEntity p, double r) {
        LivingEntity best = null; double bd = Double.MAX_VALUE;
        for (LivingEntity e : around(p, r)) {
            double d = e.squaredDistanceTo(p);
            if (d < bd) { bd = d; best = e; }
        }
        return best;
    }

    /** Best target in front of the player (largest look-dot above minDot) within range r. */
    static LivingEntity front(ServerPlayerEntity p, double r, double minDot) {
        Vec3d look = p.getRotationVec(1f);
        LivingEntity best = null; double bd = minDot;
        for (LivingEntity e : around(p, r)) {
            Vec3d to = e.getPos().add(0, e.getHeight() / 2, 0).subtract(p.getEyePos());
            if (to.lengthSquared() < 1.0E-4) continue;
            double d = look.dotProduct(to.normalize());
            if (d > bd && p.canSee(e)) { bd = d; best = e; }
        }
        return best;
    }

    static List<LivingEntity> line(ServerPlayerEntity p, Vec3d from, Vec3d dir, double len, double rad) {
        List<LivingEntity> out = new ArrayList<>();
        Box box = new Box(from, from.add(dir.multiply(len))).expand(rad + 1);
        for (LivingEntity e : p.getServerWorld().getEntitiesByClass(LivingEntity.class, box, x -> valid(p, x))) {
            Vec3d v = e.getPos().add(0, e.getHeight() / 2, 0).subtract(from);
            double t = v.dotProduct(dir);
            if (t < 0 || t > len) continue;
            if (v.subtract(dir.multiply(t)).length() <= rad) out.add(e);
        }
        return out;
    }

    static Vec3d flat(ServerPlayerEntity p) {
        Vec3d l = p.getRotationVec(1f);
        Vec3d f = new Vec3d(l.x, 0, l.z);
        return f.lengthSquared() < 1.0E-6 ? new Vec3d(0, 0, 1) : f.normalize();
    }

    static void push(Entity e, Vec3d v) {
        e.setVelocity(v);
        e.velocityModified = true;
        if (e instanceof ServerPlayerEntity sp) sp.networkHandler.sendPacket(new EntityVelocityUpdateS2CPacket(sp));
    }

    static void hold(ServerPlayerEntity p, LivingEntity t, double dist) {
        Vec3d pos = p.getPos().add(flat(p).multiply(dist));
        t.requestTeleport(pos.x, p.getY(), pos.z);
        push(t, Vec3d.ZERO);
    }

    static boolean hitRaw(ServerPlayerEntity p, VesselState s, LivingEntity t, float dmg, boolean unblockable) {
        t.timeUntilRegen = 0;
        DamageSource src = unblockable ? p.getDamageSources().indirectMagic(p, p) : p.getDamageSources().playerAttack(p);
        boolean ok = t.damage(src, dmg);
        if (ok && !s.awakened) s.meter = Math.min(100f, s.meter + dmg / SCALE * 0.5f);
        return ok;
    }

    static boolean hit(ServerPlayerEntity p, VesselState s, LivingEntity t, float robloxDmg, boolean unblockable) {
        return hitRaw(p, s, t, robloxDmg * SCALE, unblockable);
    }

    static boolean interrupted(LivingEntity t) { return t.isUsingItem() || t.handSwinging; }

    static void stun(LivingEntity t, int ticks) {
        t.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOWNESS, ticks, 6));
        t.addStatusEffect(new StatusEffectInstance(StatusEffects.WEAKNESS, ticks, 2));
    }

    static void fx(ServerWorld w, ParticleEffect e, Vec3d pos, int n, double spread, double speed) {
        w.spawnParticles(e, pos.x, pos.y, pos.z, n, spread, spread, spread, speed);
    }

    static void sfx(ServerWorld w, Vec3d pos, SoundEvent ev, float vol, float pitch) {
        w.playSound(null, pos.x, pos.y, pos.z, ev, SoundCategory.PLAYERS, vol, pitch);
    }

    static void trail(ServerWorld w, ParticleEffect e, Vec3d a, Vec3d b) {
        Vec3d d = b.subtract(a); int n = Math.max(2, (int) (d.length() * 2));
        for (int i = 0; i <= n; i++) fx(w, e, a.add(d.multiply(i / (double) n)), 1, 0.05, 0);
    }

    // ------------------------------------------------------------------ Special: Combat Instincts (feint)
    static void special(ServerPlayerEntity p, VesselState s) {
        if (s.awakened) { cleave(p, s); return; }
        if (!ready(s, "special")) return;
        String m = s.currentMove;
        if (m == null || m.equals("manji")) return;   // feint only mid-move, never Manji Kick
        s.cancelAll();
        s.cd.remove(m);                                // keep the cancelled move off cooldown
        s.currentMove = null;
        s.iframeUntil = 0; s.projIframeUntil = 0; s.fistWindupUntil = 0;
        p.setNoGravity(false);
        cooldown(s, "special", 2);
        s.meter = Math.max(0, s.meter - 3);
        push(p, p.getVelocity().multiply(0.2, 0.5, 0.2));
        ServerWorld w = p.getServerWorld();
        fx(w, ParticleTypes.CLOUD, p.getPos().add(0, 1, 0), 8, 0.3, 0.02);
        sfx(w, p.getPos(), SoundEvents.ENTITY_PLAYER_ATTACK_SWEEP, 0.7f, 1.6f);
    }

    // ------------------------------------------------------------------ Move 1: Cursed Strikes
    static void cursedStrikes(ServerPlayerEntity p, VesselState s) {
        if (!can(s, "cursed")) return;
        cooldown(s, "cursed", 14);
        begin(s, "cursed", 60);
        if (!p.isOnGround()) { airStrike(p, s); return; }
        Vec3d dir = flat(p);
        push(p, dir.multiply(1.2).add(0, 0.05, 0));
        scanCursed(p, s, 0);
    }

    static void scanCursed(ServerPlayerEntity p, VesselState s, int i) {
        if (i > 8) return;
        LivingEntity t = front(p, 2.4, 0.3);
        if (t == null) { s.after(1, "cursed", () -> scanCursed(p, s, i + 1)); return; }
        s.projIframeUntil = now() + 40;
        hit(p, s, t, 4f, false);                       // grab
        push(p, Vec3d.ZERO);
        for (int k = 0; k < 6; k++) {
            s.after(4 + 3 * k, "cursed", () -> {
                if (!t.isAlive()) return;
                hold(p, t, 1.3);
                p.swingHand(k % 2 == 0 ? Hand.MAIN_HAND : Hand.OFF_HAND, true);
                hit(p, s, t, 1.75f, false);
                fx(p.getServerWorld(), ParticleTypes.CRIT, t.getPos().add(0, 1, 0), 6, 0.3, 0.1);
            });
        }
        s.after(4 + 3 * 6 + 2, "cursed", () -> {
            s.projIframeUntil = 0;
            if (!t.isAlive()) return;
            hit(p, s, t, 3f, false);
            push(t, flat(p).multiply(1.4).add(0, 0.5, 0));
            sfx(p.getServerWorld(), t.getPos(), SoundEvents.ENTITY_PLAYER_ATTACK_KNOCKBACK, 1f, 0.9f);
        });
    }

    static void airStrike(ServerPlayerEntity p, VesselState s) {
        Vec3d look = p.getRotationVec(1f);
        push(p, new Vec3d(look.x * 0.6, -1.8, look.z * 0.6));
        s.after(1, "cursed", () -> scanAir(p, s, 0));
    }

    static void scanAir(ServerPlayerEntity p, VesselState s, int i) {
        if (p.isOnGround() || i > 30 || !around(p, 1.6).isEmpty()) {
            ServerWorld w = p.getServerWorld();
            for (LivingEntity e : around(p, 3.2)) {
                hit(p, s, e, 14f, true);
                push(e, new Vec3d(0, -0.6, 0));
                stun(e, 15);
            }
            fx(w, RED, p.getPos(), 40, 1.2, 0.05);
            fx(w, ParticleTypes.EXPLOSION, p.getPos(), 2, 0.3, 0);
            sfx(w, p.getPos(), SoundEvents.ENTITY_GENERIC_EXPLODE, 0.8f, 1.3f);
            return;
        }
        s.after(1, "cursed", () -> scanAir(p, s, i + 1));
    }

    // ------------------------------------------------------------------ Move 2: Crushing Blow
    static void crushingBlow(ServerPlayerEntity p, VesselState s) {
        if (!can(s, "crush")) return;
        cooldown(s, "crush", 15);
        begin(s, "crush", 60);
        if (!p.isOnGround()) {
            LivingEntity far = front(p, 8, 0.6);
            if (far != null) {
                Vec3d to = far.getPos().subtract(p.getPos()).normalize();
                push(p, to.multiply(1.6));
                s.after(6, "crush", () -> grab(p, s));
                return;
            }
        }
        fx(p.getServerWorld(), RED, p.getPos().add(0, 1, 0), 10, 0.3, 0.02);
        s.after(5, "crush", () -> grab(p, s));
    }

    static void grab(ServerPlayerEntity p, VesselState s) {
        ServerWorld w = p.getServerWorld();
        LivingEntity t = front(p, 3.2, 0.3);
        if (t == null) {   // weaker shockwave
            for (LivingEntity e : around(p, 3.5)) hit(p, s, e, 3f, true);
            fx(w, ParticleTypes.CLOUD, p.getPos(), 20, 1.2, 0.05);
            return;
        }
        for (int k = 0; k < 2; k++) {
            s.after(6 + 8 * k, "crush", () -> {
                if (!t.isAlive()) return;
                hold(p, t, 1.4);
                push(t, new Vec3d(0, -1.5, 0));
                hit(p, s, t, 6f, true);
                p.swingHand(Hand.MAIN_HAND, true);
                fx(w, ParticleTypes.CRIT, t.getPos(), 15, 0.5, 0.2);
                sfx(w, t.getPos(), SoundEvents.BLOCK_ANVIL_LAND, 0.6f, 1.2f);
            });
        }
        s.after(26, "crush", () -> {
            if (!t.isAlive()) return;
            push(t, flat(p).multiply(0.4).add(0, 1.4, 0));
            fx(w, RED, t.getPos(), 20, 0.5, 0.1);
        });
    }

    // ------------------------------------------------------------------ Move 3: Divergent Fist / Black Flash
    static void divergentFist(ServerPlayerEntity p, VesselState s) {
        long n = now();
        if ("fist".equals(s.currentMove) && s.fistWindupUntil > n) {   // second press -> Black Flash
            s.cancel("fist");
            s.fistWindupUntil = 0;
            blackFlash(p, s);
            return;
        }
        if (!can(s, "fist")) return;
        cooldown(s, "fist", 18);
        begin(s, "fist", 30);
        s.fistWindupUntil = n + 9;
        fx(p.getServerWorld(), RED, p.getPos().add(flat(p).multiply(0.5)).add(0, 1.2, 0), 8, 0.2, 0.01);
        s.after(9, "fist", () -> {
            s.fistWindupUntil = 0;
            p.swingHand(Hand.MAIN_HAND, true);
            LivingEntity t = front(p, 3.4, 0.5);
            if (t == null) return;
            hit(p, s, t, 5f, false);
            boolean intr = interrupted(t);
            s.after(8, "fist", () -> {
                if (!t.isAlive()) return;
                ServerWorld w = p.getServerWorld();
                hit(p, s, t, 5f, true);
                if (intr) stun(t, 20);
                else push(t, flat(p).multiply(1.8).add(0, 0.4, 0));
                fx(w, ParticleTypes.EXPLOSION, t.getPos().add(0, 1, 0), 1, 0, 0);
                fx(w, RED, t.getPos().add(0, 1, 0), 20, 0.4, 0.05);
            });
        });
    }

    static void blackFlash(ServerPlayerEntity p, VesselState s) {
        push(p, flat(p).multiply(0.9));
        p.swingHand(Hand.MAIN_HAND, true);
        s.after(3, "fist", () -> {
            LivingEntity t = front(p, 3.6, 0.5);
            if (t == null) { s.chain = 0; return; }
            long n = now();
            if (n > s.chainExpire) s.chain = 0;
            boolean intr = interrupted(t);
            Vec3d pl = flat(p), tl = t.getRotationVec(1f);
            boolean back = tl.x * pl.x + tl.z * pl.z > 0.2;
            float dmg = intr ? 20f : 10f;
            boolean heavy = false;
            if (back) {
                s.chain++;
                if (s.chain >= 4) { dmg = 15f; heavy = true; }
                else dmg = intr ? 14f : 7f;
            } else s.chain = 0;
            hit(p, s, t, dmg, true);
            flash(p.getServerWorld(), t, heavy);
            if (heavy) {
                push(t, pl.multiply(3.2).add(0, 0.7, 0));
                s.chain = 0;
                cooldown(s, "fist", 18);
            } else if (back) {
                push(t, pl.multiply(0.5).add(0, 0.2, 0));
                stun(t, 30);
                s.cd.remove("fist");               // chain keeps the move off cooldown
                s.chainExpire = n + 60;
            } else {
                push(t, pl.multiply(1.6).add(0, 0.3, 0));
            }
        });
    }

    static void flash(ServerWorld w, LivingEntity t, boolean heavy) {
        Vec3d c = t.getPos().add(0, t.getHeight() / 2, 0);
        fx(w, DARK, c, 25, 0.5, 0.1);
        fx(w, RED, c, 30, 0.6, 0.2);
        fx(w, ParticleTypes.ELECTRIC_SPARK, c, heavy ? 80 : 40, 0.8, 0.5);
        fx(w, ParticleTypes.CRIT, c, 20, 0.5, 0.4);
        sfx(w, c, heavy ? SoundEvents.ITEM_TRIDENT_THUNDER : SoundEvents.ENTITY_LIGHTNING_BOLT_IMPACT, heavy ? 1.2f : 0.7f, 1.2f);
    }

    // ------------------------------------------------------------------ Move 4: Manji Kick
    static void manji(ServerPlayerEntity p, VesselState s) {
        if (!can(s, "manji")) return;
        cooldown(s, "manji", 20);
        begin(s, "manji", 14);
        s.manjiUntil = now() + 12;
        fx(p.getServerWorld(), ParticleTypes.ENCHANT, p.getPos().add(0, 1, 0), 20, 0.5, 0.5);
    }

    /** Called from ALLOW_DAMAGE while the stance is up. Returns true if the hit should be negated. */
    static boolean manjiCounter(ServerPlayerEntity p, VesselState s, DamageSource src) {
        Entity att = src.getAttacker();
        if (!(att instanceof LivingEntity a)) return false;
        boolean proj = src.isIn(DamageTypeTags.IS_PROJECTILE);
        boolean melee = !proj && src.getSource() == att && a.squaredDistanceTo(p) < 36;
        if (!proj && !melee) return false;
        s.manjiUntil = 0;
        if (proj) {
            push(p, a.getPos().subtract(p.getPos()).normalize().multiply(1.6).add(0, 0.1, 0));
            s.after(6, "manji", () -> { if (a.isAlive() && a.squaredDistanceTo(p) < 16) roundhouse(p, s, a); });
        } else {
            s.after(1, "manji", () -> { if (a.isAlive()) roundhouse(p, s, a); });
        }
        return true;
    }

    static void roundhouse(ServerPlayerEntity p, VesselState s, LivingEntity a) {
        ServerWorld w = p.getServerWorld();
        p.lookAt(EntityAnchorArgumentType.EntityAnchor.EYES, a.getEyePos());
        p.swingHand(Hand.MAIN_HAND, true);
        hit(p, s, a, 8.5f, true);
        Vec3d d = a.getPos().subtract(p.getPos()).multiply(1, 0, 1);
        d = d.lengthSquared() < 1.0E-4 ? flat(p) : d.normalize();
        push(a, d.multiply(1.5).add(0, 0.4, 0));
        fx(w, ParticleTypes.SWEEP_ATTACK, a.getPos().add(0, 1, 0), 3, 0.3, 0);
        sfx(w, a.getPos(), SoundEvents.ENTITY_PLAYER_ATTACK_KNOCKBACK, 1f, 0.8f);
    }

    // ------------------------------------------------------------------ Awakening: King of Curses
    static void awaken(ServerPlayerEntity p, VesselState s) {
        if (s.awakened) return;
        if (s.meter < 100f) { p.sendMessage(Text.literal("§7King of Curses bar isn't full yet."), true); return; }
        s.cancelAll();
        s.currentMove = null;
        s.awakened = true;
        s.awakenEnd = now() + 1200;
        s.meter = 0;
        s.used.clear();
        p.heal(45f * SCALE);
        ServerWorld w = p.getServerWorld();
        fx(w, RED, p.getPos().add(0, 1, 0), 80, 0.8, 0.1);
        sfx(w, p.getPos(), SoundEvents.ENTITY_WITHER_SPAWN, 0.6f, 1.4f);
        p.sendMessage(Text.literal("§4King of Curses"), true);
    }

    static void endAwakening(ServerPlayerEntity p, VesselState s) {
        s.awakened = false;
        s.used.clear();
        p.setNoGravity(false);
        p.sendMessage(Text.literal("§7The King of Curses recedes."), true);
    }

    // ------------------------------------------------------------------ Awakened: Shrine passive M1 slash (~24 studs)
    static void slash(ServerPlayerEntity p, VesselState s) {
        if (!ready(s, "m1")) return;
        s.cd.put("m1", now() + 10);
        p.swingHand(Hand.MAIN_HAND, true);
        Vec3d from = p.getEyePos(), dir = p.getRotationVec(1f);
        ServerWorld w = p.getServerWorld();
        trail(w, ParticleTypes.SWEEP_ATTACK, from.add(dir), from.add(dir.multiply(7)));
        LivingEntity best = null; double bd = Double.MAX_VALUE;
        for (LivingEntity e : line(p, from, dir, 7, 0.9)) {
            double d = e.squaredDistanceTo(p);
            if (d < bd && p.canSee(e)) { bd = d; best = e; }
        }
        if (best != null) hit(p, s, best, 3f, false);
    }

    // ------------------------------------------------------------------ Awakened Special: Cleave
    static void cleave(ServerPlayerEntity p, VesselState s) {
        if (!can(s, "cleave")) return;
        LivingEntity t = front(p, 4.5, 0.5);
        if (t == null) return;
        cooldown(s, "cleave", 12);
        begin(s, "cleave", 25);
        s.used.add("cleave");
        p.swingHand(Hand.MAIN_HAND, true);
        s.after(6, "cleave", () -> {
            if (!t.isAlive()) return;
            hitRaw(p, s, t, Math.max(10f * SCALE, t.getHealth() * 0.4f), true);
            ServerWorld w = p.getServerWorld();
            trail(w, ParticleTypes.SWEEP_ATTACK, t.getPos().add(-0.8, 1.6, 0), t.getPos().add(0.8, 0.4, 0));
            fx(w, RED, t.getPos().add(0, 1, 0), 25, 0.4, 0.05);
            sfx(w, t.getPos(), SoundEvents.ENTITY_PLAYER_ATTACK_SWEEP, 1f, 0.6f);
        });
    }

    // ------------------------------------------------------------------ Awakened 1: Dismantle (+ World Cutting Slash, air variant)
    static void dismantle(ServerPlayerEntity p, VesselState s) {
        if (p.isSneaking() && s.used.containsAll(Set.of("cleave", "open", "rush")) && can(s, "dismantle")) {
            worldCutting(p, s);
            return;
        }
        if (!can(s, "dismantle")) return;
        cooldown(s, "dismantle", 13);
        ServerWorld w = p.getServerWorld();
        if (!p.isOnGround()) {
            begin(s, "dismantle", 40);
            p.setNoGravity(true);
            push(p, new Vec3d(0, 0.45, 0));
            s.after(8, "dismantle", () -> push(p, Vec3d.ZERO));
            s.after(10, "dismantle", () -> {
                Vec3d from = p.getEyePos(), dir = p.getRotationVec(1f);
                trail(w, ParticleTypes.SWEEP_ATTACK, from, from.add(dir.multiply(24)));
                trail(w, RED, from, from.add(dir.multiply(24)));
                for (LivingEntity e : line(p, from, dir, 24, 1.6)) hit(p, s, e, 25f, true);
                sfx(w, p.getPos(), SoundEvents.ENTITY_PLAYER_ATTACK_SWEEP, 1f, 0.5f);
            });
            s.after(16, "dismantle", () -> p.setNoGravity(false));
            return;
        }
        begin(s, "dismantle", 20);
        s.after(3, "dismantle", () -> {
            for (LivingEntity e : around(p, 9)) {
                if (!p.canSee(e)) continue;
                hit(p, s, e, e.isBlocking() ? 10f : 17.5f, true);
                Vec3d c = e.getPos().add(0, e.getHeight() / 2, 0);
                for (int k = 0; k < 4; k++) fx(w, ParticleTypes.SWEEP_ATTACK, c, 1, 0.5, 0);
                trail(w, RED, p.getEyePos(), c);
            }
            sfx(w, p.getPos(), SoundEvents.ENTITY_PLAYER_ATTACK_SWEEP, 1f, 0.7f);
        });
    }

    static void worldCutting(ServerPlayerEntity p, VesselState s) {
        begin(s, "wcs", 60);
        s.iframeUntil = now() + 50;
        ServerWorld w = p.getServerWorld();
        fx(w, RED, p.getPos().add(0, 1, 0), 60, 0.8, 0.05);
        s.after(40, "wcs", () -> {
            Vec3d from = p.getEyePos(), dir = p.getRotationVec(1f);
            trail(w, ParticleTypes.SWEEP_ATTACK, from, from.add(dir.multiply(40)));
            trail(w, DARK, from, from.add(dir.multiply(40)));
            List<LivingEntity> ts = line(p, from, dir, 40, 3.0);
            float dmg = 80f * SCALE / (1f + 0.25f * Math.max(0, ts.size() - 1));
            for (LivingEntity e : ts) hitRaw(p, s, e, dmg, true);
            sfx(w, p.getPos(), SoundEvents.ENTITY_LIGHTNING_BOLT_THUNDER, 1f, 0.7f);
            Set<String> keys = new HashSet<>(s.used);
            keys.add("dismantle");
            for (String k : keys) cooldown(s, k, AWAKENED_CD.getOrDefault(k, 10));
            s.used.clear();
        });
        s.after(55, "wcs", () -> s.iframeUntil = 0);
    }

    // ------------------------------------------------------------------ Awakened 2: Open
    static void open(ServerPlayerEntity p, VesselState s) {
        if (!can(s, "open")) return;
        cooldown(s, "open", 40);
        begin(s, "open", 50);
        s.used.add("open");
        s.iframeUntil = now() + 35;
        ServerWorld w = p.getServerWorld();
        fx(w, ParticleTypes.FLAME, p.getEyePos().add(p.getRotationVec(1f)), 30, 0.3, 0.05);
        s.after(20, "open", () -> {
            Vec3d pt = p.raycast(40, 1f, false).getPos();
            trail(w, ParticleTypes.FLAME, p.getEyePos(), pt);
            for (int y = 0; y < 12; y++) {
                fx(w, ParticleTypes.FLAME, pt.add(0, y * 0.8, 0), 12, 1.2, 0.05);
                fx(w, ParticleTypes.LAVA, pt.add(0, y * 0.8, 0), 3, 1.0, 0);
            }
            for (LivingEntity e : near(p, pt, 4)) {
                hit(p, s, e, 30f, true);
                push(e, new Vec3d(0, 1.3, 0));
                e.setOnFireFor(4);
            }
            sfx(w, pt, SoundEvents.ENTITY_GENERIC_EXPLODE, 1f, 0.8f);
        });
        s.after(35, "open", () -> s.iframeUntil = 0);
    }

    // ------------------------------------------------------------------ Awakened 3: Rush
    static void rush(ServerPlayerEntity p, VesselState s) {
        if (!can(s, "rush")) return;
        cooldown(s, "rush", 15);
        begin(s, "rush", 70);
        s.used.add("rush");
        scanRush(p, s, flat(p), 0);
    }

    static void scanRush(ServerPlayerEntity p, VesselState s, Vec3d dir, int i) {
        if (i > 14) return;
        push(p, new Vec3d(dir.x * 1.5, p.getVelocity().y, dir.z * 1.5));
        LivingEntity t = nearest(p, 1.8);
        if (t == null) { s.after(1, "rush", () -> scanRush(p, s, dir, i + 1)); return; }
        ServerWorld w = p.getServerWorld();
        hit(p, s, t, 5f, true);
        push(t, dir.multiply(1.3).add(0, 0.4, 0));          // throw
        push(p, Vec3d.ZERO);
        s.after(5, "rush", () -> {                           // chase + knee
            if (!t.isAlive()) return;
            push(p, t.getPos().subtract(p.getPos()).multiply(0.6));
            s.after(3, "rush", () -> {
                if (!t.isAlive()) return;
                hit(p, s, t, 15f, true);
                push(t, dir.multiply(0.8).add(0, 0.9, 0));
                fx(w, ParticleTypes.CRIT, t.getPos().add(0, 1, 0), 15, 0.4, 0.2);
                s.after(8, "rush", () -> {                   // slam
                    if (!t.isAlive()) return;
                    hit(p, s, t, 5f, true);
                    push(t, new Vec3d(0, -2, 0));
                    fx(w, ParticleTypes.EXPLOSION, t.getPos(), 1, 0, 0);
                    sfx(w, t.getPos(), SoundEvents.BLOCK_ANVIL_LAND, 0.8f, 0.8f);
                });
            });
        });
    }

    // ------------------------------------------------------------------ Awakened 4: Malevolent Shrine
    static void shrine(ServerPlayerEntity p, VesselState s) {
        if (!can(s, "shrine")) return;
        cooldown(s, "shrine", 120);
        begin(s, "shrine", 30);
        s.used.add("shrine");
        Vec3d c = p.getPos();
        ServerWorld w = p.getServerWorld();
        fx(w, DARK, c.add(0, 1, 0), 80, 1.5, 0.05);
        sfx(w, c, SoundEvents.ENTITY_WITHER_AMBIENT, 1f, 0.6f);
        p.sendMessage(Text.literal("§4Malevolent Shrine"), true);
        s.after(30, "shrine", () -> domainTick(p, s, c, 0));
    }

    static void domainTick(ServerPlayerEntity p, VesselState s, Vec3d c, int n) {
        if (n >= 36 || !p.isAlive()) return;          // 36 x 10 ticks = 18 s
        ServerWorld w = p.getServerWorld();
        for (int i = 0; i < 24; i++) {
            double a = i * Math.PI * 2 / 24;
            fx(w, RED, c.add(Math.cos(a) * 12, 0.3, Math.sin(a) * 12), 2, 0.2, 0);
        }
        for (LivingEntity e : near(p, c, 12)) {
            hitRaw(p, s, e, (e.isBlocking() ? 0.5f : 2f) * SCALE, true);
            fx(w, ParticleTypes.SWEEP_ATTACK, e.getPos().add(0, e.getHeight() / 2, 0), 2, 0.4, 0);
        }
        s.after(10, "shrine", () -> domainTick(p, s, c, n + 1));
    }
}
