package com.bodycam.fv;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.*;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.PostChain;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.*;
import net.neoforged.neoforge.client.gui.VanillaGuiLayers;
import net.neoforged.neoforge.common.NeoForge;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

@Mod(value = BodycamMod.MOD_ID, dist = Dist.CLIENT)
public class BodycamMod {
    public static final String MOD_ID = "bodycam";
    private static final DateTimeFormatter TIME_FORMAT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final ResourceLocation FISHEYE_SHADER = ResourceLocation.fromNamespaceAndPath(MOD_ID, "shaders/post/fisheye.json");
    private final Random random = new Random();

    public static final KeyMapping FLASHLIGHT_KEY = new KeyMapping(
            "key.bodycam.flashlight", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F, "key.categories.misc"
    );

    private boolean flashlightOn = false;
    private float flashlightSmooth = 0f;
    private float beamOffsetX = 0f;
    private float beamOffsetY = 0f;
    private float smoothBeamRadius = 0.36f;
    private float smoothBeamIntensity = 0f;

    private PostChain fisheyeChain = null;
    private int lastScreenW = -1;
    private int lastScreenH = -1;
    private boolean shaderFailed = false;
    private final boolean irisInstalled;

    private float smoothYaw = 0f, smoothPitch = 0f, lastYaw = 0f, lastPitch = 0f, smoothRoll = 0f;
    private float smoothWalkBob = 0f;
    private float lagYaw = 0f, lagPitch = 0f, prevHandYaw = 0f, prevHandPitch = 0f;

    private float lastKnownHealth = -1f;
    private long damageShockUntil = 0L;
    private long suppressionGlitchUntil = 0L;
    private float damageJoltRoll = 0f;
    private float damageJoltPitch = 0f;
    private final Set<Integer> seenProjectiles = new HashSet<>();

    private int lastSelectedSlot = -1;
    private long lastHudInteractTime = 0L;
    private float hudSlideProgress = 0.0f;
    private final Item[] lastHotbarItems = new Item[9];
    private final int[] lastHotbarCounts = new int[9];
    private boolean hotbarInitialized = false;

    private long nextGlitchTime = 0L;
    private long glitchEndTime = 0L;
    private float glitchYRatio = 0.5f;
    private int glitchType = 0;

    public BodycamMod(IEventBus modEventBus) {
        this.irisInstalled = ModList.get().isLoaded("iris") || ModList.get().isLoaded("oculus");
        modEventBus.addListener(this::onRegisterKeys);
        NeoForge.EVENT_BUS.register(this);
    }

    private void onRegisterKeys(RegisterKeyMappingsEvent event) {
        event.register(FLASHLIGHT_KEY);
    }
    private boolean isHoldingTaczGun(Player player) {
        if (player == null) return false;
        ItemStack stack = player.getMainHandItem();
        if (stack.isEmpty()) return false;
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return id != null && id.getNamespace().equals("tacz");
    }

    private boolean isTaczGunEmpty(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        CustomData customData = stack.get(DataComponents.CUSTOM_DATA);
        if (customData == null) return false;
        CompoundTag tag = customData.copyTag();
        if (tag.contains("GunCurrentAmmoCount")) {
            int ammo = tag.getInt("GunCurrentAmmoCount");
            boolean hasBulletInBarrel = tag.getBoolean("HasBulletInBarrel");
            return ammo <= 0 && !hasBulletInBarrel;
        }
        return false;
    }

    private boolean isAiming(Minecraft mc, Player player) {
        if (player == null) return false;
        return mc.options.keyUse.isDown() || player.isUsingItem();
    }

    private String getPersonalSerial(Player player) {
        int hash = Math.abs(player.getUUID().hashCode());
        String hex = Integer.toHexString(hash).toUpperCase();
        while (hex.length() < 4) hex = "0" + hex;
        return "AXON BODY 3  X603-" + hex.substring(0, 4);
    }

    @SubscribeEvent
    public void onClientTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();

        if (mc.options.mainHand().get() != HumanoidArm.RIGHT) {
            mc.options.mainHand().set(HumanoidArm.RIGHT);
            mc.options.save();
        }

