package com.fogged.client;

import com.fogged.AirConfig;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.client.model.data.ModelData;

/**
 * How a fitted filter looks, wherever it is drawn: the centre 8x8 of its item's texture, tiled across the
 * filter's face, shaded toward the murk's colour as it fills.
 */
public final class FilterTexture {
    private static final float SAMPLE = 8.0F;   // texels of the item's texture a tile shows
    private static final float PAD = 4.0F;      // texels skipped at the texture's edge, so the centre shows
    private static final int MAX_CELLS = 64;    // tiles on one face, a cap far above any filter face

    private FilterTexture() {
    }

    /**
     * The sprite of {@code filter}'s item model: a block's own texture for a block, the item's for an item.
     * Null for an item drawn by a renderer of its own (a shield), which has none to show.
     */
    public static TextureAtlasSprite sprite(ItemStack filter) {
        assert filter != null && !filter.isEmpty() : "sprite of no filter";
        BakedModel model = Minecraft.getInstance().getItemRenderer().getModel(filter, null, null, 0);
        if (model == null || model.isCustomRenderer()) {
            warnOnce(filter);
            return null;
        }
        return model.getParticleIcon(ModelData.EMPTY);
    }

    private static net.minecraft.world.item.Item warned;

    // Once per item in a row: the config lists a filter with no texture of its own.
    private static void warnOnce(ItemStack filter) {
        if (filter.getItem() != warned) {
            warned = filter.getItem();
            com.mojang.logging.LogUtils.getLogger().warn("fogged: filter {} is drawn by a renderer of its own and "
                    + "has no texture to show; list another item in intakeFilters", filter.getItem());
        }
    }

    /** ARGB: white when clean, all the way to the murk's colour when clogged ({@code worn} 0..1). */
    public static int tint(float worn) {
        assert worn >= 0.0F && worn <= 1.0F + 1.0E-4F : "worn " + worn;
        float t = Math.min(1.0F, worn);
        int grime = AirConfig.filterPollutionColor();
        int r = (int) (255 + (((grime >> 16) & 0xFF) - 255) * t);
        int g = (int) (255 + (((grime >> 8) & 0xFF) - 255) * t);
        int b = (int) (255 + ((grime & 0xFF) - 255) * t);
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    /**
     * Draws the quad {@code p} (four corners x,y,z in model pixels, in baked order: the second corner along
     * the texture's v from the first, the fourth along its u) as tiles of the sprite's centre.
     */
    public static void tiled(VertexConsumer vc, PoseStack.Pose pose, float[] p, TextureAtlasSprite sprite, int color,
            int light, int overlay, float nx, float ny, float nz) {
        assert vc != null && pose != null && sprite != null : "tiles without a target";
        assert p != null && p.length >= 12 : "a quad needs four corners";
        float width = dist(p, 0, 3);
        float height = dist(p, 0, 1);
        int across = Math.min(MAX_CELLS, Math.max(1, (int) Math.ceil(width / SAMPLE - 1.0E-4F)));
        int down = Math.min(MAX_CELLS / across, Math.max(1, (int) Math.ceil(height / SAMPLE - 1.0E-4F)));
        for (int i = 0; i < across; i++) {
            float a0 = i * SAMPLE;
            float a1 = Math.min(width, a0 + SAMPLE);
            for (int j = 0; j < down; j++) {
                float b0 = j * SAMPLE;
                float b1 = Math.min(height, b0 + SAMPLE);
                float u0 = sprite.getU(PAD / 16.0F);
                float u1 = sprite.getU((PAD + a1 - a0) / 16.0F);
                float v0 = sprite.getV(PAD / 16.0F);
                float v1 = sprite.getV((PAD + b1 - b0) / 16.0F);
                float sa0 = width > 0 ? a0 / width : 0, sa1 = width > 0 ? a1 / width : 1;
                float sb0 = height > 0 ? b0 / height : 0, sb1 = height > 0 ? b1 / height : 1;
                corner(vc, pose, p, sa0, sb0, u0, v0, color, light, overlay, nx, ny, nz);
                corner(vc, pose, p, sa0, sb1, u0, v1, color, light, overlay, nx, ny, nz);
                corner(vc, pose, p, sa1, sb1, u1, v1, color, light, overlay, nx, ny, nz);
                corner(vc, pose, p, sa1, sb0, u1, v0, color, light, overlay, nx, ny, nz);
            }
        }
    }

    // The point at (s along u, t along v) of the quad, bilinear between its corners, in blocks.
    private static void corner(VertexConsumer vc, PoseStack.Pose pose, float[] p, float s, float t, float u, float v,
            int color, int light, int overlay, float nx, float ny, float nz) {
        float x = bilinear(p, 0, s, t);
        float y = bilinear(p, 1, s, t);
        float z = bilinear(p, 2, s, t);
        vc.addVertex(pose, x / 16.0F, y / 16.0F, z / 16.0F).setColor(color).setUv(u, v).setOverlay(overlay)
                .setLight(light).setNormal(pose, nx, ny, nz);
    }

    // Corner 0 at (0,0), 1 at (0,1), 2 at (1,1), 3 at (1,0) in (s,t).
    private static float bilinear(float[] p, int axis, float s, float t) {
        float c0 = p[axis];
        float c1 = p[3 + axis];
        float c2 = p[6 + axis];
        float c3 = p[9 + axis];
        return (1 - s) * ((1 - t) * c0 + t * c1) + s * ((1 - t) * c3 + t * c2);
    }

    private static float dist(float[] p, int a, int b) {
        float dx = p[b * 3] - p[a * 3];
        float dy = p[b * 3 + 1] - p[a * 3 + 1];
        float dz = p[b * 3 + 2] - p[a * 3 + 2];
        return (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
