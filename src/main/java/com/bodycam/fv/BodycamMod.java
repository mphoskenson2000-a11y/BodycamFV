package com.bodycam.fv;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.PostChain;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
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
import java.util.Random;

@Mod(value = BodycamMod.MOD_ID, dist = Dist.CLIENT)
public class BodycamMod {
    public static final String MOD_ID = "bodycam";
    public static boolean enabled = true;
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final ResourceLocation FISHEYE_SHADER = ResourceLocation.fromNamespaceAndPath(MOD_ID, "shaders/post/fisheye.json");
    private final Random random = new Random();

    // Пост-шейдер выпуклости линзы
    private PostChain fisheyeChain = null;
    private int lastScreenW = -1;
    private int lastScreenH = -1;
    private boolean shaderFailed = false;

    private float smoothYaw = 0f, smoothPitch = 0f, lastYaw = 0f, lastPitch = 0f, smoothRoll = 0f;
    private float smoothWalkBob = 0f;
    private float lagYaw = 0f, lagPitch = 0f, prevHandYaw = 0f, prevHandPitch = 0f;

    private int lastSelectedSlot = -1;
    private long lastHudInteractTime = 0L;
    private float hudSlideProgress = 0.0f;

    private long nextGlitchTime = 0L;
    private long glitchEndTime = 0L;
    private float glitchYRatio = 0.5f;
    private int glitchType = 0;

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

    private boolean isHoldingTaczGun(Player player) {
        if (player == null) return false;
        ItemStack stack = player.getMainHandItem();
        if (stack.isEmpty()) return false;
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return id != null && id.getNamespace().equals("tacz");
    }

