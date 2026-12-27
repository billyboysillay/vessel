package com.example.vessel;

import com.mojang.brigadier.arguments.FloatArgumentType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.entity.attribute.EntityAttributeInstance;
import net.minecraft.entity.attribute.EntityAttributeModifier;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.registry.tag.DamageTypeTags;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class VesselMod implements ModInitializer {
    public static final String ID = "vessel";
    public static final Identifier INPUT = new Identifier(ID, "input");
    public static final Identifier SYNC = new Identifier(ID, "sync");
    /** Order matters: the client reads cooldowns in this order. */
    public static final String[] KEYS = {"special", "cursed", "crush", "fist", "manji",
            "cleave", "dismantle", "open", "rush", "shrine"};
    static final UUID KB_MOD = UUID.fromString("7d1c6c0a-2b7e-4a49-9d0f-3a5e0c1f9b11");

    public static long tick;
    static final Map<UUID, VesselState> STATES = new HashMap<>();

    @Override
    public void onInitialize() {
        // client -> server: one int per key press
        ServerPlayNetworking.registerGlobalReceiver(INPUT, (server, player, handler, buf, sender) -> {
            int id = buf.readVarInt();
            server.execute(() -> {
                VesselState s = STATES.get(player.getUuid());
                if (s != null && s.active && player.isAlive()) Abilities.use(player, s, id);
            });
        });

        // /vessel, /vessel fill, /vessel meter <0-100>
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, env) ->
            dispatcher.register(CommandManager.literal("vessel")
                .executes(ctx -> {
                    ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
                    VesselState s = STATES.computeIfAbsent(p.getUuid(), u -> new VesselState());
                    setActive(p, s, !s.active);
                    return 1;
                })
                .then(CommandManager.literal("fill").executes(ctx -> {
                    ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
                    VesselState s = STATES.computeIfAbsent(p.getUuid(), u -> new VesselState());
                    s.meter = 100f;
                    return 1;
                }))
                .then(CommandManager.literal("meter")
                    .then(CommandManager.argument("value", FloatArgumentType.floatArg(0, 100)).executes(ctx -> {
                        ServerPlayerEntity p = ctx.getSource().getPlayerOrThrow();
                        VesselState s = STATES.computeIfAbsent(p.getUuid(), u -> new VesselState());
                        s.meter = FloatArgumentType.getFloat(ctx, "value");
                        return 1;
                    })))));

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            tick = server.getTicks();
            for (ServerPlayerEntity p : server.getPlayerManager().getPlayerList()) {
                VesselState s = STATES.get(p.getUuid());
                if (s == null || !s.active) continue;
                if (!p.isAlive()) {
                    s.resetTransient();
                    s.meter = 0;
                    continue;
                }
                s.run(tick);
                if (s.awakened && tick >= s.awakenEnd) Abilities.endAwakening(p, s);
                if (tick % 40 == 0) applyPassive(p);
                if (s.awakened && tick % 4 == 0)
                    Abilities.fx(p.getServerWorld(), Abilities.RED, p.getPos().add(0, 1, 0), 3, 0.4, 0.01);
                if (tick % 4 == 0) sync(p, s);
            }
        });

        // i-frames (Cursed Strikes / Open / World Cutting Slash), bullet i-frames and Manji Kick counters
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            if (!(entity instanceof ServerPlayerEntity p)) return true;
            VesselState s = STATES.get(p.getUuid());
            if (s == null || !s.active) return true;
            if (source.isIn(DamageTypeTags.BYPASSES_INVULNERABILITY)) return true;
            if (s.iframeUntil > tick) return false;
            if (source.isIn(DamageTypeTags.IS_PROJECTILE) && s.projIframeUntil > tick) return false;
            if (s.manjiUntil > tick && Abilities.manjiCounter(p, s, source)) return false;
            return true;
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            VesselState s = STATES.get(handler.getPlayer().getUuid());
            if (s != null) { s.resetTransient(); }
        });
    }

    static void setActive(ServerPlayerEntity p, VesselState s, boolean on) {
        s.active = on;
        s.resetTransient();
        if (on) {
            applyPassive(p);
            p.sendMessage(Text.literal("§cVessel moveset enabled. §7Keys: R, Z, X, C, V, G (rebind in Controls). Fill the bar with damage, or /vessel fill."), false);
        } else {
            EntityAttributeInstance kb = p.getAttributeInstance(EntityAttributes.GENERIC_KNOCKBACK_RESISTANCE);
            if (kb != null) kb.removeModifier(KB_MOD);
            p.removeStatusEffect(StatusEffects.RESISTANCE);
            p.setNoGravity(false);
            p.sendMessage(Text.literal("§7Vessel moveset disabled."), false);
        }
        sync(p, s);
    }

    /** "Tiger of West Junior High" approximation: a bit of damage reduction and knockback resistance. */
    static void applyPassive(ServerPlayerEntity p) {
        p.addStatusEffect(new StatusEffectInstance(StatusEffects.RESISTANCE, 60, 0, true, false, true));
        EntityAttributeInstance kb = p.getAttributeInstance(EntityAttributes.GENERIC_KNOCKBACK_RESISTANCE);
        if (kb != null && kb.getModifier(KB_MOD) == null)
            kb.addPersistentModifier(new EntityAttributeModifier(KB_MOD, "vessel_tiger", 0.5, EntityAttributeModifier.Operation.ADDITION));
    }

    static void sync(ServerPlayerEntity p, VesselState s) {
        PacketByteBuf b = PacketByteBufs.create();
        b.writeBoolean(s.active);
        b.writeBoolean(s.awakened);
        b.writeFloat(s.meter);
        b.writeVarInt((int) Math.max(0, s.awakenEnd - tick));
        for (String k : KEYS) {
            Long r = s.cd.get(k);
            b.writeVarInt(r == null ? 0 : (int) Math.max(0, r - tick));
        }
        ServerPlayNetworking.send(p, SYNC, b);
    }
}
