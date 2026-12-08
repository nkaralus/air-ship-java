package com.nkaralus.airship.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.cora.BobbyHoloEntity;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

import javax.annotation.Nullable;

/**
 * Bobby, drawn as light: the Papillon is a translucent cyan-gold hologram at 0.55 scale, the Guardian Robot Wolf a larger (1.35) obsidian-and-indigo
 * machine with glowing cyan circuit ribs. Both are drawn full-bright so they read as projections even at night.
 */
public class BobbyHoloRenderer extends MobRenderer<BobbyHoloEntity, BobbyHoloModel> {
    private static final ResourceLocation PAPILLON = ResourceLocation.fromNamespaceAndPath(AirshipMod.MOD_ID, "textures/entity/bobby_papillon.png");
    private static final ResourceLocation GUARDIAN = ResourceLocation.fromNamespaceAndPath(AirshipMod.MOD_ID, "textures/entity/bobby_guardian.png");
    private static final int FULL_BRIGHT = 0xF000F0;

    public BobbyHoloRenderer(EntityRendererProvider.Context context) {
        super(context, new BobbyHoloModel(context.bakeLayer(BobbyHoloModel.LAYER)), 0.3f);
    }

    @Override
    public ResourceLocation getTextureLocation(BobbyHoloEntity entity) {
        return entity.getForm() == BobbyHoloEntity.Form.GUARDIAN_WOLF ? GUARDIAN : PAPILLON;
    }

    @Nullable
    @Override
    protected RenderType getRenderType(BobbyHoloEntity entity, boolean bodyVisible, boolean translucent, boolean glowing) {
        return RenderType.entityTranslucentEmissive(getTextureLocation(entity));
    }

    @Override
    protected void scale(BobbyHoloEntity entity, PoseStack poseStack, float partialTick) {
        float s = entity.getForm().scale;
        poseStack.scale(s, s, s);
        this.shadowRadius = 0.45f * s;
        poseStack.translate(0.0f, Mth.sin((entity.tickCount + partialTick) * 0.08f) * 0.01f, 0.0f);   // a projection hovers a hair
    }

    @Override
    protected boolean shouldShowName(BobbyHoloEntity entity) {
        return false;
    }

    @Override
    public void render(BobbyHoloEntity entity, float entityYaw, float partialTick, PoseStack poseStack, MultiBufferSource buffers, int packedLight) {
        super.render(entity, entityYaw, partialTick, poseStack, buffers, FULL_BRIGHT);
    }
}
