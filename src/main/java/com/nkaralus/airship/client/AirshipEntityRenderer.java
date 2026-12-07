package com.nkaralus.airship.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.nkaralus.airship.entity.AirshipEntity;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;

/**
 * Renders the entire captured AirshipEntity voxel grid in a single pass.
 */
public class AirshipEntityRenderer extends EntityRenderer<AirshipEntity> {
    private final BlockRenderDispatcher blockRenderer;

    public AirshipEntityRenderer(EntityRendererProvider.Context context) {
        super(context);
        this.blockRenderer = context.getBlockRenderDispatcher();
    }

    @Override
    public void render(AirshipEntity entity, float entityYaw, float partialTick, PoseStack poseStack,
                       MultiBufferSource bufferSource, int packedLight) {
        poseStack.pushPose();
        poseStack.mulPose(Axis.YP.rotationDegrees(-entityYaw));
        poseStack.mulPose(Axis.XP.rotationDegrees(entity.getShipPitch()));
        poseStack.mulPose(Axis.ZP.rotationDegrees(entity.getShipRoll()));

        for (AirshipEntity.VoxelEntry voxel : entity.getVisibleVoxels()) {
            poseStack.pushPose();
            poseStack.translate(voxel.dx() - 0.5, voxel.dy(), voxel.dz() - 0.5);
            blockRenderer.renderSingleBlock(voxel.state(), poseStack, bufferSource, packedLight, OverlayTexture.NO_OVERLAY);
            poseStack.popPose();
        }

        poseStack.popPose();
        super.render(entity, entityYaw, partialTick, poseStack, bufferSource, packedLight);
    }

    @Override
    public ResourceLocation getTextureLocation(AirshipEntity entity) {
        return InventoryMenu.BLOCK_ATLAS;
    }
}
