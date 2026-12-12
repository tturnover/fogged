package com.fogged.client;


import com.fogged.block.AirCompressorIntakeBlock;
import com.fogged.block.AirCompressorIntakeBlockEntity;
import com.fogged.block.AirIntakeShapes;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;

import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.BlockEntityRendererProvider;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.Direction;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Draws an air intake's filter: the plane behind its mesh (AirIntakeShapes#HOOD_PLANE / FRAME_PLANE),
 * in the fitted filter's own texture, as FilterTexture draws every filter.
 */
public class AirIntakeRenderer implements BlockEntityRenderer<AirCompressorIntakeBlockEntity> {

    public AirIntakeRenderer(BlockEntityRendererProvider.Context context) {
    }

    @Override
    public void render(AirCompressorIntakeBlockEntity be, float partialTick, PoseStack pose, MultiBufferSource buffers,
            int packedLight, int packedOverlay) {
        ItemStack filter = be.filter();
        BlockState state = be.getBlockState();
        if (filter.isEmpty() || !state.getValue(AirCompressorIntakeBlock.FILTERED)) {
            return;
        }
        TextureAtlasSprite sprite = FilterTexture.sprite(filter);
        if (sprite == null) {
            return;
        }
        Direction feeds = state.getValue(AirCompressorIntakeBlock.FACING);
        boolean vertical = feeds.getAxis() == Direction.Axis.Y;
        AirIntakeShapes.Plane plane = vertical ? AirIntakeShapes.FRAME_PLANE : AirIntakeShapes.HOOD_PLANE;
        int color = FilterTexture.tint((float) be.worn());

        pose.pushPose();
        orient(pose, feeds, vertical, plane);
        float[] f = plane.from();
        float[] to = plane.to();
        VertexConsumer vc = buffers.getBuffer(RenderType.cutout());
        // Corners counter-clockwise as seen from the face's side, as the game bakes model faces.
        if (plane.face() == Direction.UP) {
            quad(f[0], to[1], f[2], f[0], to[1], to[2], to[0], to[1], to[2], to[0], to[1], f[2]);
            FilterTexture.tiled(vc, pose.last(), QUAD, sprite, color, packedLight, packedOverlay, 0, 1, 0);
        } else { // NORTH
            quad(to[0], to[1], f[2], to[0], f[1], f[2], f[0], f[1], f[2], f[0], to[1], f[2]);
            FilterTexture.tiled(vc, pose.last(), QUAD, sprite, color, packedLight, packedOverlay, 0, 0, -1);
        }
        pose.popPose();
    }

    // Turned as the blockstate turns the model (ModBlockStateProvider#airIntake), about y for the hood and
    // by 180 about x for a frame feeding up, then by the element's own turn about its origin.
    private static void orient(PoseStack pose, Direction feeds, boolean vertical, AirIntakeShapes.Plane plane) {
        assert pose != null && feeds != null && plane != null : "orient without a pose";
        pose.translate(0.5F, 0.5F, 0.5F);
        if (vertical) {
            if (feeds == Direction.UP) {
                pose.mulPose(Axis.XP.rotationDegrees(-180.0F));
            }
        } else {
            pose.mulPose(Axis.YP.rotationDegrees(-feeds.toYRot()));
        }
        pose.translate(-0.5F, -0.5F, -0.5F);
        if (plane.angle() == 0.0F) {
            return;
        }
        float[] o = plane.origin();
        pose.translate(o[0] / 16, o[1] / 16, o[2] / 16);
        Axis axis = switch (plane.axis()) {
            case X -> Axis.XP;
            case Y -> Axis.YP;
            case Z -> Axis.ZP;
        };
        pose.mulPose(axis.rotationDegrees(plane.angle()));
        pose.translate(-o[0] / 16, -o[1] / 16, -o[2] / 16);
    }

    // The face's corners, in model pixels, render thread only.
    private static final float[] QUAD = new float[12];

    private static void quad(float... corners) {
        assert corners.length == 12 : "a quad has four corners";
        System.arraycopy(corners, 0, QUAD, 0, 12);
    }
}
