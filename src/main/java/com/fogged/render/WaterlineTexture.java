package com.fogged.render;

import com.fogged.murk.MurkField;
import com.fogged.Config;
import com.fogged.CompatConfig;
import com.fogged.RenderConfig;
import com.fogged.compat.SableCompatibility;
import com.fogged.compat.SableSurfaceSamples;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import static com.fogged.render.WaterlineChamfer.*;
import static com.fogged.render.WaterlineSeeds.*;
import static com.fogged.render.WaterlineStamps.*;
import static com.fogged.render.WaterlineMap.*;
import static com.fogged.render.WaterlineRescan.*;

/** The waterline map's textures: the fields packed into texels and uploaded, the foam colour texture, and the debug dump. */
public final class WaterlineTexture {
    private WaterlineTexture() {
    }

    // Create / drop / invalidate the baked foam colour map. Returns true when it needs (re)filling this
    // frame: it was just created, or the colours and width it was baked with have since changed.
    static boolean syncFoamColorTexture(boolean wanted) {
        assert cells >= 0 : "negative map size";
        if (!wanted) {
            if (foamColorTexture != null) {
                foamColorTexture.close();
                foamColorTexture = null;
            }
            return false;
        }
        int signature = foamSignature();
        if (foamColorTexture == null) {
            foamColorTexture = newFoamColorTexture();
            lastFoamSignature = signature;
            return true;
        }
        if (signature != lastFoamSignature) {
            lastFoamSignature = signature;
            return true;
        }
        return false;
    }

    static int foamSignature() {
        assert Config.planeColor().length >= 3 : "plane colour has no rgb";
        assert Config.foamColor().length >= 3 : "foam colour has no rgb";
        float[] plane = Config.planeColor();
        float[] foam = Config.foamColor();
        int h = Float.floatToIntBits((float) (double) RenderConfig.FOAM_WIDTH.get());
        for (int i = 0; i < 3; i++) {
            h = h * 31 + Float.floatToIntBits(plane[i]);
        }
        for (int i = 0; i < 4; i++) {
            h = h * 31 + Float.floatToIntBits(foam[i]);
        }
        return h;
    }

    static DynamicTexture newFoamColorTexture() {
        DynamicTexture tex = new DynamicTexture(new NativeImage(NativeImage.Format.RGBA, cells, cells, false));
        tex.setFilter(true, false); // LINEAR between cells, matching how the shader samples the map
        GlStateManager._bindTexture(tex.getId());
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        return tex;
    }

    // Refill the texture's pixels from the fields -- the work rows only when `partial`, the rest being
    // unchanged since the last refill, else all of them -- and upload.
    static void upload(boolean partial) {
        assert texture != null : "upload with no texture";
        assert shown.length == cells * cells : "shown field is not the map's size";
        final float maxCells = MAX_DIST * cellsPerBlock;
        NativeImage img = texture.getPixels();
        NativeImage foamImg = foamColorTexture == null ? null : foamColorTexture.getPixels();
        // Hoisted out of the per-texel loop: each is a config lookup.
        float[] planeCol = foamImg == null ? null : Config.planeColor();
        float[] foamCol = foamImg == null ? null : Config.foamColor();
        float foamWidth = foamImg == null ? 0.0F : (float) (double) RenderConfig.FOAM_WIDTH.get();
        // The pack plane samples this map clamped with no bounds test, so the rim is pinned to bare plane
        // colour, or foam touching it would streak to the horizon.
        int rimPixel = foamImg == null ? 0
                : packAbgr(planeCol[0] * PLANE_BASE, planeCol[1] * PLANE_BASE, planeCol[2] * PLANE_BASE);
        // The foam fades out on the map's inscribed circle less a block (the camera is within a block of
        // the centre), so past it every texel matches the pinned rim and the map's square never shows.
        float halfCells = cells * 0.5F;
        float fadeTo = Math.max(1.0F, halfCells - FOAM_FADE_MARGIN * cellsPerBlock);
        float fadeFrom = Math.min(FOAM_FADE_START * halfCells, fadeTo - cellsPerBlock);
        for (int z = 0; z < cells; z++) {
            int x0 = partial ? workMin[z] : 0;
            int x1 = partial ? workMax[z] : cells - 1;
            for (int x = x0; x <= x1; x++) {
                int i = z * cells + x;
                float d = Math.min(shown[i], maxCells);
                float dp = Math.min(shownP[i], maxCells);
                float dn = Math.min(shownN[i], maxCells);
                int v = (int) (d / maxCells * 255.0F + 0.5F) & 0xFF;
                int g = (int) (dp / maxCells * 255.0F + 0.5F) & 0xFF;
                int bl = (int) (dn / maxCells * 255.0F + 0.5F) & 0xFF;
                int h = (int) (Mth.clamp(targetH[i], 0.0F, 1.0F) * 255.0F + 0.5F) & 0xFF;
                // ABGR: crossing, plant and band distances, then the share of a ship's clearing band.
                img.setPixelRGBA(x, z, (h << 24) | (bl << 16) | (g << 8) | v);
                if (foamImg != null) {
                    float rx = x - halfCells + 0.5F;
                    float rz = z - halfCells + 0.5F;
                    float keep = 1.0F - Mth.clamp(((float) Math.sqrt(rx * rx + rz * rz) - fadeFrom)
                            / (fadeTo - fadeFrom), 0.0F, 1.0F);
                    keep = keep * keep * (3.0F - 2.0F * keep); // smoothstep, as the shaders'
                    foamImg.setPixelRGBA(x, z, keep <= 0.0F ? rimPixel
                            : foamPixel(Math.min(d, dn) / cellsPerBlock, dp / cellsPerBlock, planeCol,
                                    foamCol, foamWidth, keep));
                }
            }
        }
        texture.upload();
        if (foamColorTexture != null) {
            foamColorTexture.upload();
        }
    }

