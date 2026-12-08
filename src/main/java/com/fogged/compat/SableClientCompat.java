package com.fogged.compat;

import org.joml.Matrix4d;
import org.joml.Vector3d;

import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ClientSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.plot.LevelPlot;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * Client-side Sable, kept apart from {@link SableCompatibility} because it names {@link ClientSubLevel},
 * which a dedicated server does not have. Only reached when Sable is loaded.
 */
public final class SableClientCompat {

    private SableClientCompat() {}

    /**
     * The matrix taking plot coordinates to world coordinates for the sub-level whose plot holds
     * {@code anchor}, at this frame's interpolated pose; null when {@code anchor} is not in a plot.
     */
    /**
     * The world-space point {@code world} in the plot of the sub-level that holds {@code anchor}, at
     * this frame's pose; null when {@code anchor} is not in a plot.
     */
    public static Vec3 worldToPlot(Level level, BlockPos anchor, Vec3 world) {
        float partial = Minecraft.getInstance().getTimer().getGameTimeDeltaPartialTick(false);
        Matrix4d m = plotToWorld(level, anchor, partial);
        if (m == null) {
            return null;
        }
        Vector3d p = m.invert().transformPosition(new Vector3d(world.x, world.y, world.z));
        return new Vec3(p.x, p.y, p.z);
    }

    private static dev.ryanhcode.sable.companion.math.Pose3dc renderedPose(ClientSubLevel client, float partialTick) {
        dev.ryanhcode.sable.companion.math.Pose3dc drawn = client.renderPose();
        return drawn != null ? drawn : client.renderPose(partialTick);
    }

    /** The pose {@code sub} is drawn with this frame (its logical pose where it is not a client one). */
    static dev.ryanhcode.sable.companion.math.Pose3dc drawnPose(SubLevel sub) {
        if (sub instanceof ClientSubLevel client) {
            dev.ryanhcode.sable.companion.math.Pose3dc drawn = client.renderPose();
            if (drawn != null) {
                return drawn;
            }
        }
        return sub.logicalPose();
    }

    public static Matrix4d plotToWorld(Level level, BlockPos anchor, float partialTick) {
        SubLevelContainer container = SubLevelContainer.getContainer(level);
        if (container == null || !container.inBounds(anchor)) {
            return null;
        }
        LevelPlot plot = container.getPlot(new ChunkPos(anchor));
        SubLevel sub = plot == null ? null : plot.getSubLevel();
        if (sub == null) {
            return null;
        }
        // The pose the ship was drawn with this frame. Not renderPose(partialTick): that one is cached on
        // the ship and recomputed whenever asked with another partial tick, so asking it with ours both
        // put the murk's cut a step off the ship's hull and moved the hull Sable then drew. Our partial
        // only comes in where Sable has not drawn the ship yet this frame.
        var pose = sub instanceof ClientSubLevel client ? renderedPose(client, partialTick) : sub.logicalPose();
        // Properties found again from the numbers: JOML keeps the "pure rotation" flag rotate() set, and
        // Sable's orientation is a hair off unit length, so invert() took the transpose -- a mistake
        // of one part in ten million, times a plot tens of millions of blocks out: three blocks off, the
        // camera put outside a room it stood in.
        return pose.bakeIntoMatrix(new Matrix4d()).determineProperties();
    }
}
