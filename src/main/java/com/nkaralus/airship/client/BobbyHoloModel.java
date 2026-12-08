package com.nkaralus.airship.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.cora.BobbyHoloEntity;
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
 * Bobby: a small dog with oversized feathered butterfly ears and a plumed tail (the Papillon), plus bolt-on armour (circuit ribs, a back plate and a swept
 * crest) that only the Guardian Robot Wolf shows. One 64 x 64 texture per form; the UV boxes are laid out by tools in this repo's texture generator.
 */
public class BobbyHoloModel extends EntityModel<BobbyHoloEntity> {
    public static final ModelLayerLocation LAYER = new ModelLayerLocation(ResourceLocation.fromNamespaceAndPath(AirshipMod.MOD_ID, "bobby_holo"), "main");

    private final ModelPart root;
    private final ModelPart head;
    private final ModelPart earLeft;
    private final ModelPart earRight;
    private final ModelPart tail;
    private final ModelPart legFl;
    private final ModelPart legFr;
    private final ModelPart legBl;
    private final ModelPart legBr;
    private final ModelPart armour;

    public BobbyHoloModel(ModelPart root) {
        this.root = root;
        this.head = root.getChild("head");
        this.earLeft = head.getChild("ear_left");
        this.earRight = head.getChild("ear_right");
        this.tail = root.getChild("tail");
        this.legFl = root.getChild("leg_fl");
        this.legFr = root.getChild("leg_fr");
        this.legBl = root.getChild("leg_bl");
        this.legBr = root.getChild("leg_br");
        this.armour = root.getChild("armour");
    }

    public static LayerDefinition createLayer() {
        MeshDefinition mesh = new MeshDefinition();
        PartDefinition root = mesh.getRoot();
        root.addOrReplaceChild("body", CubeListBuilder.create().texOffs(0, 0).addBox(-3.0f, -3.0f, -5.0f, 6.0f, 6.0f, 10.0f), PartPose.offset(0.0f, 16.0f, 0.0f));
        PartDefinition head = root.addOrReplaceChild("head", CubeListBuilder.create().texOffs(0, 16).addBox(-2.5f, -3.0f, -5.0f, 5.0f, 5.0f, 5.0f)
                .texOffs(20, 16).addBox(-1.5f, -0.5f, -8.0f, 3.0f, 2.0f, 3.0f), PartPose.offset(0.0f, 13.0f, -5.0f));
        // the butterfly ears: wide, flat, swept out and up
        head.addOrReplaceChild("ear_left", CubeListBuilder.create().texOffs(0, 26).addBox(0.0f, -6.0f, -0.5f, 5.0f, 6.0f, 1.0f), PartPose.offsetAndRotation(1.5f, -2.5f, -1.0f, 0.0f, 0.0f, 0.6f));
        head.addOrReplaceChild("ear_right", CubeListBuilder.create().texOffs(0, 26).mirror().addBox(-5.0f, -6.0f, -0.5f, 5.0f, 6.0f, 1.0f), PartPose.offsetAndRotation(-1.5f, -2.5f, -1.0f, 0.0f, 0.0f, -0.6f));
        // the plumed tail curls up over the back
        root.addOrReplaceChild("tail", CubeListBuilder.create().texOffs(12, 26).addBox(-1.5f, -5.0f, 0.0f, 3.0f, 5.0f, 2.0f), PartPose.offsetAndRotation(0.0f, 14.0f, 5.0f, 0.9f, 0.0f, 0.0f));
        CubeListBuilder leg = CubeListBuilder.create().texOffs(24, 26).addBox(-1.0f, 0.0f, -1.0f, 2.0f, 5.0f, 2.0f);
        root.addOrReplaceChild("leg_fl", leg, PartPose.offset(2.0f, 19.0f, -3.5f));
        root.addOrReplaceChild("leg_fr", leg, PartPose.offset(-2.0f, 19.0f, -3.5f));
        root.addOrReplaceChild("leg_bl", leg, PartPose.offset(2.0f, 19.0f, 3.5f));
        root.addOrReplaceChild("leg_br", leg, PartPose.offset(-2.0f, 19.0f, 3.5f));
        // Guardian Robot Wolf armour: glowing circuit ribs down both flanks, a back plate, a swept crest on the head
        PartDefinition armour = root.addOrReplaceChild("armour", CubeListBuilder.create(), PartPose.ZERO);
        armour.addOrReplaceChild("plate", CubeListBuilder.create().texOffs(34, 4).addBox(-3.5f, -4.0f, -4.0f, 7.0f, 1.0f, 8.0f, new CubeDeformation(0.1f)), PartPose.offset(0.0f, 16.0f, 0.0f));
        armour.addOrReplaceChild("rib_left", CubeListBuilder.create().texOffs(34, 0).addBox(3.0f, -1.0f, -4.0f, 1.0f, 1.0f, 7.0f), PartPose.offset(0.0f, 16.0f, 0.0f));
        armour.addOrReplaceChild("rib_right", CubeListBuilder.create().texOffs(34, 0).addBox(-4.0f, -1.0f, -4.0f, 1.0f, 1.0f, 7.0f), PartPose.offset(0.0f, 16.0f, 0.0f));
        armour.addOrReplaceChild("crest", CubeListBuilder.create().texOffs(34, 14).addBox(-1.0f, -5.5f, -4.0f, 2.0f, 3.0f, 5.0f), PartPose.offsetAndRotation(0.0f, 13.0f, -5.0f, -0.3f, 0.0f, 0.0f));
        return LayerDefinition.create(mesh, 64, 64);
    }

    @Override
    public void setupAnim(BobbyHoloEntity entity, float limbSwing, float limbSwingAmount, float ageInTicks, float netHeadYaw, float headPitch) {
        head.yRot = netHeadYaw * ((float) Math.PI / 180.0f);
        head.xRot = headPitch * ((float) Math.PI / 180.0f);
        float flutter = Mth.sin(ageInTicks * 0.15f) * 0.06f;
        earLeft.zRot = 0.6f + flutter;
        earRight.zRot = -0.6f - flutter;
        boolean curled = entity.isLapping();
        float swing = curled ? 0.0f : limbSwing;
        float amount = curled ? 0.0f : limbSwingAmount;
        legFl.xRot = Mth.cos(swing * 0.9f) * 1.2f * amount;
        legBr.xRot = legFl.xRot;
        legFr.xRot = Mth.cos(swing * 0.9f + (float) Math.PI) * 1.2f * amount;
        legBl.xRot = legFr.xRot;
        tail.yRot = Mth.sin(ageInTicks * (curled ? 0.2f : 0.45f)) * 0.5f;          // the happy wag
        tail.xRot = 0.9f + (curled ? 0.2f : 0.0f);
        armour.visible = entity.getForm() == BobbyHoloEntity.Form.GUARDIAN_WOLF;
    }

    @Override
    public void renderToBuffer(PoseStack poseStack, VertexConsumer buffer, int packedLight, int packedOverlay, int color) {
        root.render(poseStack, buffer, packedLight, packedOverlay, color);
    }
}