    private boolean isAiming(Minecraft mc, Player player) {
        if (player == null) return false;
        return mc.options.keyUse.isDown() || player.isUsingItem();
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

    // Применяем выпуклость линзы («рыбий глаз») сразу после рендера 3D-мира и рук
    @SubscribeEvent
    public void onRenderLevelStage(RenderLevelStageEvent event) {
        if (!enabled || shaderFailed) return;
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;

        int w = mc.getWindow().getWidth();
        int h = mc.getWindow().getHeight();
        if (w <= 0 || h <= 0) return;

        try {
            if (fisheyeChain == null) {
                fisheyeChain = new PostChain(mc.getTextureManager(), mc.getResourceManager(), mc.getMainRenderTarget(), FISHEYE_SHADER);
                fisheyeChain.resize(w, h);
                lastScreenW = w;
                lastScreenH = h;
            } else if (w != lastScreenW || h != lastScreenH) {
                fisheyeChain.resize(w, h);
                lastScreenW = w;
                lastScreenH = h;
            }

            RenderSystem.disableBlend();
            RenderSystem.disableDepthTest();
            RenderSystem.resetTextureMatrix();
            fisheyeChain.process(event.getPartialTick().getGameTimeDeltaTicks());
            mc.getMainRenderTarget().bindWrite(false);
        } catch (Throwable t) {
            shaderFailed = true;
            if (fisheyeChain != null) {
                fisheyeChain.close();
                fisheyeChain = null;
            }
        }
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

        boolean aiming = isAiming(mc, player);
        float aimDampen = aiming ? 0.22f : 1.0f;

        smoothYaw = Mth.lerp(0.14f, smoothYaw, Mth.clamp(deltaYaw * 0.35f, -5.0f, 5.0f));
        smoothPitch = Mth.lerp(0.14f, smoothPitch, Mth.clamp(deltaPitch * 0.35f, -4.0f, 4.0f));

        float targetRoll = ((-player.xxa * 1.9f) + (smoothYaw * 0.45f)) * aimDampen;
        smoothRoll = Mth.lerp(0.10f, smoothRoll, Mth.clamp(targetRoll, -4.2f, 4.2f));

        double dx = player.getX() - player.xo;
        double dz = player.getZ() - player.zo;
        double realHorizSpeed = Math.sqrt(dx * dx + dz * dz);

        float targetBob = (player.onGround() && realHorizSpeed > 0.015)
                ? (float) Mth.clamp(realHorizSpeed * 4.5, 0.0, 1.15)
                : 0.0f;
        smoothWalkBob = Mth.lerp(0.15f, smoothWalkBob, targetBob);

        float walkTime = (player.tickCount + pt) * (player.isSprinting() ? 0.54f : 0.38f);
        float bobPitch = Mth.sin(walkTime * 2.0f) * 0.55f * smoothWalkBob * aimDampen;
        float bobRoll = Mth.cos(walkTime) * 0.78f * smoothWalkBob * aimDampen;

        float breathTime = (player.tickCount + pt) * 0.065f;
        float breathPitch = Mth.sin(breathTime) * 0.16f * aimDampen;
        float breathRoll = Mth.cos(breathTime * 0.5f) * 0.12f * aimDampen;

        event.setYaw(yaw - smoothYaw * 0.30f * aimDampen);
        event.setPitch(pitch - smoothPitch * 0.30f * aimDampen + bobPitch + breathPitch);
        event.setRoll(event.getRoll() + smoothRoll + bobRoll + breathRoll);
    }

    @SubscribeEvent
    public void onRenderHand(RenderHandEvent event) {
        if (!enabled) return;
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null) return;

        if (isHoldingTaczGun(player) || isAiming(mc, player)) {
            lagYaw = 0f;
            lagPitch = 0f;
            return;
        }

        PoseStack poseStack = event.getPoseStack();
        float pt = event.getPartialTick();
        float currentYaw = player.getViewYRot(pt);
        float currentPitch = player.getViewXRot(pt);

        float dYaw = Mth.wrapDegrees(currentYaw - prevHandYaw);
        float dPitch = currentPitch - prevHandPitch;
        prevHandYaw = currentYaw;
        prevHandPitch = currentPitch;

        lagYaw = Mth.lerp(0.14f, lagYaw, Mth.clamp(dYaw * 0.7f, -10.0f, 10.0f));
        lagPitch = Mth.lerp(0.14f, lagPitch, Mth.clamp(dPitch * 0.7f, -8.0f, 8.0f));

        double dx = player.getX() - player.xo;
        double dz = player.getZ() - player.zo;
        double speed = Math.sqrt(dx * dx + dz * dz);
        float time = (player.tickCount + pt) * 0.32f;

        float swayX = Mth.cos(time) * (0.008f + (float) speed * 0.10f);
        float swayY = Math.abs(Mth.sin(time)) * (0.006f + (float) speed * 0.08f);

        poseStack.translate(-swayX - (lagYaw * 0.0035f), -0.02f - swayY + (lagPitch * 0.0035f), 0.0f);
        poseStack.mulPose(Axis.YP.rotationDegrees(-lagYaw * 0.55f));
        poseStack.mulPose(Axis.XP.rotationDegrees(-lagPitch * 0.55f));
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

        long now = System.currentTimeMillis();
        boolean shouldShowHud = (mc.screen != null) || (now - lastHudInteractTime < 3000L);
        float targetProgress = shouldShowHud ? 1.0f : 0.0f;
        hudSlideProgress = Mth.lerp(0.12f, hudSlideProgress, targetProgress);

        GuiGraphics gui = event.getGuiGraphics();
        int w = gui.guiWidth();
        int h = gui.guiHeight();

        RenderSystem.enableBlend();

        gui.fill(0, 0, w, h, 0x0F111B24);

        for (int y = 0; y < h; y += 2) {
            gui.fill(0, y, w, y + 1, 0x11000000);
        }

        for (int i = 0; i < 180; i++) {
            int gx = random.nextInt(Math.max(1, w));
            int gy = random.nextInt(Math.max(1, h));
            int grainColor = random.nextBoolean() ? 0x1DFFFFFF : 0x22000000;
            gui.fill(gx, gy, gx + 1, gy + 1, grainColor);
        }

        if (now > nextGlitchTime) {
            nextGlitchTime = now + 2500L + random.nextInt(3000);
            glitchEndTime = now + 140L + random.nextInt(140);
            glitchYRatio = 0.08f + random.nextFloat() * 0.84f;
            glitchType = random.nextInt(3);
        }
        if (now < glitchEndTime) {
            int gy = (int) (h * glitchYRatio) + random.nextInt(9) - 4;
            gui.fill(0, gy - 1, w, gy, 0x28FF2222);
            gui.fill(0, gy, w, gy + 2, 0x32FFFFFF);
            gui.fill(0, gy + 2, w, gy + 3, 0x282266FF);

            if (glitchType == 1) {
                int gy2 = (gy + h / 3) % Math.max(1, h);
                gui.fill(0, gy2, w, gy2 + 2, 0x26FFFFFF);
            } else if (glitchType == 2) {
                for (int k = 0; k < 5; k++) {
                    int sx = random.nextInt(Math.max(1, w - 30));
                    int sy = gy + random.nextInt(25) - 12;
                    gui.fill(sx, sy, sx + 12 + random.nextInt(25), sy + 1, 0x45FFFFFF);
                }
            }
        }

        int vignetteWidth = w / 7;
        for (int i = 0; i < vignetteWidth; i++) {
            float ratio = 1.0f - ((float) i / vignetteWidth);
            int alpha = (int) (ratio * ratio * 165);
            int color = (alpha << 24);
            gui.fill(i, 0, i + 1, h, color);
            gui.fill(w - i - 1, 0, w - i, h, color);
        }

        int rightX = w - 12, topY = 12;
        boolean blink = (now / 700) % 2 == 0;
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

        String fpsText = mc.getFps() + " FPS  |  1080P";
        gui.drawString(mc.font, fpsText, rightX - mc.font.width(fpsText), topY + 33, 0x88A8B8C0, true);

        int iconY = topY + 46, batX = rightX - 18;
        gui.fill(batX, iconY, batX + 15, iconY + 7, 0x77FFFFFF);
        gui.fill(batX + 1, iconY + 1, batX + 14, iconY + 6, 0xAA000000);
        gui.fill(batX + 2, iconY + 2, batX + 11, iconY + 5, 0xAAFFFFFF);
        gui.fill(batX + 15, iconY + 2, batX + 17, iconY + 5, 0x77FFFFFF);

        int micX = batX - 12;
        gui.fill(micX + 2, iconY, micX + 5, iconY + 4, 0x99FFFFFF);
        gui.fill(micX + 1, iconY + 3, micX + 6, iconY + 5, 0x66FFFFFF);
        gui.fill(micX + 3, iconY + 5, micX + 4, iconY + 7, 0x99FFFFFF);
    }
}
