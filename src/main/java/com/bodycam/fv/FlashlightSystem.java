package com.bodycam.fv;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;

public class FlashlightSystem {
    public static boolean isOn = false;
    public static float smooth = 0f;
    private static float lagYaw = 0f, lagPitch = 0f, bobPhase = 0f;
    private static float offX = 0f, offY = 0f, smoothRadius = 0.36f, smoothIntensity = 0f;

    public static void toggle(Player p) {
        isOn = !isOn;
        p.playSound(SoundEvents.UI_BUTTON_CLICK.value(), 0.45f, isOn ? 1.55f : 1.15f);
    }

    public static void updatePhysics(float smoothYaw, float smoothPitch, float walkTime) {
        lagYaw = Mth.lerp(0.15f, lagYaw, -smoothYaw * 1.65f);
        lagPitch = Mth.lerp(0.15f, lagPitch, -smoothPitch * 1.65f);
        offX = Mth.lerp(0.15f, offX, -smoothYaw * 9.0f);
        offY = Mth.lerp(0.15f, offY, -smoothPitch * 9.0f);
        bobPhase = walkTime;
    }

    public static void renderWorldBeam(RenderLevelStageEvent event, float walkBob) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS || smooth <= 0.01f) return;
        Minecraft mc = Minecraft.getInstance();
        Player p = mc.player;
        if (p == null || mc.level == null) return;

        float pt = event.getPartialTick().getGameTimeDeltaPartialTick(true);
        Vec3 camPos = event.getCamera().getPosition();
        float yaw = p.getViewYRot(pt) + lagYaw + Mth.cos(bobPhase) * 0.75f * walkBob;
        float pitch = p.getViewXRot(pt) + lagPitch + Math.abs(Mth.sin(bobPhase)) * 0.65f * walkBob;
        Vec3 dir = Vec3.directionFromRotation(pitch, yaw).normalize();
        Vec3 right = dir.cross(new Vec3(0, 1, 0));
        right = right.lengthSqr() < 1.0E-4 ? new Vec3(1, 0, 0) : right.normalize();
        Vec3 up = right.cross(dir).normalize();
        Vec3 origin = p.getEyePosition(pt).add(right.scale(0.11)).add(up.scale(-0.13)).subtract(dir.scale(0.15));

        int grid = 27;
        float maxAng = (float) Math.toRadians(16.0);
        double maxDist = 36.0;
        Vec3[][] pts = new Vec3[grid][grid];
        float[][] alp = new float[grid][grid];

        for (int ix = 0; ix < grid; ix++) {
            float nx = (ix / (float) (grid - 1)) * 2f - 1f;
            for (int iy = 0; iy < grid; iy++) {
                float ny = (iy / (float) (grid - 1)) * 2f - 1f;
                float r = (float) Math.sqrt(nx * nx + ny * ny);
                if (r > 1f) continue;

                Vec3 ray = dir.add(right.scale(Math.tan(nx * maxAng))).add(up.scale(Math.tan(ny * maxAng))).normalize();
                HitResult hit = mc.level.clip(new ClipContext(origin, origin.add(ray.scale(maxDist)), ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, p));
                if (hit.getType() != HitResult.Type.BLOCK) continue;

                BlockHitResult bh = (BlockHitResult) hit;
                BlockPos bp = bh.getBlockPos();
                BlockState bs = mc.level.getBlockState(bp);
                Direction f = bh.getDirection();
                Vec3 norm = new Vec3(f.getStepX(), f.getStepY(), f.getStepZ());
                Vec3 surf = hit.getLocation();

                if (bs.is(Blocks.SNOW) && bs.hasProperty(SnowLayerBlock.LAYERS)) {
                    double topY = bp.getY() + (bs.getValue(SnowLayerBlock.LAYERS) * 0.125);
                    if (surf.y < topY) surf = new Vec3(surf.x, topY, surf.z);
                    norm = new Vec3(0, 1, 0);
                }

                pts[ix][iy] = surf.add(norm.scale(0.012));
                float dFade = (float) Math.pow(Mth.clamp(1f - (float) (origin.distanceTo(surf) / maxDist), 0f, 1f), 0.65);
                float t = Mth.clamp((r - 0.76f) / 0.24f, 0f, 1f);
                float edge = 1f - (t * t * (3f - 2f * t));
                alp[ix][iy] = ((float) Math.exp(-3.2f * r * r) * 0.68f + edge * 0.44f) * dFade * smooth;
            }
        }
        PoseStack pose = event.getPoseStack();
        pose.pushPose();
        pose.translate(-camPos.x, -camPos.y, -camPos.z);
        RenderSystem.enableBlend();
        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);

        Matrix4f mat = pose.last().pose();
        BufferBuilder buf = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
        boolean drawn = false;

        for (int ix = 0; ix < grid - 1; ix++) {
            for (int iy = 0; iy < grid - 1; iy++) {
                Vec3 p00 = pts[ix][iy], p10 = pts[ix + 1][iy], p01 = pts[ix][iy + 1], p11 = pts[ix + 1][iy + 1];
                float a00 = alp[ix][iy], a10 = alp[ix + 1][iy], a01 = alp[ix][iy + 1], a11 = alp[ix + 1][iy + 1];
                if (p00 == null || p10 == null || p01 == null || p11 == null) continue;
                if (a00 <= 0.001f && a10 <= 0.001f && a01 <= 0.001f && a11 <= 0.001f) continue;
                double gap = Math.max(0.75, origin.distanceToSqr(p00) * 0.013);
                if (p00.distanceToSqr(p11) > gap || p10.distanceToSqr(p01) > gap) continue;

                buf.addVertex(mat, (float) p00.x, (float) p00.y, (float) p00.z).setColor(1f, 0.97f, 0.91f, a00);
                buf.addVertex(mat, (float) p10.x, (float) p10.y, (float) p10.z).setColor(1f, 0.97f, 0.91f, a10);
                buf.addVertex(mat, (float) p11.x, (float) p11.y, (float) p11.z).setColor(1f, 0.97f, 0.91f, a11);
                buf.addVertex(mat, (float) p00.x, (float) p00.y, (float) p00.z).setColor(1f, 0.97f, 0.91f, a00);
                buf.addVertex(mat, (float) p11.x, (float) p11.y, (float) p11.z).setColor(1f, 0.97f, 0.91f, a11);
                buf.addVertex(mat, (float) p01.x, (float) p01.y, (float) p01.z).setColor(1f, 0.97f, 0.91f, a01);
                drawn = true;
            }
        }
        if (drawn) BufferUploader.drawWithShader(buf.buildOrThrow());

        RenderSystem.enableCull();
        RenderSystem.depthMask(true);
        RenderSystem.defaultBlendFunc();
        pose.popPose();
    }

    public static void renderHudAtmosphere(GuiGraphics gui, Minecraft mc, Player p, int w, int h) {
        smooth = Mth.lerp(0.24f, smooth, isOn ? 1f : 0f);
        if (smooth <= 0.01f || mc.level == null) return;

        Vec3 eye = p.getEyePosition(), look = p.getLookAngle();
        HitResult hit = mc.level.clip(new ClipContext(eye, eye.add(look.scale(36.0)), ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, p));
        boolean hitBlock = hit.getType() != HitResult.Type.MISS;
        double dist = hitBlock ? eye.distanceTo(hit.getLocation()) : 36.0;

        BlockPos tb = BlockPos.containing(hit.getLocation().subtract(look.scale(0.35)));
        float amb = Math.max(mc.level.getBrightness(LightLayer.BLOCK, tb), mc.level.getBrightness(LightLayer.SKY, tb) * (1f - mc.level.getSkyDarken() / 11f)) / 15f;
        float darkMult = Mth.clamp(1.30f - amb * 0.90f, 0.20f, 1.30f);

        float near = Mth.clamp(1f - (float) (dist / 36.0), 0f, 1f);
        smoothRadius = Mth.lerp(0.18f, smoothRadius, Mth.lerp(near * near, 0.28f, 0.50f));
        smoothIntensity = Mth.lerp(0.18f, smoothIntensity, (hitBlock ? (0.75f + near * 0.45f) : 0.20f) * darkMult * smooth);
        if (smoothIntensity <= 0.005f) return;

        float cx = w * 0.5f + offX, cy = h * 0.50f + offY, rad = Math.min(w, h) * smoothRadius;
        Matrix4f mat = gui.pose().last().pose();
        RenderSystem.enableBlend();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        int seg = 84;

        float edgeA = Mth.clamp(0.40f * smoothIntensity * darkMult, 0f, 0.48f);
        if (edgeA > 0.01f) {
            RenderSystem.defaultBlendFunc();
            float out = (float) Math.hypot(w, h), s1 = rad * 0.85f, s2 = rad * 1.65f;
            BufferBuilder bt = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLE_STRIP, DefaultVertexFormat.POSITION_COLOR);
            for (int s = 0; s <= seg; s++) {
                double a = (Math.PI * 2.0 * s) / seg;
                bt.addVertex(mat, cx + (float) Math.cos(a) * s2, cy + (float) Math.sin(a) * s2, 0f).setColor(0.02f, 0.02f, 0.03f, edgeA);
                bt.addVertex(mat, cx + (float) Math.cos(a) * s1, cy + (float) Math.sin(a) * s1, 0f).setColor(0.02f, 0.02f, 0.03f, 0f);
            }
            BufferUploader.drawWithShader(bt.buildOrThrow());

            BufferBuilder bo = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLE_STRIP, DefaultVertexFormat.POSITION_COLOR);
            for (int s = 0; s <= seg; s++) {
                double a = (Math.PI * 2.0 * s) / seg;
                bo.addVertex(mat, cx + (float) Math.cos(a) * out, cy + (float) Math.sin(a) * out, 0f).setColor(0.01f, 0.01f, 0.02f, edgeA * 1.1f);
                bo.addVertex(mat, cx + (float) Math.cos(a) * s2, cy + (float) Math.sin(a) * s2, 0f).setColor(0.02f, 0.02f, 0.03f, edgeA);
            }
            BufferUploader.drawWithShader(bo.buildOrThrow());
        }

        RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE);
        BufferBuilder bg = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLE_FAN, DefaultVertexFormat.POSITION_COLOR);
        bg.addVertex(mat, cx, cy, 0f).setColor(1f, 0.98f, 0.94f, 0.16f * smoothIntensity);
        for (int s = 0; s <= seg; s++) {
            double a = (Math.PI * 2.0 * s) / seg;
            bg.addVertex(mat, cx + (float) Math.cos(a) * (rad * 0.85f), cy + (float) Math.sin(a) * (rad * 0.85f), 0f).setColor(0.98f, 0.96f, 0.92f, 0f);
        }
        BufferUploader.drawWithShader(bg.buildOrThrow());
        RenderSystem.defaultBlendFunc();
    }
}