        Player player = mc.player;
        if (player == null) {
            hotbarInitialized = false;
            seenProjectiles.clear();
            return;
        }

        if (player.getMainArm() != HumanoidArm.RIGHT) {
            player.setMainArm(HumanoidArm.RIGHT);
        }

        while (FLASHLIGHT_KEY.consumeClick()) {
            flashlightOn = !flashlightOn;
            player.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.45f, flashlightOn ? 1.55f : 1.15f);
        }

        if (mc.level != null) {
            AABB nearBox = player.getBoundingBox().inflate(3.5);
            List<Projectile> nearby = mc.level.getEntitiesOfClass(Projectile.class, nearBox);
            for (Projectile proj : nearby) {
                if (proj.getOwner() != player && !seenProjectiles.contains(proj.getId())) {
                    seenProjectiles.add(proj.getId());
                    suppressionGlitchUntil = System.currentTimeMillis() + 260L;
                    damageJoltRoll += (random.nextBoolean() ? 1f : -1f) * 1.8f;
                }
            }
            if (seenProjectiles.size() > 200) {
                seenProjectiles.clear();
            }
        }

        float currentHp = player.getHealth();
        if (lastKnownHealth > 0f && currentHp < lastKnownHealth - 0.05f) {
            float dmg = lastKnownHealth - currentHp;
            float intensity = Mth.clamp(dmg / 6.0f, 0.5f, 1.8f);
            damageShockUntil = System.currentTimeMillis() + 450L;
            damageJoltRoll = (random.nextBoolean() ? 1f : -1f) * (6.5f * intensity);
            damageJoltPitch = -(3.5f + random.nextFloat() * 3.0f) * intensity;
        }
        lastKnownHealth = currentHp;

        damageJoltRoll = Mth.lerp(0.18f, damageJoltRoll, 0f);
        damageJoltPitch = Mth.lerp(0.18f, damageJoltPitch, 0f);

        int currentSlot = player.getInventory().selected;
        if (currentSlot != lastSelectedSlot) {
            lastSelectedSlot = currentSlot;
            lastHudInteractTime = System.currentTimeMillis();
        }
        if (mc.screen != null) {
            lastHudInteractTime = System.currentTimeMillis();
        }

        for (int i = 0; i < 9; i++) {
            ItemStack slotStack = player.getInventory().getItem(i);
            Item item = slotStack.getItem();
            int count = slotStack.getCount();

            if (hotbarInitialized) {
                if (!slotStack.isEmpty() && (item != lastHotbarItems[i] || count > lastHotbarCounts[i])) {
                    lastHudInteractTime = System.currentTimeMillis();
                }
            }
            lastHotbarItems[i] = item;
            lastHotbarCounts[i] = count;
        }
        hotbarInitialized = true;
    }

    @SubscribeEvent
    public void onMouseButton(InputEvent.MouseButton.Pre event) {
        if (event.getButton() == GLFW.GLFW_MOUSE_BUTTON_LEFT && event.getAction() == GLFW.GLFW_PRESS) {
            Minecraft mc = Minecraft.getInstance();
            Player player = mc.player;
            if (player != null && mc.screen == null && isHoldingTaczGun(player)) {
                if (isTaczGunEmpty(player.getMainHandItem())) {
                    lastHudInteractTime = System.currentTimeMillis();
                }
            }
        }
    }

    @SubscribeEvent
    public void onMouseScroll(InputEvent.MouseScrollingEvent event) {
        lastHudInteractTime = System.currentTimeMillis();
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void onRenderGuiPre(RenderGuiEvent.Pre event) {
        if (shaderFailed || irisInstalled) return;

        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;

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
            RenderSystem.depthMask(false);
            RenderSystem.resetTextureMatrix();
            fisheyeChain.process(event.getPartialTick().getGameTimeDeltaTicks());
            mc.getMainRenderTarget().bindWrite(false);
            RenderSystem.depthMask(true);
            RenderSystem.enableDepthTest();
            RenderSystem.enableBlend();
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

        float hpRatio = Mth.clamp(player.getHealth() / Math.max(1f, player.getMaxHealth()), 0f, 1f);
        boolean criticalHp = hpRatio <= 0.30f;
        boolean halfHp = hpRatio <= 0.50f;

        boolean aiming = isAiming(mc, player);
        float aimDampen = aiming ? 0.22f : 1.0f;

        smoothYaw = Mth.lerp(0.14f, smoothYaw, Mth.clamp(deltaYaw * 0.35f, -5.0f, 5.0f));
        smoothPitch = Mth.lerp(0.14f, smoothPitch, Mth.clamp(deltaPitch * 0.35f, -4.0f, 4.0f));

        beamOffsetX = Mth.lerp(0.16f, beamOffsetX, -smoothYaw * 9.0f);
        beamOffsetY = Mth.lerp(0.16f, beamOffsetY, -smoothPitch * 9.0f);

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

        float breathFreq = criticalHp ? 0.16f : (halfHp ? 0.105f : 0.065f);
        float breathAmp = criticalHp ? 0.45f : (halfHp ? 0.28f : 0.16f);
        float breathTime = (player.tickCount + pt) * breathFreq;

        float breathPitch = Mth.sin(breathTime) * breathAmp * aimDampen;
        float breathRoll = Mth.cos(breathTime * 0.5f) * (breathAmp * 0.85f) * aimDampen;

        float panicTremorYaw = 0f;
        float panicTremorPitch = 0f;
        if (criticalHp && !aiming) {
            panicTremorYaw = (random.nextFloat() - 0.5f) * 0.45f;
            panicTremorPitch = (random.nextFloat() - 0.5f) * 0.45f;
        }

        event.setYaw(yaw - smoothYaw * 0.30f * aimDampen + panicTremorYaw);
        event.setPitch(pitch - smoothPitch * 0.30f * aimDampen + bobPitch + breathPitch + damageJoltPitch + panicTremorPitch);
        event.setRoll(event.getRoll() + smoothRoll + bobRoll + breathRoll + damageJoltRoll);
    }

    @SubscribeEvent
    public void onRenderHand(RenderHandEvent event) {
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

        lagYaw = Mth.lerp(0.14f, lagYaw, Mth.clamp(dYaw * 0.5f, -8.0f, 8.0f));
        lagPitch = Mth.lerp(0.14f, lagPitch, Mth.clamp(dPitch * 0.5f, -6.0f, 6.0f));

        double dx = player.getX() - player.xo;
        double dz = player.getZ() - player.zo;
        double speed = Math.sqrt(dx * dx + dz * dz);
        float time = (player.tickCount + pt) * 0.32f;

        float swayX = Mth.cos(time) * (0.005f + (float) speed * 0.08f);
        float swayY = Math.abs(Mth.sin(time)) * (0.004f + (float) speed * 0.06f);

        poseStack.translate(-swayX - (lagYaw * 0.0025f), -swayY + (lagPitch * 0.0025f), 0.0f);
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
        if (isHudLayer(event.getName()) && hudSlideProgress > 0.01f) {
            event.getGuiGraphics().pose().popPose();
        }
    }
    private void drawSmoothSpotlight(GuiGraphics gui, int screenW, int screenH, float cx, float cy, float maxRadius, float intensity, float darknessMult) {
        if (intensity <= 0.005f || maxRadius <= 2f) return;

        Matrix4f matrix = gui.pose().last().pose();
        RenderSystem.enableBlend();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);

        int segments = 96;

        float darkEdgeAlpha = Mth.clamp(0.58f * intensity * darknessMult, 0.0f, 0.68f);
        if (darkEdgeAlpha > 0.01f) {
            RenderSystem.defaultBlendFunc();
            float outerScreen = (float) Math.hypot(screenW, screenH);
            float innerShadowStart = maxRadius * 0.72f;
            float innerShadowEnd = maxRadius * 1.45f;

            BufferBuilder bufTrans = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLE_STRIP, DefaultVertexFormat.POSITION_COLOR);
            for (int s = 0; s <= segments; s++) {
                double ang = (Math.PI * 2.0 * s) / segments;
                float cos = (float) Math.cos(ang);
                float sin = (float) Math.sin(ang);

                bufTrans.addVertex(matrix, cx + cos * innerShadowEnd, cy + sin * innerShadowEnd, 0f).setColor(0.02f, 0.02f, 0.03f, darkEdgeAlpha);
                bufTrans.addVertex(matrix, cx + cos * innerShadowStart, cy + sin * innerShadowStart, 0f).setColor(0.02f, 0.02f, 0.03f, 0.0f);
            }
            BufferUploader.drawWithShader(bufTrans.buildOrThrow());

            BufferBuilder bufOuter = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLE_STRIP, DefaultVertexFormat.POSITION_COLOR);
            for (int s = 0; s <= segments; s++) {
                double ang = (Math.PI * 2.0 * s) / segments;
                float cos = (float) Math.cos(ang);
                float sin = (float) Math.sin(ang);

                bufOuter.addVertex(matrix, cx + cos * outerScreen, cy + sin * outerScreen, 0f).setColor(0.01f, 0.01f, 0.02f, darkEdgeAlpha * 1.15f);
                bufOuter.addVertex(matrix, cx + cos * innerShadowEnd, cy + sin * innerShadowEnd, 0f).setColor(0.02f, 0.02f, 0.03f, darkEdgeAlpha);
            }
            BufferUploader.drawWithShader(bufOuter.buildOrThrow());
        }

        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);

        int haloRings = 10;
        for (int rIdx = haloRings; rIdx >= 1; rIdx--) {
            float tOuter = (float) rIdx / haloRings;
            float tInner = (float) (rIdx - 1) / haloRings;

            float falloffOuter = (float) Math.pow(1.0f - tOuter, 1.35f);
            float falloffInner = (float) Math.pow(1.0f - tInner, 1.35f);

            float aOuter = falloffOuter * 0.24f * intensity;
            float aInner = falloffInner * 0.24f * intensity;

            float radOuter = maxRadius * tOuter;
            float radInner = maxRadius * tInner;

            BufferBuilder buf = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLE_STRIP, DefaultVertexFormat.POSITION_COLOR);
            for (int s = 0; s <= segments; s++) {
                double ang = (Math.PI * 2.0 * s) / segments;
                float cos = (float) Math.cos(ang);
                float sin = (float) Math.sin(ang);

                buf.addVertex(matrix, cx + cos * radOuter, cy + sin * radOuter, 0f).setColor(0.96f, 0.93f, 0.88f, aOuter);
                buf.addVertex(matrix, cx + cos * radInner, cy + sin * radInner, 0f).setColor(1.0f, 0.97f, 0.92f, aInner);
            }
            BufferUploader.drawWithShader(buf.buildOrThrow());
        }

        float hotRadius = maxRadius * 0.56f;
        BufferBuilder bufHot = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLE_FAN, DefaultVertexFormat.POSITION_COLOR);
        bufHot.addVertex(matrix, cx, cy, 0f).setColor(1.0f, 0.98f, 0.94f, 0.22f * intensity);
        for (int s = 0; s <= segments; s++) {
            double ang = (Math.PI * 2.0 * s) / segments;
            bufHot.addVertex(matrix, cx + (float) Math.cos(ang) * hotRadius, cy + (float) Math.sin(ang) * hotRadius, 0f)
                  .setColor(1.0f, 0.97f, 0.92f, 0.0f);
        }
        BufferUploader.drawWithShader(bufHot.buildOrThrow());

        RenderSystem.defaultBlendFunc();
    }
    @SubscribeEvent
    public void onRenderGuiPost(RenderGuiEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player == null || mc.options.hideGui) return;

        long now = System.currentTimeMillis();
        boolean shouldShowHud = (mc.screen != null) || (now - lastHudInteractTime < 3000L);
        float targetProgress = shouldShowHud ? 1.0f : 0.0f;
        hudSlideProgress = Mth.lerp(0.12f, hudSlideProgress, targetProgress);

        flashlightSmooth = Mth.lerp(0.24f, flashlightSmooth, flashlightOn ? 1.0f : 0.0f);

        float hpRatio = Mth.clamp(player.getHealth() / Math.max(1f, player.getMaxHealth()), 0f, 1f);
        boolean criticalHp = hpRatio <= 0.30f;
        boolean halfHp = hpRatio <= 0.50f;
        boolean inDamageShock = now < damageShockUntil;
        boolean inSuppression = now < suppressionGlitchUntil;

        GuiGraphics gui = event.getGuiGraphics();
        int w = gui.guiWidth();
        int h = gui.guiHeight();

        RenderSystem.enableBlend();

        if (flashlightSmooth > 0.01f && mc.level != null) {
            Vec3 eye = player.getEyePosition();
            Vec3 look = player.getLookAngle();
            double maxRange = 28.0;
            HitResult hit = mc.level.clip(new ClipContext(eye, eye.add(look.scale(maxRange)), ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));

            boolean hitSomething = hit.getType() != HitResult.Type.MISS;
            double dist = hitSomething ? eye.distanceTo(hit.getLocation()) : maxRange;

            BlockPos targetBlock = BlockPos.containing(hit.getLocation().subtract(look.scale(0.35)));
            int blockLight = mc.level.getBrightness(LightLayer.BLOCK, targetBlock);
            int skyLight = mc.level.getBrightness(LightLayer.SKY, targetBlock);
            float effectiveSky = skyLight * (1.0f - mc.level.getSkyDarken() / 11.0f);
            float ambientLight = Math.max(blockLight, effectiveSky) / 15.0f;
            float darknessMult = Mth.clamp(1.25f - ambientLight * 0.95f, 0.15f, 1.25f);

            float nearFactor = Mth.clamp(1.0f - (float) (dist / maxRange), 0.0f, 1.0f);
            float targetRadiusNorm = Mth.lerp(nearFactor * nearFactor, 0.24f, 0.46f);
            float targetIntensity = hitSomething
                    ? (0.55f + nearFactor * 0.45f) * darknessMult
                    : (0.15f * darknessMult);

            smoothBeamRadius = Mth.lerp(0.18f, smoothBeamRadius, targetRadiusNorm);
            smoothBeamIntensity = Mth.lerp(0.18f, smoothBeamIntensity, targetIntensity * flashlightSmooth);

            float beamCx = w * 0.5f + beamOffsetX;
            float beamCy = h * 0.50f + beamOffsetY;
            float radiusPx = Math.min(w, h) * smoothBeamRadius;

            drawSmoothSpotlight(gui, w, h, beamCx, beamCy, radiusPx, smoothBeamIntensity, darknessMult);
        }

        int tintColor = criticalHp ? 0x16240D12 : (halfHp ? 0x121A151D : 0x0F111B24);
        gui.fill(0, 0, w, h, tintColor);

        int scanAlpha = criticalHp ? 0x1A000000 : (halfHp ? 0x15000000 : 0x10000000);
        for (int y = 0; y < h; y += 2) {
            gui.fill(0, y, w, y + 1, scanAlpha);
        }

        int grainCount = inDamageShock ? 650 : (criticalHp ? 480 : (halfHp ? 290 : 160));
        int whiteGrain = criticalHp ? 0x2CFFFFFF : 0x1DFFFFFF;
        int darkGrain = criticalHp ? 0x35000000 : 0x22000000;
        for (int i = 0; i < grainCount; i++) {
            int gx = random.nextInt(Math.max(1, w));
            int gy = random.nextInt(Math.max(1, h));
            gui.fill(gx, gy, gx + 1, gy + 1, random.nextBoolean() ? whiteGrain : darkGrain);
        }

        long minDelay = criticalHp ? 350L : (halfHp ? 1100L : 2600L);
        int randDelay = criticalHp ? 650 : (halfHp ? 1400 : 3000);

        if (now > nextGlitchTime) {
            nextGlitchTime = now + minDelay + random.nextInt(randDelay);
            glitchEndTime = now + (criticalHp ? 220L : 140L) + random.nextInt(150);
            glitchYRatio = 0.05f + random.nextFloat() * 0.90f;
            glitchType = random.nextInt(3);
        }

        if (now < glitchEndTime || inDamageShock || inSuppression) {
            int bands = inDamageShock ? 4 : (criticalHp ? 3 : (inSuppression ? 2 : 1));
            for (int b = 0; b < bands; b++) {
                int gy = (inDamageShock || inSuppression || b > 0)
                        ? random.nextInt(Math.max(1, h))
                        : (int) (h * glitchYRatio) + random.nextInt(11) - 5;

                int barAlpha = (inDamageShock || criticalHp) ? 0x48FFFFFF : 0x30FFFFFF;
                gui.fill(0, gy - 1, w, gy, 0x35FF1A1A);
                gui.fill(0, gy, w, gy + 2, barAlpha);
                gui.fill(0, gy + 2, w, gy + 3, 0x302266FF);

                int sparks = (inDamageShock || criticalHp) ? 9 : 4;
                for (int k = 0; k < sparks; k++) {
                    int sx = random.nextInt(Math.max(1, w - 40));
                    int sy = gy + random.nextInt(30) - 15;
                    gui.fill(sx, sy, sx + 15 + random.nextInt(35), sy + 1, 0x55FFFFFF);
                }
            }
        }

        float heartbeatPulse = 0f;
        if (criticalHp) {
            double beat = (now % 520L) / 520.0;
            heartbeatPulse = (float) Math.pow(Math.sin(beat * Math.PI), 4.0);
        } else if (halfHp) {
            double beat = (now % 780L) / 780.0;
            heartbeatPulse = (float) Math.pow(Math.sin(beat * Math.PI), 4.0) * 0.45f;
        }

        int vignetteWidth = (int) (w / (criticalHp ? 5.2f : 7.0f));
        int maxAlpha = (int) (165 + heartbeatPulse * 65);
        int bloodRed = criticalHp ? (int) (38 + heartbeatPulse * 55) : (halfHp ? 14 : 0);

        for (int i = 0; i < vignetteWidth; i++) {
            float ratio = 1.0f - ((float) i / vignetteWidth);
            float curve = ratio * ratio;
            int alpha = Mth.clamp((int) (curve * maxAlpha), 0, 245);
            int rCol = Mth.clamp((int) (curve * bloodRed), 0, 255);
            int color = (alpha << 24) | (rCol << 16);
            gui.fill(i, 0, i + 1, h, color);
            gui.fill(w - i - 1, 0, w - i, h, color);
        }

        if (criticalHp || inDamageShock) {
            int topBottomH = h / 9;
            int edgeAlpha = inDamageShock ? 130 : (int) (75 + heartbeatPulse * 65);
            for (int y = 0; y < topBottomH; y++) {
                float ratio = 1.0f - ((float) y / topBottomH);
                int a = (int) (ratio * ratio * edgeAlpha);
                int c = (a << 24) | (0x2A0000);
                gui.fill(0, y, w, y + 1, c);
                gui.fill(0, h - y - 1, w, h - y, c);
            }
        }

        int rightX = w - 12, topY = 12;
        boolean blink = (now / (criticalHp ? 350 : 700)) % 2 == 0;
        String recText = "REC";
        int recWidth = mc.font.width(recText);
        gui.drawString(mc.font, recText, rightX - recWidth, topY, 0xDDEEEEEE, true);
        if (blink) {
            gui.fill(rightX - recWidth - 9, topY + 2, rightX - recWidth - 4, topY + 7, 0xCC991B1B);
        }

        String modelText = getPersonalSerial(player);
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

        if (flashlightOn) {
            String lightTag = "[LED ON]";
            gui.drawString(mc.font, lightTag, micX - mc.font.width(lightTag) - 6, iconY - 1, 0xCCE8F4FF, true);
        }

        if (criticalHp && blink) {
            String warnText = "SIGNAL UNSTABLE // CRITICAL";
            gui.drawString(mc.font, warnText, rightX - mc.font.width(warnText), iconY + 12, 0xCCBB2222, true);
        }
    }
}
