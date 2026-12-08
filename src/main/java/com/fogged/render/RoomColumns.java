package com.fogged.render;

import com.fogged.murk.MurkField;

import com.fogged.Config;
import com.fogged.compat.IrisCompatibility;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * Where a sealed room's air runs up through the murk's surface -- a shaft pumped clear, a room built
 * across the surface -- so the surface is not drawn there: there is no murk in that column to have a
 * surface. A small texture around the camera, one texel per block column, holding how many blocks of
 * room air run down from the murk's top layer ({@link MurkField}) in that column; 0 where the
 * column holds none. The plane and the mist leave out every column above 0, and the murk pass over the
 * frame starts the murk that much lower there, so the shaft seen from above is clear down to where its
 * air ends.
 *
 * <p>Client only, from the room cells the server sends ({@link RoomAir}); rebuilt only when those
 * change, the surface moves a block, or the camera wanders off the middle of the texture.
 */
public final class RoomColumns {

    private RoomColumns() {}

    /** Edge of the texture in blocks: the rooms the player is told of reach 96 blocks from them. */
    static final int SIZE = 256;

    private static DynamicTexture texture;
    private static int originX;
    private static int originZ;
    private static boolean any;
    private static int builtVersion = -1;
    private static int builtBand = Integer.MIN_VALUE;
    private static ClientLevel builtLevel;
    private static boolean builtOn;

    /** Bring the texture up to date for a camera at {@code cam}. Render thread. */
    static void update(ClientLevel level, Vec3 cam) {
        if (level == null) {
            return;
        }
        boolean on = Config.dimensionEnabled(level) && !Config.synced(Config.FLIP_FOG);
        LongOpenHashSet cells = on ? RoomAir.cells() : new LongOpenHashSet();
        int version = RoomAir.version();
        int band = MurkField.openTopBlock(level);
        int cx = Mth.floor(cam.x);
        int cz = Mth.floor(cam.z);
        boolean centred = Math.abs(cx - (originX + SIZE / 2)) < SIZE / 4 && Math.abs(cz - (originZ + SIZE / 2)) < SIZE / 4;
        boolean stale = texture == null || version != builtVersion || band != builtBand || level != builtLevel
                || on != builtOn || any && !centred;
        if (!stale) {
            return;
        }
        builtOn = on;
        builtVersion = version;
        builtBand = band;
        builtLevel = level;
        if (texture == null) {
            texture = new DynamicTexture(new NativeImage(NativeImage.Format.RGBA, SIZE, SIZE, false));
            texture.setFilter(false, false);
            RenderSystem.bindTexture(texture.getId());
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        }
        originX = cx - SIZE / 2;
        originZ = cz - SIZE / 2;
        NativeImage img = texture.getPixels();
        img.fillRect(0, 0, SIZE, SIZE, 0);
        boolean found = false;
        for (long c : cells) {
            if (BlockPos.getY(c) != band) {
                continue;
            }
            int x = BlockPos.getX(c) - originX;
            int z = BlockPos.getZ(c) - originZ;
            if (x < 0 || z < 0 || x >= SIZE || z >= SIZE) {
                continue;
            }
            int depth = 1;
            while (depth < 255 && cells.contains(BlockPos.offset(c, 0, -depth, 0))) {
                depth++;
            }
            img.setPixelRGBA(x, z, 0xFF000000 | depth);
            found = true;
        }
        // Green beside the columns near one, so the plane rings the hole's edge with foam and looks for it
        // nowhere else (fogged_nearHole; 3 is FOGGED_HOLE_REACH in fogged_columns.glsl).
        if (found) {
            for (int z = 0; z < SIZE; z++) {
                for (int x = 0; x < SIZE; x++) {
                    if ((img.getPixelRGBA(x, z) & 0xFF) == 0 || (img.getPixelRGBA(x, z) & 0xFF00) != 0) {
                        continue;
                    }
                    for (int dz = -3; dz <= 3; dz++) {
                        for (int dx = -3; dx <= 3; dx++) {
                            int nx = x + dx, nz = z + dz;
                            if (nx >= 0 && nz >= 0 && nx < SIZE && nz < SIZE && (img.getPixelRGBA(nx, nz) & 0xFF) == 0) {
                                img.setPixelRGBA(nx, nz, img.getPixelRGBA(nx, nz) | 0xFF00FF00);
                            }
                        }
                    }
                }
            }
        }
        any = found;
        texture.upload();
    }

    /** Whether any column is cut this frame. */
    static boolean any() {
        return any && texture != null;
    }

    static int textureId() {
        return texture == null ? 0 : texture.getId();
    }

    /** Where the texture's corner is in the world, as block X / Z. */
    static int originX() {
        return originX;
    }

    static int originZ() {
        return originZ;
    }

    /**
     * Bind the texture to Sampler2 and set ColumnInfo: its corner in the shader's own XZ frame (the
     * world less {@code offX}/{@code offZ}) and its edge, 0 when no column is cut.
     */
    static void applyToPack(int program, double offX, double offZ) {
        boolean on = any();
        if (on) {
            IrisCompatibility.sampler(program, "fogged_Columns", texture.getId(), 3);
        }
        IrisCompatibility.uniform3f(program, "fogged_ColumnInfo", (float) (originX - offX), (float) (originZ - offZ),
                on ? (float) SIZE : 0.0F);
    }

    /** As {@link #apply}, for this mod's code spliced into a shader pack's program. */
    static void apply(ShaderInstance shader, double offX, double offZ) {
        boolean on = any();
        RenderSystem.setShaderTexture(2, on ? texture.getId() : 0);
        shader.safeGetUniform("ColumnInfo").set((float) (originX - offX), (float) (originZ - offZ), on ? (float) SIZE : 0.0F);
    }
}
