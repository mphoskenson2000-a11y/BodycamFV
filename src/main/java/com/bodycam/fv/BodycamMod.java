package com.bodycam.fv;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.PostChain;
import net.minecraft.client.renderer.PostPass;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.FastColor;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.*;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.common.NeoForge;
import org.lwjgl.glfw.GLFW;

import java.lang.reflect.Field;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Random;

@Mod(value = BodycamMod.MOD_ID, dist = Dist.CLIENT)
public class BodycamMod {
    public static final String MOD_ID = "bodycam";
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final ResourceLocation FISHEYE_SHADER = ResourceLocation.fromNamespaceAndPath(MOD_ID, "shaders/post/fisheye.json");
    private static ResourceLocation WHITE_TEX = null;
    private final Random random = new Random();

    public static final KeyMapping THERMAL_KEY = new KeyMapping(
            "key.bodycam.thermal", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_N, "key.categories.misc"
    );

    private boolean thermalOn = false;
    private float thermalSmooth = 0f;

    private PostChain fisheyeChain = null;
    private Field cachedPassesField = null;
    private int lastScreenW = -1, lastScreenH = -1, lastSelectedSlot = -1;
    private boolean shaderFailed = false, hotbarInitialized = false;

    private float smoothYaw = 0f, smoothPitch = 0f, lastYaw = 0f, lastPitch = 0f, smoothRoll = 0f, smoothWalkBob = 0f;
    private float lagYaw = 0f, lagPitch = 0f, prevHandYaw = 0f, prevHandPitch = 0f;
    private float lastKnownHealth = -1f, damageJoltRoll = 0f, damageJoltPitch = 0f, hudSlideProgress = 0f, glitchYRatio = 0.5f;
    private long damageShockUntil = 0L, suppressionGlitchUntil = 0L, lastHudInteractTime = 0L, nextGlitchTime = 0L, glitchEndTime = 0L;

    private final IntOpenHashSet seenProjectiles = new IntOpenHashSet();
    private final Item[] lastHotbarItems = new Item[9];
    private final int[] lastHotbarCounts = new int[9];

    public BodycamMod(IEventBus modEventBus) {
        modEventBus.addListener((RegisterKeyMappingsEvent e) -> e.register(THERMAL_KEY));
        NeoForge.EVENT_BUS.register(this);
    }

    private ResourceLocation getWhiteTexture() {
        if (WHITE_TEX == null) {
            NativeImage img = new NativeImage(1, 1, false);
            img.setPixelRGBA(0, 0, 0xFFFFFFFF);
            DynamicTexture dyn = new DynamicTexture(img);
            WHITE_TEX = Minecraft.getInstance().getTextureManager().register("bodycam_white_hot", dyn);
        }
        return WHITE_TEX;
    }

    private boolean isHoldingTaczGun(Player p) {
        if (p == null || p.getMainHandItem().isEmpty()) return false;
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(p.getMainHandItem().getItem());
        return id != null && id.getNamespace().equals("tacz");
    }

    private boolean isTaczGunEmpty(ItemStack s) {
        if (s == null || s.isEmpty()) return false;
        CustomData cd = s.get(DataComponents.CUSTOM_DATA);
        if (cd == null) return false;
        CompoundTag t = cd.copyTag();
        return t.contains("GunCurrentAmmoCount") && t.getInt("GunCurrentAmmoCount") == 0 && !t.getBoolean("HasBulletInBarrel");
    }

    private boolean isAiming(Minecraft mc, Player p) {
        return p != null && (mc.options.keyUse.isDown() || p.isUsingItem());
    }

