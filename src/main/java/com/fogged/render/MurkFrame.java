package com.fogged.render;

import com.fogged.compat.IrisCompatibility;

import org.joml.Matrix4f;

import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;

/**
 * Everything the murk's shaders share about where the murk is this frame, made in one place and bound in
 * one place. Each renderer (the plane, the mist, the murk over the frame, the shader-pack path) calls
 * {@link #bind} or {@link #bindToPack} and nothing else, so a new way of cutting the murk is added here and
 * every renderer has it.
 *
 * <ul>
 *   <li>{@link MurkColumns}: the murk's top per column -- zones and rooms' air up through the surface;</li>
 *   <li>{@link ShipRooms}: the rooms on Sable ships, which move;</li>
 *   <li>{@link ShipPeel}: per pixel, where each line of sight runs through a ship room's air;</li>
 *   <li>{@link MurkAirMask}: the clear air the volumetric murk is marched around (the murk pass only).</li>
 * </ul>
 */
public final class MurkFrame {

    private MurkFrame() {}

    /** Milliseconds the foam map took to update this frame, for the debug HUD. */
    static double mapMs;

    /**
     * Bring every shared piece up to date, before any murk is drawn this frame. Render thread.
     *
     * @param surfaceY   the open surface
     * @param mapBlocks  how far the foam map reaches
     * @param pack       whether a shader pack draws the frame (the foam map then bakes its colour too)
     */
    static void update(ClientLevel level, Vec3 cam, Frustum frustum, float partial, Matrix4f view, Matrix4f projection,
            double surfaceY, int mapBlocks, boolean pack) {
        ClearWells.update(level, cam, frustum);
        ShipRooms.update(level, cam, partial);
        MurkSurfaces.update(level, cam, partial);
        long t0 = System.nanoTime();
        WaterlineMap.update(level, cam, Mth.floor(surfaceY), mapBlocks, pack);
        mapMs = (System.nanoTime() - t0) / 1.0e6;
        MurkColumns.update(level, cam);
        ShipPeel.render(level, cam, view, projection, partial);
    }

    /**
     * Bind the shared pieces to {@code shader}, whose frame is the world less {@code offX}, {@code offY},
     * {@code offZ}. {@code peel} false where the frame being drawn into is not the one the peel was made
     * for (Distant Horizons' buffers): the ship rooms are then found by their cells alone.
     */
    static void bind(ShaderInstance shader, double offX, double offY, double offZ, boolean peel) {
        MurkColumns.bind(shader, offX, offY, offZ);
        ShipRooms.applyCells(shader);
        if (peel) {
            ShipPeel.apply(shader);
        } else {
            shader.safeGetUniform("ShipPeel").set(0.0F);
        }
    }

    /** As {@link #bind}, for this mod's code spliced into a shader pack's program; {@code on} false cuts nothing. */
    static void bindToPack(int program, double offX, double offZ, boolean on) {
        MurkColumns.bindToPack(program, offX, offZ, on);
        if (on) {
            ShipRooms.applyToPack(program);
        } else {
            IrisCompatibility.uniform1i(program, "fogged_ShipCount", 0);
        }
    }

    /** The clear air the volumetric murk is marched around, about a camera at {@code cam}; none with {@code on} false. */
    static void bindAir(ShaderInstance shader, ClientLevel level, Vec3 cam, boolean on) {
        if (on) {
            MurkAirMask.update(level, cam);
            MurkAirMask.apply(shader, cam);
            shader.safeGetUniform("WorldTexel").set((float) (cam.x - Math.floor(cam.x)), (float) (cam.y - Math.floor(cam.y)),
                    (float) (cam.z - Math.floor(cam.z)));
        } else {
            shader.safeGetUniform("AirInfo").set(0.0F, 0.0F, 0.0F, 0.0F);
            shader.safeGetUniform("SphereCount").set(0);
        }
    }
}
