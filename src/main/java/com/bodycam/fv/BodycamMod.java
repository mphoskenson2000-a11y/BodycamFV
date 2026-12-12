package com.bodycam.fv;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.*;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

@Mod(value = BodycamMod.MOD_ID, dist = Dist.CLIENT)
public class BodycamMod {
    public static final String MOD_ID = "bodycam";
    public static boolean enabled = true;
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private float smoothYaw = 0f, smoothPitch = 0f, lastYaw = 0f, lastPitch = 0f, smoothRoll = 0f;
    private float lagYaw = 0f, lagPitch = 0f, prevHandYaw = 0f, prevHandPitch = 0f;

    private int lastSelectedSlot = -1;
    private long lastHudInteractTime = 0L;
    private float hudSlideProgress = 0.0f;

    public static final KeyMapping TOGGLE_KEY = new KeyMapping(
            "key.bodycam.toggle", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_B, "key.categories.misc"
    );

    public BodycamMod(IEventBus modEventBus) {
        modEventBus.addListener(this::onRegisterKeys);
        NeoForge.EVENT_BUS.register(this);
    }

    private void onRegisterKeys(RegisterKeyMappingsEvent event) {
        event.register(TOGGLE_KEY);
    }

    @SubscribeEvent
    public void onClientTick(ClientTickEvent.Post event) {
        while (TOGGLE_KEY.consumeClick()) {
            enabled = !enabled;
        }
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null) return;

