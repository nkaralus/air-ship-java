package com.nkaralus.airship.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.cora.CoraBotEntity;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.geom.ModelLayerLocation;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.model.geom.builders.CubeDeformation;
import net.minecraft.client.model.geom.builders.CubeListBuilder;
import net.minecraft.client.model.geom.builders.LayerDefinition;
import net.minecraft.client.model.geom.builders.MeshDefinition;
import net.minecraft.client.model.geom.builders.PartDefinition;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

/**
 * Cora's drone: a voxel sphere (8 px core with 6 px caps on every face) in white panels over brushed steel, a gold equator band below the visor,
 * a dark visor cap on the front (the emissive mood layer draws the amber dot-matrix face on it) and a gold-rimmed hub on each side that spins.
 * The texture is painted by tools/gen_cora_textures.py at 4 texels per unit (declared 64 x 32, the PNG is 256 x 128); its UV boxes match these.
 */
public class CoraBotModel extends EntityModel<CoraBotEntity> {
    public static final ModelLayerLocation LAYER = new ModelLayerLocation(ResourceLocation.fromNamespaceAndPath(AirshipMod.MOD_ID, "cora_bot"), "main");

    private final ModelPart body;
    private final ModelPart hubLeft;
    private final ModelPart hubRight;

    public CoraBotModel(ModelPart root) {
        this.body = root.getChild("body");
        this.hubLeft = body.getChild("hub_left");
        this.hubRight = body.getChild("hub_right");
    }

    public static LayerDefinition createLayer() {
        MeshDefinition mesh = new MeshDefinition();
        PartDefinition root = mesh.getRoot();
        // the sphere's centre sits 5 px above the entity's feet (model y grows downwards, feet at y = 24)
        PartDefinition body = root.addOrReplaceChild("body", CubeListBuilder.create()
                        .texOffs(0, 0).addBox(-4.0f, -4.0f, -4.0f, 8, 8, 8)
                        .texOffs(32, 0).addBox(-4.0f, 2.0f, -4.0f, 8, 1, 8, new CubeDeformation(0.15f))
                        .texOffs(0, 16).addBox(-3.0f, -5.0f, -3.0f, 6, 1, 6)
                        .texOffs(24, 16).addBox(-3.0f, 4.0f, -3.0f, 6, 1, 6)
                        .texOffs(0, 24).addBox(-3.0f, -3.0f, -5.0f, 6, 5, 1)
                        .texOffs(16, 24).addBox(-3.0f, -3.0f, 4.0f, 6, 6, 1),
                PartPose.offset(0.0f, 19.0f, 0.0f));
        body.addOrReplaceChild("hub_left", CubeListBuilder.create().texOffs(48, 16).addBox(-0.5f, -2.0f, -2.0f, 1, 4, 4),
                PartPose.offset(-4.5f, 0.0f, 0.0f));
        body.addOrReplaceChild("hub_right", CubeListBuilder.create().texOffs(48, 24).addBox(-0.5f, -2.0f, -2.0f, 1, 4, 4),
                PartPose.offset(4.5f, 0.0f, 0.0f));
        return LayerDefinition.create(mesh, 64, 32);
    }

    @Override
    public void setupAnim(CoraBotEntity entity, float limbSwing, float limbSwingAmount, float ageInTicks, float netHeadYaw, float headPitch) {
        body.y = 19.0f + Mth.sin(ageInTicks * 0.12f) * 0.8f;            // hover bob
        body.xRot = headPitch * Mth.DEG_TO_RAD * 0.5f;                  // tilts toward what she looks at
        body.zRot = Mth.sin(ageInTicks * 0.05f) * 0.06f;
        hubLeft.xRot = ageInTicks * 0.15f;                              // the side hubs turn like gyros
        hubRight.xRot = -ageInTicks * 0.15f;
    }

    @Override
    public void renderToBuffer(PoseStack poseStack, VertexConsumer buffer, int packedLight, int packedOverlay, int color) {
        body.render(poseStack, buffer, packedLight, packedOverlay, color);
    }
}