    static int foamPixel(float solidBlocks, float plantBlocks,
                                 float[] plane, float[] foamCol, float width, float keep) {
        float foam = 0.0F;
        if (width > 0.0F) {
            float solidEdge = SOLID_STRENGTH
                    * (1.0F - Mth.clamp(solidBlocks / (width * SOLID_STRENGTH), 0.0F, 1.0F));
            float plantEdge = PLANT_STRENGTH
                    * (1.0F - Mth.clamp(plantBlocks / (width * PLANT_STRENGTH), 0.0F, 1.0F));
            float edge = Math.max(solidEdge, plantEdge);
            foam = edge * edge * (3.0F - 2.0F * edge);
            foam = (float) Math.ceil(foam * FOAM_STEPS) / FOAM_STEPS;
            foam *= foamCol[3] * keep;
        }
        return packAbgr(Mth.lerp(foam, plane[0] * PLANE_BASE, foamCol[0]),
                Mth.lerp(foam, plane[1] * PLANE_BASE, foamCol[1]),
                Mth.lerp(foam, plane[2] * PLANE_BASE, foamCol[2]));
    }

    static int packAbgr(float r, float g, float b) {
        return 0xFF000000 | (channel(b) << 16) | (channel(g) << 8) | channel(r);
    }

    static int channel(float v) {
        return (int) (Mth.clamp(v, 0.0F, 1.0F) * 255.0F + 0.5F) & 0xFF;
    }

    // The map's texture, all far water, linear-filtered and clamped so the border does not wrap.
    static void newTexture() {
        assert size > 0 : "texture for a map of no size";
        assert cells > 0 : "texture for an empty map";
        if (texture != null) {
            texture.close();
        }
        if (foamColorTexture != null) {
            foamColorTexture.close();
            foamColorTexture = null; // re-created at the new size by the next update()
        }
        NativeImage img = new NativeImage(NativeImage.Format.RGBA, cells, cells, false);
        for (int z = 0; z < cells; z++) {
            for (int x = 0; x < cells; x++) {
                img.setPixelRGBA(x, z, 0xFFFFFFFF); // start "all far water" (R = G = B = 255)
            }
        }
        texture = new DynamicTexture(img);
        texture.setFilter(true, false); // LINEAR for a smooth ring between cells; no mipmaps

        GlStateManager._bindTexture(texture.getId());
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);

    }

    /**
     * Dev only (AutoPilot): the foam field round a world point as text, a row per cell along Z: per
     * cell the shown crossing distance R (0-9 in blocks, '.' past 9), then the same row of the
     * per-tick target, the blocks-only field, and where the hull meets the surface ('#' crossing,
     * '+' band) by a fresh probe, so the field can be checked against the hull cell by cell.
     */
    public static java.util.List<String> dump(Level level, double wx, double wz, int halfBlocks) {
        assert level != null : "dump without a level";
        assert halfBlocks >= 0 : "negative dump radius";
        java.util.List<String> out = new java.util.ArrayList<>();
        if (cells == 0) {
            out.add("no map");
            return out;
        }
        final int C = cellsPerBlock;
        int cx = Mth.floor((wx - originX) * C), cz = Mth.floor((wz - originZ) * C);
        int r = halfBlocks * C;
        char[][] hull = new char[2 * r + 1][2 * r + 1];
        for (char[] row : hull) {
            java.util.Arrays.fill(row, ' ');
        }
        double surfaceY = MurkField.openSurface(level);
        if (SABLE) {
            SableSurfaceSamples.stampSubLevels(level, surfaceY, MurkSurfaces.lowestNear(wx, wz, 64, surfaceY),
                    (x, z) -> MurkSurfaces.at(x, z, surfaceY, surfaceY), foamBand(), originX, originZ, size, C,
                    (x, z, w) -> {
                        int a = x - cx + r, b = z - cz + r;
                        if (a >= 0 && b >= 0 && a <= 2 * r && b <= 2 * r) {
                            hull[b][a] = w >= 1.0F ? '#' : '+';
                        }
                    });
        }
        out.add(String.format(java.util.Locale.ROOT, "origin %d %d, cell %d %d, surface %.3f, local surface here %.3f, well floor %d, sable foam %s, columns: shown | target | blocks | hull",
                originX, originZ, cx, cz, surfaceY, MurkSurfaces.at(wx, wz, surfaceY, surfaceY), ClearWells.floorAt(Mth.floor(wx), Mth.floor(wz)),
                CompatConfig.SABLE_FOAM.getAsBoolean()));
        for (int dz = -r; dz <= r; dz++) {
            StringBuilder a = new StringBuilder(), b = new StringBuilder(), c = new StringBuilder();
            for (int dx = -r; dx <= r; dx++) {
                int x = cx + dx, z = cz + dz;
                if (x < 0 || z < 0 || x >= cells || z >= cells) {
                    a.append('?'); b.append('?'); c.append('?');
                    continue;
                }
                int i = z * cells + x;
                a.append(digit(Math.min(shown[i], shownN[i])));
                b.append(digit(Math.min(target[i], targetN[i])));
                c.append(digit(Math.min(blockDist[i], blockDistN[i])));
            }
            out.add(a + " | " + b + " | " + c + " | " + new String(hull[dz + r]));
        }
        return out;
    }

    static char digit(float cellsAway) {
        float blocks = cellsAway / cellsPerBlock;
        return blocks >= 9.5F ? '.' : (char) ('0' + Math.round(blocks));
    }

}
