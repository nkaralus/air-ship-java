package com.nkaralus.airship.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.nkaralus.airship.AirshipMod;
import com.nkaralus.airship.cora.CoraBotEntity;
import com.nkaralus.airship.cora.CoraStateMachine;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.MobRenderer;
import net.minecraft.client.renderer.entity.RenderLayerParent;
import net.minecraft.client.renderer.entity.layers.RenderLayer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

/** Draws the drone shell, then the emissive visor for her current mood (a full-bright "eyes" pass, like a spider's eyes). */
public class CoraBotRenderer extends MobRenderer<CoraBotEntity, CoraBotModel> {
    private static final ResourceLocation SHELL = ResourceLocation.fromNamespaceAndPath(AirshipMod.MOD_ID, "textures/entity/cora/cora_bot.png");
    private static final Map<CoraStateMachine.Mood, RenderType> VISORS = new EnumMap<>(CoraStateMachine.Mood.class);

    static {
        for (CoraStateMachine.Mood mood : CoraStateMachine.Mood.values()) {
            VISORS.put(mood, RenderType.eyes(ResourceLocation.fromNamespaceAndPath(AirshipMod.MOD_ID,
                    "textures/entity/cora/cora_bot_visor_" + mood.name().toLowerCase(Locale.ROOT) + ".png")));
        }
    }

    public CoraBotRenderer(EntityRendererProvider.Context context) {
        super(context, new CoraBotModel(context.bakeLayer(CoraBotModel.LAYER)), 0.25f);
        addLayer(new VisorLayer(this));
    }

    @Override
    public ResourceLocation getTextureLocation(CoraBotEntity entity) {
        return SHELL;
    }

    private static final class VisorLayer extends RenderLayer<CoraBotEntity, CoraBotModel> {
        VisorLayer(RenderLayerParent<CoraBotEntity, CoraBotModel> parent) {
            super(parent);
        }

        @Override
        public void render(PoseStack poseStack, MultiBufferSource buffers, int packedLight, CoraBotEntity entity, float limbSwing, float limbSwingAmount,
                           float partialTick, float ageInTicks, float netHeadYaw, float headPitch) {
            getParentModel().renderToBuffer(poseStack, buffers.getBuffer(VISORS.get(entity.getMood())), 0xF000F0, OverlayTexture.NO_OVERLAY, -1);
        }
    }
}
