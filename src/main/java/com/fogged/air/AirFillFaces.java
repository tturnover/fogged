package com.fogged.air;

import java.util.List;
import com.fogged.registry.ModTags;
import it.unimi.dsi.fastutil.doubles.DoubleList;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.BooleanOp;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import static com.fogged.air.AirFillWalk.*;
import static com.fogged.air.AirFill.*;
import static com.fogged.air.AirFillState.*;

/** Which block faces air passes: collision masks per state, cached until tags reload, and whether a cell is loaded or escapes. */
public final class AirFillFaces {
    private AirFillFaces() {
    }

    static BlockState stateAt(Level level, Others others, BlockPos pos) {
        return others == null || others.ownHas(pos) ? level.getBlockState(pos)
                : net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
    }

    static boolean loaded(Level level, Others others, BlockPos pos) {
        return others == null || others.ownHas(pos) ? level.isLoaded(pos) : others.loaded(pos);
    }

    // Open sky by the MOTION_BLOCKING heightmap, not canSeeSky, which sees through glass roofs. Past a ship's
    // plot only other frames can cover a cell, so the heightmap is not asked there.
    static boolean escapes(Level level, Others others, BlockPos pos) {
        if (!level.dimensionType().hasSkyLight()) {
            return false;
        }
        return others != null && !others.ownHas(pos)
                || pos.getY() >= level.getHeight(Heightmap.Types.MOTION_BLOCKING, pos.getX(), pos.getZ());
    }

    /**
     * Whether the block closes {@code face} to air: its collision shape covers the face, or walls the cell
     * across that axis anywhere (a sliding door's panel). Never for {@link ModTags#LETS_AIR_THROUGH}.
     */
    public static boolean closes(Level level, BlockPos pos, BlockState state, Direction face) {
        if (state.isAir()) {
            return false;
        }
        if (state.getBlock().hasDynamicShape()) {
            return (mask(state, state.getCollisionShape(level, pos)) & (1 << face.ordinal())) != 0;
        }
        byte mask = FACE_CACHE.getOrDefault(state, (byte) -1);
        if (mask == -1) {
            mask = mask(state, state.getCollisionShape(level, pos));
            FACE_CACHE.put(state, mask);
        }
        return (mask & (1 << face.ordinal())) != 0;
    }

    // Bit per Direction ordinal: the faces this state closes (see closes).
    static byte mask(BlockState state, VoxelShape collision) {
        assert state != null && collision != null : "mask of nothing";
        if (state.is(ModTags.LETS_AIR_THROUGH)) {
            return 0;
        }
        VoxelShape shape = inCell(collision);
        byte mask = 0;
        for (Direction d : DIRECTIONS) {
            if (Block.isFaceFull(shape, d) || wallAcross(shape, d.getAxis())) {
                mask |= (byte) (1 << d.ordinal());
            }
        }
        return mask;
    }

    // Whether the shape holds a whole wall across the cell somewhere along `axis`: some slice of it at
    // right angles to the axis covers the full square. Checked at the middle of every span between the
    // shape's own breaks along the axis, which is everywhere a slice can differ.
    static boolean wallAcross(VoxelShape shape, Direction.Axis axis) {
        if (shape.isEmpty()) {
            return false;
        }
        List<AABB> boxes = shape.toAabbs();
        DoubleList breaks = shape.getCoords(axis);
        for (int i = 0; i + 1 < breaks.size(); i++) {
            double t = (breaks.getDouble(i) + breaks.getDouble(i + 1)) * 0.5;
            if (t <= 0.0 || t >= 1.0) {
                continue;
            }
            VoxelShape slice = Shapes.empty();
            for (AABB b : boxes) {
                if (b.min(axis) <= t && b.max(axis) >= t) {
                    // The box's footprint across the axis, stretched the whole way along it.
                    slice = Shapes.or(slice, switch (axis) {
                        case X -> Shapes.box(0, b.minY, b.minZ, 1, b.maxY, b.maxZ);
                        case Y -> Shapes.box(b.minX, 0, b.minZ, b.maxX, 1, b.maxZ);
                        case Z -> Shapes.box(b.minX, b.minY, 0, b.maxX, b.maxY, 1);
                    });
                }
            }
            if (Block.isShapeFullBlock(slice)) {
                return true;
            }
        }
        return false;
    }

    // The part of a shape inside its own cell. Only that can close the cell's faces, and the full-face
    // test compares a face against exactly one block: a shape running past its cell -- an air
    // compressor's housing, a fence's post -- has faces wider than that and would read as open, so
    // the air went straight through a compressor's sides.
    static VoxelShape inCell(VoxelShape shape) {
        return Shapes.join(shape, Shapes.block(), BooleanOp.AND);
    }

}
