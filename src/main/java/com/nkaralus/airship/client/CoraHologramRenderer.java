package com.nkaralus.airship.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.cora.CoraHologramEntity;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

import javax.annotation.Nullable;

/**
 * Cora docked: a slim humanoid drawn with entityTranslucentEmissive (full-bright, see-through cyan with amber piping, projector scanlines baked into
 * the skin's alpha) plus two floating data panels at her shoulders. The whole projection breathes slightly so it reads as light, not a body.
 */
public class CoraHologramRenderer extends LivingEntityRenderer<CoraHologramEntity, PlayerModel<CoraHologramEntity>> {
    private static final ResourceLocation SKIN = ResourceLocation.fromNamespaceAndPath(AirshipMod.MOD_ID, "textures/entity/cora/cora_hologram.png");
    private static final ResourceLocation PANEL = ResourceLocation.fromNamespaceAndPath(AirshipMod.MOD_ID, "textures/entity/cora/holo_panel.png");
    private static final int FULL_BRIGHT = 0xF000F0;

    public CoraHologramRenderer(EntityRendererProvider.Context context) {
        super(context, new PlayerModel<>(context.bakeLayer(ModelLayers.PLAYER_SLIM), true), 0.0f);
    }

    @Override
    public ResourceLocation getTextureLocation(CoraHologramEntity entity) {
        return SKIN;
    }

    @Nullable
    @Override
    protected RenderType getRenderType(CoraHologramEntity entity, boolean bodyVisible, boolean translucent, boolean glowing) {
        return RenderType.entityTranslucentEmissive(SKIN);
    }

    @Override
    protected boolean shouldShowName(CoraHologramEntity entity) {
        return false;
    }

    @Override
    public void render(CoraHologramEntity entity, float entityYaw, float partialTick, PoseStack poseStack, MultiBufferSource buffers, int packedLight) {
        float t = entity.tickCount + partialTick;
        poseStack.pushPose();
        float breathe = 1.0f + Mth.sin(t * 0.08f) * 0.01f;
        poseStack.translate(0.0f, 0.04f + Mth.sin(t * 0.05f) * 0.02f, 0.0f);   // floats a hair above the disc
        poseStack.scale(0.94f * breathe, 0.94f * breathe, 0.94f * breathe);
        super.render(entity, entityYaw, partialTick, poseStack, buffers, FULL_BRIGHT);
        poseStack.popPose();

        poseStack.pushPose();
        float bodyYaw = Mth.rotLerp(partialTick, entity.yBodyRotO, entity.yBodyRot);
        poseStack.mulPose(Axis.YP.rotationDegrees(-bodyYaw));
        VertexConsumer vc = buffers.getBuffer(RenderType.entityTranslucentEmissive(PANEL));
        panel(poseStack, vc, -0.85f, 1.55f + Mth.sin(t * 0.06f) * 0.04f, -0.15f, 25.0f);
        panel(poseStack, vc, 0.85f, 1.45f + Mth.sin(t * 0.06f + 1.7f) * 0.04f, -0.15f, -25.0f);
        poseStack.popPose();
    }

    /** One 0.6 x 0.45 panel centred at (x, y, z) in the hologram's body frame, turned toward her front by {@code yawDeg}. */
    private static void panel(PoseStack poseStack, VertexConsumer vc, float x, float y, float z, float yawDeg) {
        poseStack.pushPose();
        poseStack.translate(x, y, z);
        poseStack.mulPose(Axis.YP.rotationDegrees(yawDeg));
        PoseStack.Pose pose = poseStack.last();
        float hw = 0.3f;
        float hh = 0.225f;
        quadVertex(vc, pose, -hw, -hh, 0.0f, 1.0f);
        quadVertex(vc, pose, hw, -hh, 1.0f, 1.0f);
        quadVertex(vc, pose, hw, hh, 1.0f, 0.0f);
        quadVertex(vc, pose, -hw, hh, 0.0f, 0.0f);
        // the back face, so the panel shows from behind too
        quadVertex(vc, pose, -hw, hh, 0.0f, 0.0f);
        quadVertex(vc, pose, hw, hh, 1.0f, 0.0f);
        quadVertex(vc, pose, hw, -hh, 1.0f, 1.0f);
        quadVertex(vc, pose, -hw, -hh, 0.0f, 1.0f);
        poseStack.popPose();
    }

    private static void quadVertex(VertexConsumer vc, PoseStack.Pose pose, float x, float y, float u, float v) {
        vc.addVertex(pose, x, y, 0.0f).setColor(255, 255, 255, 220).setUv(u, v).setOverlay(OverlayTexture.NO_OVERLAY).setLight(FULL_BRIGHT)
                .setNormal(pose, 0.0f, 0.0f, 1.0f);
    }
}