    @SubscribeEvent
    public void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.options.mainHand().get() != HumanoidArm.RIGHT) {
            mc.options.mainHand().set(HumanoidArm.RIGHT);
            mc.options.save();
        }
        Player p = mc.player;
        if (p == null) { hotbarInitialized = false; seenProjectiles.clear(); return; }
        if (p.getMainArm() != HumanoidArm.RIGHT) p.setMainArm(HumanoidArm.RIGHT);

        while (THERMAL_KEY.consumeClick()) {
            thermalOn = !thermalOn;
            p.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.5f, thermalOn ? 1.65f : 1.10f);
        }

        if (mc.level != null) {
            for (Projectile proj : mc.level.getEntitiesOfClass(Projectile.class, p.getBoundingBox().inflate(3.5))) {
                if (proj.getOwner() != p && seenProjectiles.add(proj.getId())) {
                    suppressionGlitchUntil = System.currentTimeMillis() + 260L;
                    damageJoltRoll += (random.nextBoolean() ? 1f : -1f) * 1.8f;
                }
            }
            if (Double.compare(seenProjectiles.size(), 200) == 1) seenProjectiles.clear();
        }

        float hp = p.getHealth();
        if (Float.compare(lastKnownHealth, 0f) == 1 && Float.compare(hp, lastKnownHealth - 0.05f) == -1) {
            float mult = Mth.clamp((lastKnownHealth - hp) / 6.0f, 0.5f, 1.8f);
            damageShockUntil = System.currentTimeMillis() + 450L;
            damageJoltRoll = (random.nextBoolean() ? 1f : -1f) * (6.5f * mult);
            damageJoltPitch = -(3.5f + random.nextFloat() * 3.0f) * mult;
        }
        lastKnownHealth = hp;
        damageJoltRoll = Mth.lerp(0.18f, damageJoltRoll, 0f);
        damageJoltPitch = Mth.lerp(0.18f, damageJoltPitch, 0f);

        if (p.getInventory().selected != lastSelectedSlot) {
            lastSelectedSlot = p.getInventory().selected;
            lastHudInteractTime = System.currentTimeMillis();
        }
        if (mc.screen != null) lastHudInteractTime = System.currentTimeMillis();

        for (int i = 0; i != 9; i++) {
            ItemStack st = p.getInventory().getItem(i);
            if (hotbarInitialized && !st.isEmpty() && (st.getItem() != lastHotbarItems[i] || st.getCount() != lastHotbarCounts[i])) {
                lastHudInteractTime = System.currentTimeMillis();
            }
            lastHotbarItems[i] = st.getItem();
            lastHotbarCounts[i] = st.getCount();
        }
        hotbarInitialized = true;
    }

    @SubscribeEvent
    public void onMouseButton(InputEvent.MouseButton.Pre e) {
        Minecraft mc = Minecraft.getInstance();
        if (e.getButton() == GLFW.GLFW_MOUSE_BUTTON_LEFT && e.getAction() == GLFW.GLFW_PRESS && mc.screen == null && isHoldingTaczGun(mc.player) && isTaczGunEmpty(mc.player.getMainHandItem())) {
            lastHudInteractTime = System.currentTimeMillis();
        }
    }

    @SubscribeEvent
    public void onMouseScroll(InputEvent.MouseScrollingEvent e) { lastHudInteractTime = System.currentTimeMillis(); }
    @SubscribeEvent
    @SuppressWarnings({"rawtypes", "unchecked"})
    public void onRenderLivingPost(RenderLivingEvent.Post event) {
        if (Float.compare(thermalSmooth, 0.05f) == -1) return;
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        LivingEntity entity = event.getEntity();
        if (player == null || entity == player || entity instanceof Player) return;

        double dist = Math.sqrt(player.distanceToSqr(entity));
        if (Double.compare(dist, 36.0) == 1) return;

        float pt = event.getPartialTick();
        float fade = Mth.clamp(1.0f - (float) (dist / 36.0), 0.25f, 1.0f) * thermalSmooth;

        PoseStack pose = event.getPoseStack();
        pose.pushPose();

        float bodyRot = Mth.rotLerp(pt, entity.yBodyRotO, entity.yBodyRot);
        pose.mulPose(Axis.YP.rotationDegrees(180.0F - bodyRot));
        float scale = entity.getScale();
        pose.scale(scale, scale, scale);
        pose.scale(-1.0F, -1.0F, 1.0F);
        pose.translate(0.0F, -1.501F, 0.0F);

        RenderSystem.enableDepthTest();
        var bufferSource = mc.renderBuffers().bufferSource();
        int alpha = (int) (245 * fade);
        int whiteHotColor = FastColor.ARGB32.color(alpha, 255, 255, 255);
        LivingEntityRenderer renderer = event.getRenderer();

        renderer.getModel().renderToBuffer(
                pose,
                bufferSource.getBuffer(RenderType.entityTranslucent(getWhiteTexture())),
                15728880,
                OverlayTexture.NO_OVERLAY,
                whiteHotColor
        );
        bufferSource.endBatch();
        pose.popPose();
    }

    @SubscribeEvent
    public void onRenderPlayerPost(RenderPlayerEvent.Post event) {
        if (Float.compare(thermalSmooth, 0.05f) == -1) return;
        Minecraft mc = Minecraft.getInstance();
        Player localPlayer = mc.player;
        Player targetPlayer = event.getEntity();
        if (localPlayer == null || targetPlayer == localPlayer || targetPlayer.isInvisible()) return;

        double dist = Math.sqrt(localPlayer.distanceToSqr(targetPlayer));
        if (Double.compare(dist, 36.0) == 1) return;

        float pt = event.getPartialTick();
        float fade = Mth.clamp(1.0f - (float) (dist / 36.0), 0.25f, 1.0f) * thermalSmooth;

        PoseStack pose = event.getPoseStack();
        pose.pushPose();

        float bodyRot = Mth.rotLerp(pt, targetPlayer.yBodyRotO, targetPlayer.yBodyRot);
        pose.mulPose(Axis.YP.rotationDegrees(180.0F - bodyRot));
        float scale = targetPlayer.getScale();
        pose.scale(scale, scale, scale);
        pose.scale(-1.0F, -1.0F, 1.0F);
        pose.translate(0.0F, -1.501F, 0.0F);

        RenderSystem.enableDepthTest();
        var bufferSource = mc.renderBuffers().bufferSource();
        int alpha = (int) (245 * fade);
        int whiteHotColor = FastColor.ARGB32.color(alpha, 255, 255, 255);

        event.getRenderer().getModel().renderToBuffer(
                pose,
                bufferSource.getBuffer(RenderType.entityTranslucent(getWhiteTexture())),
                15728880,
                OverlayTexture.NO_OVERLAY,
                whiteHotColor
        );
        bufferSource.endBatch();
        pose.popPose();
    }

    @SubscribeEvent
    public void onRenderFog(ViewportEvent.RenderFog event) {
        if (Float.compare(thermalSmooth, 0.05f) == -1) return;
        event.setNearPlaneDistance(Mth.lerp(thermalSmooth, event.getNearPlaneDistance(), 12.0f));
        event.setFarPlaneDistance(Mth.lerp(thermalSmooth, event.getFarPlaneDistance(), 42.0f));
        event.setCanceled(true);
    }

    @SubscribeEvent
    public void onFogColor(ViewportEvent.ComputeFogColor event) {
        if (Float.compare(thermalSmooth, 0.05f) == -1) return;
        event.setRed(Mth.lerp(thermalSmooth, event.getRed(), 0.08f));
        event.setGreen(Mth.lerp(thermalSmooth, event.getGreen(), 0.08f));
        event.setBlue(Mth.lerp(thermalSmooth, event.getBlue(), 0.09f));
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    @SuppressWarnings("unchecked")
    public void onRenderGuiPre(RenderGuiEvent.Pre event) {
        if (shaderFailed) return;
        Minecraft mc = Minecraft.getInstance();
        int w = mc.getWindow().getWidth(), h = mc.getWindow().getHeight();
        if (mc.player == null || mc.level == null || w == 0 || h == 0) return;

        try {
            if (fisheyeChain == null) {
                fisheyeChain = new PostChain(mc.getTextureManager(), mc.getResourceManager(), mc.getMainRenderTarget(), FISHEYE_SHADER);
                fisheyeChain.resize(w, h); lastScreenW = w; lastScreenH = h;
            } else if (w != lastScreenW || h != lastScreenH) {
                fisheyeChain.resize(w, h); lastScreenW = w; lastScreenH = h;
            }

            if (cachedPassesField == null) {
                for (Field f : PostChain.class.getDeclaredFields()) {
                    if (List.class.isAssignableFrom(f.getType())) {
                        f.setAccessible(true);
                        cachedPassesField = f;
                        break;
                    }
                }
            }
            if (cachedPassesField != null) {
                List passes = (List) cachedPassesField.get(fisheyeChain);
                if (passes != null && !passes.isEmpty()) {
                    var uThermal = ((PostPass) passes.get(0)).getEffect().getUniform("Thermal");
                    if (uThermal != null) uThermal.set(thermalSmooth);
                }
            }

            RenderSystem.disableBlend(); RenderSystem.disableDepthTest(); RenderSystem.depthMask(false); RenderSystem.resetTextureMatrix();
            fisheyeChain.process(event.getPartialTick().getGameTimeDeltaTicks());
            mc.getMainRenderTarget().bindWrite(false);
            RenderSystem.depthMask(true); RenderSystem.enableDepthTest(); RenderSystem.enableBlend();
        } catch (Throwable t) {
            shaderFailed = true;
            if (fisheyeChain != null) { fisheyeChain.close(); fisheyeChain = null; }
        }
    }

    @SubscribeEvent
    public void onComputeCamera(ViewportEvent.ComputeCameraAngles event) {
        Minecraft mc = Minecraft.getInstance();
        Player p = mc.player;
        if (p == null || !mc.options.getCameraType().isFirstPerson()) return;

        float pt = (float) event.getPartialTick(), yaw = event.getYaw(), pitch = event.getPitch();
        float dYaw = Mth.wrapDegrees(yaw - lastYaw), dPitch = pitch - lastPitch;
        lastYaw = yaw; lastPitch = pitch;

        float hpRatio = Mth.clamp(p.getHealth() / Math.max(1f, p.getMaxHealth()), 0f, 1f);
        boolean crit = Float.compare(hpRatio, 0.30f) != 1, half = Float.compare(hpRatio, 0.50f) != 1, aim = isAiming(mc, p);
        float damp = aim ? 0.22f : 1.0f;

        smoothYaw = Mth.lerp(0.14f, smoothYaw, Mth.clamp(dYaw * 0.35f, -5f, 5f));
        smoothPitch = Mth.lerp(0.14f, smoothPitch, Mth.clamp(dPitch * 0.35f, -4f, 4f));
        smoothRoll = Mth.lerp(0.10f, smoothRoll, Mth.clamp(((-p.xxa * 1.9f) + (smoothYaw * 0.45f)) * damp, -4.2f, 4.2f));

        double spd = Math.hypot(p.getX() - p.xo, p.getZ() - p.zo);
        smoothWalkBob = Mth.lerp(0.15f, smoothWalkBob, (p.onGround() && Double.compare(spd, 0.015) == 1) ? (float) Mth.clamp(spd * 4.5, 0.0, 1.15) : 0f);
        float walkTime = (p.tickCount + pt) * (p.isSprinting() ? 0.54f : 0.38f);

        float bTime = (p.tickCount + pt) * (crit ? 0.16f : (half ? 0.105f : 0.065f));
        float bAmp = crit ? 0.45f : (half ? 0.28f : 0.16f);
        float tYaw = (crit && !aim) ? (random.nextFloat() - 0.5f) * 0.45f : 0f;
        float tPitch = (crit && !aim) ? (random.nextFloat() - 0.5f) * 0.45f : 0f;

        event.setYaw(yaw - smoothYaw * 0.30f * damp + tYaw);
        event.setPitch(pitch - smoothPitch * 0.30f * damp + Mth.sin(walkTime * 2f) * 0.55f * smoothWalkBob * damp + Mth.sin(bTime) * bAmp * damp + damageJoltPitch + tPitch);
        event.setRoll(event.getRoll() + smoothRoll + Mth.cos(walkTime) * 0.78f * smoothWalkBob * damp + Mth.cos(bTime * 0.5f) * bAmp * 0.85f * damp + damageJoltRoll);
    }

    @SubscribeEvent
    public void onRenderHand(RenderHandEvent event) {
        Minecraft mc = Minecraft.getInstance();
        Player p = mc.player;
        if (p == null) return;

        if (event.getItemStack().isEmpty()) {
            event.setCanceled(true);
            lagYaw = 0f;
            lagPitch = 0f;
            return;
        }

        if (isHoldingTaczGun(p) || isAiming(mc, p)) {
            lagYaw = 0f;
            lagPitch = 0f;
            return;
        }

        float pt = event.getPartialTick(), yaw = p.getViewYRot(pt), pitch = p.getViewXRot(pt);
        lagYaw = Mth.lerp(0.14f, lagYaw, Mth.clamp(Mth.wrapDegrees(yaw - prevHandYaw) * 0.5f, -8f, 8f));
        lagPitch = Mth.lerp(0.14f, lagPitch, Mth.clamp((pitch - prevHandPitch) * 0.5f, -6f, 6f));
        prevHandYaw = yaw;
        prevHandPitch = pitch;

        double spd = Math.hypot(p.getX() - p.xo, p.getZ() - p.zo);
        float t = (p.tickCount + pt) * 0.32f;
        float swayX = -Mth.cos(t) * (0.005f + (float) spd * 0.08f) - lagYaw * 0.0025f;
        float swayY = -Math.abs(Mth.sin(t)) * (0.004f + (float) spd * 0.06f) + lagPitch * 0.0025f;

        event.getPoseStack().translate(0.10f + swayX, -0.10f + swayY, -0.03f);
    }

    private boolean isHud(ResourceLocation n) {
        return n.equals(VanillaGuiLayers.HOTBAR) || n.equals(VanillaGuiLayers.PLAYER_HEALTH) || n.equals(VanillaGuiLayers.FOOD_LEVEL)
                || n.equals(VanillaGuiLayers.ARMOR_LEVEL) || n.equals(VanillaGuiLayers.EXPERIENCE_BAR) || n.equals(VanillaGuiLayers.VEHICLE_HEALTH) || n.equals(VanillaGuiLayers.SELECTED_ITEM_NAME);
    }

    @SubscribeEvent
    public void onRenderGuiLayerPre(RenderGuiLayerEvent.Pre e) {
        if (e.getName().equals(VanillaGuiLayers.CROSSHAIR)) { e.setCanceled(true); return; }
        if (isHud(e.getName())) {
            if (Float.compare(hudSlideProgress, 0.01f) != 1) e.setCanceled(true);
            else { e.getGuiGraphics().pose().pushPose(); e.getGuiGraphics().pose().translate(0f, (1f - hudSlideProgress) * 55f, 0f); }
        }
    }

    @SubscribeEvent
    public void onRenderGuiLayerPost(RenderGuiLayerEvent.Post e) { if (isHud(e.getName()) && Float.compare(hudSlideProgress, 0.01f) == 1) e.getGuiGraphics().pose().popPose(); }

    @SubscribeEvent
    public void onRenderGuiPost(RenderGuiEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        Player p = mc.player;
        if (p == null || mc.options.hideGui) return;

        long now = System.currentTimeMillis();
        boolean showHud = (mc.screen != null) || (Long.compare(now - lastHudInteractTime, 3000L) == -1);
        hudSlideProgress = Mth.lerp(0.12f, hudSlideProgress, showHud ? 1f : 0f);
        thermalSmooth = Mth.lerp(0.22f, thermalSmooth, thermalOn ? 1f : 0f);

        float hpRatio = Mth.clamp(p.getHealth() / Math.max(1f, p.getMaxHealth()), 0f, 1f);
        boolean crit = Float.compare(hpRatio, 0.30f) != 1, half = Float.compare(hpRatio, 0.50f) != 1;
        boolean shock = Long.compare(now, damageShockUntil) == -1, supp = Long.compare(now, suppressionGlitchUntil) == -1;

        GuiGraphics gui = event.getGuiGraphics();
        int w = gui.guiWidth(), h = gui.guiHeight();
        RenderSystem.enableBlend();

        gui.fill(0, 0, w, h, thermalOn ? 0x10080A0C : (crit ? 0x16240D12 : (half ? 0x121A151D : 0x0F111B24)));
        for (int y = 0; y != h; y += 2) gui.fill(0, y, w, y + 1, thermalOn ? 0x22000000 : (crit ? 0x1A000000 : (half ? 0x15000000 : 0x10000000)));

        int grains = thermalOn ? 1100 : (shock ? 650 : (crit ? 480 : (half ? 290 : 160)));
        for (int i = 0; i != grains; i++) {
            int gx = random.nextInt(Math.max(1, w)), gy = random.nextInt(Math.max(1, h));
            int wCol = thermalOn ? 0x45FFFFFF : (crit ? 0x2CFFFFFF : 0x1DFFFFFF);
            int dCol = thermalOn ? 0x4E000000 : (crit ? 0x35000000 : 0x22000000);
            gui.fill(gx, gy, gx + 1, gy + 1, random.nextBoolean() ? wCol : dCol);
        }

        if (Long.compare(now, nextGlitchTime) == 1) {
            nextGlitchTime = now + (crit ? 350L : (half ? 1100L : 2600L)) + random.nextInt(crit ? 650 : (half ? 1400 : 3000));
            glitchEndTime = now + (crit ? 220L : 140L) + random.nextInt(150);
            glitchYRatio = 0.05f + random.nextFloat() * 0.90f;
        }

        if (Long.compare(now, glitchEndTime) == -1 || shock || supp) {
            int bands = shock ? 4 : (crit ? 3 : (supp ? 2 : 1));
            for (int b = 0; b != bands; b++) {
                int gy = (shock || supp || b != 0) ? random.nextInt(Math.max(1, h)) : (int) (h * glitchYRatio) + random.nextInt(11) - 5;
                gui.fill(0, gy - 1, w, gy, 0x35FF1A1A);
                gui.fill(0, gy, w, gy + 2, (shock || crit) ? 0x48FFFFFF : 0x30FFFFFF);
                gui.fill(0, gy + 2, w, gy + 3, 0x302266FF);
                for (int k = 0; k != ((shock || crit) ? 9 : 4); k++) {
                    int sx = random.nextInt(Math.max(1, w - 40)), sy = gy + random.nextInt(30) - 15;
                    gui.fill(sx, sy, sx + 15 + random.nextInt(35), sy + 1, 0x55FFFFFF);
                }
            }
        }

        float pulse = crit ? (float) Math.pow(Math.sin(((now % 520L) / 520.0) * Math.PI), 4.0) : (half ? (float) Math.pow(Math.sin(((now % 780L) / 780.0) * Math.PI), 4.0) * 0.45f : 0f);
        int vw = (int) (w / (thermalOn ? 4.8f : (crit ? 5.2f : 7.0f))), maxA = (int) ((thermalOn ? 195 : 165) + pulse * 65), bRed = crit ? (int) (38 + pulse * 55) : (half ? 14 : 0);
        for (int i = 0; i != vw; i++) {
            float c = (1f - (float) i / vw) * (1f - (float) i / vw);
            int col = FastColor.ARGB32.color(Mth.clamp((int) (c * maxA), 0, 245), Mth.clamp((int) (c * bRed), 0, 255), 0, 0);
            gui.fill(i, 0, i + 1, h, col);
            gui.fill(w - i - 1, 0, w - i, h, col);
        }

        if (crit || shock) {
            int tbh = h / 9, ea = shock ? 130 : (int) (75 + pulse * 65);
            for (int y = 0; y != tbh; y++) {
                float r = 1f - (float) y / tbh;
                int c = FastColor.ARGB32.color((int) (r * r * ea), 42, 0, 0);
                gui.fill(0, y, w, y + 1, c);
                gui.fill(0, h - y - 1, w, h - y, c);
            }
        }

        int rx = w - 12, ty = 12, rw = mc.font.width("REC");
        boolean blink = (now / (crit ? 350 : 700)) % 2 == 0;
        gui.drawString(mc.font, "REC", rx - rw, ty, 0xDDEEEEEE, true);
        if (blink) gui.fill(rx - rw - 9, ty + 2, rx - rw - 4, ty + 7, 0xCC991B1B);

        String serial = String.format("AXON BODY 3  X603-%04X", Math.abs(p.getUUID().hashCode()) & 0xFFFF);
        gui.drawString(mc.font, serial, rx - mc.font.width(serial), ty + 11, 0xBBCCCCCC, true);

        String dt = LocalDateTime.now().format(TIME_FORMAT) + " +0300";
        gui.drawString(mc.font, dt, rx - mc.font.width(dt), ty + 22, 0x99BBBBBB, true);

        String fps = mc.getFps() + " FPS  |  1080P";
        gui.drawString(mc.font, fps, rx - mc.font.width(fps), ty + 33, 0x88A8B8C0, true);

        int iy = ty + 46, bx = rx - 18, mx = bx - 12;
        gui.fill(bx, iy, bx + 15, iy + 7, 0x77FFFFFF);
        gui.fill(bx + 1, iy + 1, bx + 14, iy + 6, 0xAA000000);
        gui.fill(bx + 2, iy + 2, bx + 11, iy + 5, 0xAAFFFFFF);
        gui.fill(bx + 15, iy + 2, bx + 17, iy + 5, 0x77FFFFFF);

        gui.fill(mx + 2, iy, mx + 5, iy + 4, 0x99FFFFFF);
        gui.fill(mx + 1, iy + 3, mx + 6, iy + 5, 0x66FFFFFF);
        gui.fill(mx + 3, iy + 5, mx + 4, iy + 7, 0x99FFFFFF);

        if (thermalOn) gui.drawString(mc.font, "[THERMAL // WHOT]", mx - mc.font.width("[THERMAL // WHOT]") - 6, iy - 1, 0xEEFFFFFF, true);
        if (crit && blink) gui.drawString(mc.font, "SIGNAL UNSTABLE // CRITICAL", rx - mc.font.width("SIGNAL UNSTABLE // CRITICAL"), iy + 12, 0xCCBB2222, true);
    }
}