        int currentSlot = player.getInventory().selected;
        if (currentSlot != lastSelectedSlot) {
            lastSelectedSlot = currentSlot;
            lastHudInteractTime = System.currentTimeMillis();
        }
        if (mc.screen != null) {
            lastHudInteractTime = System.currentTimeMillis();
        }
    }

    @SubscribeEvent
    public void onMouseScroll(InputEvent.MouseScrollingEvent event) {
        lastHudInteractTime = System.currentTimeMillis();
    }

    @SubscribeEvent
    public void onComputeCamera(ViewportEvent.ComputeCameraAngles event) {
        if (!enabled) return;
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null || !mc.options.getCameraType().isFirstPerson()) return;

        float pt = (float) event.getPartialTick();
        float yaw = event.getYaw();
        float pitch = event.getPitch();

        float deltaYaw = Mth.wrapDegrees(yaw - lastYaw);
        float deltaPitch = pitch - lastPitch;
        lastYaw = yaw;
        lastPitch = pitch;

        smoothYaw = Mth.lerp(0.18f, smoothYaw, Mth.clamp(deltaYaw * 0.45f, -6.0f, 6.0f));
        smoothPitch = Mth.lerp(0.18f, smoothPitch, Mth.clamp(deltaPitch * 0.45f, -5.0f, 5.0f));

        float targetRoll = (-player.xxa * 2.2f) + (smoothYaw * 0.35f);
        smoothRoll = Mth.lerp(0.12f, smoothRoll, Mth.clamp(targetRoll, -4.5f, 4.5f));

        double speed = player.getDeltaMovement().horizontalDistance();
        float walkTime = (player.tickCount + pt) * (player.isSprinting() ? 0.58f : 0.42f);
        float bobIntensity = (float) Mth.clamp(speed * 6.5, 0.0, 1.4);

        event.setYaw(yaw - smoothYaw * 0.35f);
        event.setPitch(pitch - smoothPitch * 0.35f + Mth.sin(walkTime * 2.0f) * 0.85f * bobIntensity);
        event.setRoll(event.getRoll() + smoothRoll + Mth.cos(walkTime) * 1.15f * bobIntensity);
    }

    @SubscribeEvent
    public void onRenderHand(RenderHandEvent event) {
        if (!enabled) return;
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null) return;

        PoseStack poseStack = event.getPoseStack();
        float pt = event.getPartialTick();
        float currentYaw = player.getViewYRot(pt);
        float currentPitch = player.getViewXRot(pt);

        float dYaw = Mth.wrapDegrees(currentYaw - prevHandYaw);
        float dPitch = currentPitch - prevHandPitch;
        prevHandYaw = currentYaw;
        prevHandPitch = currentPitch;

        lagYaw = Mth.lerp(0.14f, lagYaw, Mth.clamp(dYaw * 0.8f, -12.0f, 12.0f));
        lagPitch = Mth.lerp(0.14f, lagPitch, Mth.clamp(dPitch * 0.8f, -10.0f, 10.0f));

        double speed = player.getDeltaMovement().horizontalDistance();
        float time = (player.tickCount + pt) * 0.35f;
        float swayX = Mth.cos(time) * (0.015f + (float) speed * 0.14f);
        float swayY = Math.abs(Mth.sin(time)) * (0.012f + (float) speed * 0.12f);

        poseStack.translate(-swayX - (lagYaw * 0.004f), -0.04f - swayY + (lagPitch * 0.004f), 0.0f);
        poseStack.mulPose(Axis.YP.rotationDegrees(-lagYaw * 0.65f));
        poseStack.mulPose(Axis.XP.rotationDegrees(-lagPitch * 0.65f));
    }
    private boolean isHudLayer(ResourceLocation name) {
        return name.equals(VanillaGuiLayers.HOTBAR)
                || name.equals(VanillaGuiLayers.PLAYER_HEALTH)
                || name.equals(VanillaGuiLayers.FOOD_LEVEL)
                || name.equals(VanillaGuiLayers.ARMOR_LEVEL)
                || name.equals(VanillaGuiLayers.EXPERIENCE_BAR)
                || name.equals(VanillaGuiLayers.VEHICLE_HEALTH)
                || name.equals(VanillaGuiLayers.SELECTED_ITEM_NAME);
    }

    @SubscribeEvent
    public void onRenderGuiLayerPre(RenderGuiLayerEvent.Pre event) {
        if (!enabled) return;
        ResourceLocation name = event.getName();

        if (name.equals(VanillaGuiLayers.CROSSHAIR)) {
            event.setCanceled(true);
            return;
        }

        if (isHudLayer(name)) {
            if (hudSlideProgress <= 0.01f) {
                event.setCanceled(true);
            } else {
                PoseStack pose = event.getGuiGraphics().pose();
                pose.pushPose();
                float offsetY = (1.0f - hudSlideProgress) * 55.0f;
                pose.translate(0.0f, offsetY, 0.0f);
            }
        }
    }

    @SubscribeEvent
    public void onRenderGuiLayerPost(RenderGuiLayerEvent.Post event) {
        if (!enabled) return;
        if (isHudLayer(event.getName()) && hudSlideProgress > 0.01f) {
            event.getGuiGraphics().pose().popPose();
        }
    }

    @SubscribeEvent
    public void onRenderGuiPost(RenderGuiEvent.Post event) {
        if (!enabled) return;
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null || mc.options.hideGui) return;

        boolean shouldShowHud = (mc.screen != null) || (System.currentTimeMillis() - lastHudInteractTime < 3000L);
        float targetProgress = shouldShowHud ? 1.0f : 0.0f;
        hudSlideProgress = Mth.lerp(0.12f, hudSlideProgress, targetProgress);

        GuiGraphics gui = event.getGuiGraphics();
        int w = gui.guiWidth();
        int h = gui.guiHeight();

        RenderSystem.enableBlend();

        int vignetteWidth = w / 7;
        for (int i = 0; i < vignetteWidth; i++) {
            float ratio = 1.0f - ((float) i / vignetteWidth);
            int alpha = (int) (ratio * ratio * 155);
            int color = (alpha << 24);
            gui.fill(i, 0, i + 1, h, color);
            gui.fill(w - i - 1, 0, w - i, h, color);
        }

        int cx = w / 2, cy = h / 2;
        int dotAlpha = (int) Mth.lerp(hudSlideProgress, 55f, 140f);
        int bgAlpha = (int) Mth.lerp(hudSlideProgress, 35f, 90f);
        gui.fill(cx - 1, cy - 1, cx + 2, cy + 2, (bgAlpha << 24));
        gui.fill(cx, cy, cx + 1, cy + 1, (dotAlpha << 24) | 0x00C8C8C8);

        int rightX = w - 12, topY = 12;
        boolean blink = (System.currentTimeMillis() / 700) % 2 == 0;
        String recText = "REC";
        int recWidth = mc.font.width(recText);
        gui.drawString(mc.font, recText, rightX - recWidth, topY, 0xDDEEEEEE, true);
        if (blink) {
            gui.fill(rightX - recWidth - 9, topY + 2, rightX - recWidth - 4, topY + 7, 0xCC991B1B);
        }

        String modelText = "AXON BODY 3  X6039B712";
        gui.drawString(mc.font, modelText, rightX - mc.font.width(modelText), topY + 11, 0xBBCCCCCC, true);

        String dateText = LocalDateTime.now().format(TIME_FORMAT) + " +0300";
        gui.drawString(mc.font, dateText, rightX - mc.font.width(dateText), topY + 22, 0x99BBBBBB, true);

        int iconY = topY + 35, batX = rightX - 18;
        gui.fill(batX, iconY, batX + 15, iconY + 7, 0x77FFFFFF);
        gui.fill(batX + 1, iconY + 1, batX + 14, iconY + 6, 0xAA000000);
        gui.fill(batX + 2, iconY + 2, batX + 11, iconY + 5, 0xAAFFFFFF);
        gui.fill(batX + 15, iconY + 2, batX + 17, iconY + 5, 0x77FFFFFF);

        int micX = batX - 12;
        gui.fill(micX + 2, iconY, micX + 5, iconY + 4, 0x99FFFFFF);
        gui.fill(micX + 1, iconY + 3, micX + 6, iconY + 5, 0x66FFFFFF);
        gui.fill(micX + 3, iconY + 5, micX + 4, iconY + 7, 0x99FFFFFF);

        renderEcg(gui, player, 14, 14);
    }

    private void renderEcg(GuiGraphics gui, Player player, int x, int y) {
        float health = player.getHealth();
        float maxHealth = Math.max(1.0f, player.getMaxHealth());
        float hpRatio = Mth.clamp(health / maxHealth, 0.0f, 1.0f);

        int width = 64;
        int height = 20;

        gui.fill(x, y, x + width, y + height, 0x45000000);

        int color;
        float speed;
        float amp;

        if (health <= 0.0f || player.isDeadOrDying()) {
            color = 0xDDAA2222;
            speed = 0.0f;
            amp = 0.0f;
        } else if (hpRatio <= 0.3f) {
            color = 0xEECC2929;
            speed = 0.095f;
            amp = 8.0f;
        } else if (hpRatio <= 0.65f) {
            color = 0xDDD9A036;
            speed = 0.062f;
            amp = 6.0f;
        } else {
            color = 0xCC7EC496;
            speed = 0.038f;
            amp = 5.0f;
        }

        float phase = (System.currentTimeMillis() * speed) % width;
        int midY = y + height / 2 + 1;

        for (int i = 0; i < width; i++) {
            float dist = (i - phase + width) % width;
            int offsetY = 0;

            if (amp > 0.0f) {
                if (dist > 4 && dist <= 6) offsetY = (int) (-amp * 0.4f);
                else if (dist > 6 && dist <= 8) offsetY = (int) (amp * 0.3f);
                else if (dist > 8 && dist <= 10) offsetY = (int) (-amp);
                else if (dist > 10 && dist <= 12) offsetY = (int) (amp * 0.65f);
                else if (dist > 14 && dist <= 17) offsetY = (int) (-amp * 0.35f);
            }

            float trail = 1.0f - (dist / width);
            int alpha = (int) (Mth.clamp(trail, 0.25f, 1.0f) * ((color >>> 24) & 0xFF));
            int pxColor = (alpha << 24) | (color & 0x00FFFFFF);

            gui.fill(x + i, midY + offsetY, x + i + 1, midY + offsetY + 2, pxColor);
        }
    }
}
