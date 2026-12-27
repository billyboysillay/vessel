package com.example.vessel;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.networking.v1.PacketByteBufs;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.network.PacketByteBuf;
import org.lwjgl.glfw.GLFW;

public class VesselClient implements ClientModInitializer {
    // 0 special, 1-4 moves, 5 awaken
    static final KeyBinding[] KB = new KeyBinding[6];
    static final int[] DEFAULTS = {GLFW.GLFW_KEY_R, GLFW.GLFW_KEY_Z, GLFW.GLFW_KEY_X,
            GLFW.GLFW_KEY_C, GLFW.GLFW_KEY_V, GLFW.GLFW_KEY_G};
    static final String[] NAMES = {"special", "move1", "move2", "move3", "move4", "awaken"};

    static final String[] BASE = {"Combat Instincts", "Cursed Strikes", "Crushing Blow", "Divergent Fist", "Manji Kick"};
    static final String[] AWK = {"Cleave", "Dismantle", "Open", "Rush", "Malevolent Shrine"};
    // index into VesselMod.KEYS for each slot 0..4
    static final int[] BASE_CD = {0, 1, 2, 3, 4};
    static final int[] AWK_CD = {5, 6, 7, 8, 9};

    static boolean active, awakened, attackWasDown;
    static float meter;
    static int awakenLeft;
    static final int[] cd = new int[VesselMod.KEYS.length];

    @Override
    public void onInitializeClient() {
        for (int i = 0; i < KB.length; i++)
            KB[i] = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                    "key.vessel." + NAMES[i], InputUtil.Type.KEYSYM, DEFAULTS[i], "category.vessel"));

        ClientPlayNetworking.registerGlobalReceiver(VesselMod.SYNC, (client, handler, buf, sender) -> {
            boolean a = buf.readBoolean(), w = buf.readBoolean();
            float m = buf.readFloat();
            int left = buf.readVarInt();
            int[] c = new int[cd.length];
            for (int i = 0; i < c.length; i++) c[i] = buf.readVarInt();
            client.execute(() -> {
                active = a; awakened = w; meter = m; awakenLeft = left;
                System.arraycopy(c, 0, cd, 0, c.length);
            });
        });

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (client.player == null || !active) { attackWasDown = false; return; }
            for (int i = 0; i < KB.length; i++)
                while (KB[i].wasPressed()) send(i);
            boolean down = client.options.attackKey.isPressed();
            if (down && !attackWasDown && awakened && client.currentScreen == null) send(6);
            attackWasDown = down;
            for (int i = 0; i < cd.length; i++) if (cd[i] > 0) cd[i]--;   // smooth countdown between syncs
            if (awakenLeft > 0) awakenLeft--;
        });

        HudRenderCallback.EVENT.register((ctx, tickDelta) -> {
            MinecraftClient mc = MinecraftClient.getInstance();
            if (!active || mc.player == null || mc.options.hudHidden) return;
            int sw = mc.getWindow().getScaledWidth(), sh = mc.getWindow().getScaledHeight();
            int slotW = 92, gap = 3, total = 5 * slotW + 4 * gap;
            int x0 = (sw - total) / 2, y = sh - 82;

            // King of Curses bar / timer
            int barW = total, barH = 5, by = y - 10;
            ctx.fill(x0 - 1, by - 1, x0 + barW + 1, by + barH + 1, 0xAA000000);
            float frac = awakened ? awakenLeft / 1200f : meter / 100f;
            ctx.fill(x0, by, x0 + (int) (barW * Math.min(1f, frac)), by + barH, awakened ? 0xFFFF2222 : 0xFF8A1A1A);
            String title = awakened ? "King of Curses  " + (awakenLeft / 20) + "s"
                    : "King of Curses  " + (int) meter + "%" + (meter >= 100 ? "  [" + KB[5].getBoundKeyLocalizedText().getString() + "]" : "");
            ctx.drawTextWithShadow(mc.textRenderer, title, x0, by - 10, 0xFFFFFF);

            String[] names = awakened ? AWK : BASE;
            int[] cdIdx = awakened ? AWK_CD : BASE_CD;
            for (int i = 0; i < 5; i++) {
                int x = x0 + i * (slotW + gap);
                int left = cd[cdIdx[i]];
                ctx.fill(x, y, x + slotW, y + 22, left > 0 ? 0xAA220000 : 0xAA3A0A0A);
                String key = KB[i].getBoundKeyLocalizedText().getString();
                ctx.drawTextWithShadow(mc.textRenderer, "[" + key + "] " + names[i], x + 3, y + 3, 0xFFFFFF);
                String st = left > 0 ? String.format("%.1fs", left / 20f) : "READY";
                ctx.drawTextWithShadow(mc.textRenderer, st, x + 3, y + 12, left > 0 ? 0xFF7777 : 0x77FF77);
            }
        });
    }

    static void send(int id) {
        PacketByteBuf b = PacketByteBufs.create();
        b.writeVarInt(id);
        ClientPlayNetworking.send(VesselMod.INPUT, b);
    }
}
