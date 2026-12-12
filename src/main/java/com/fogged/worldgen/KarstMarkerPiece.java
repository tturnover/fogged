package com.fogged.worldgen;

import com.fogged.registry.ModStructurePieces;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.StructureManager;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.pieces.StructurePieceSerializationContext;

/**
 * The one piece of KarstMarkerStructure, which builds nothing: a start with no pieces is discarded before
 * /locate sees it. postProcess must stay empty, or the towers are built twice.
 */
public class KarstMarkerPiece extends StructurePiece {

    public KarstMarkerPiece(BlockPos pos) {
        // A one-block box on the tower's own column: enough to be a valid piece, small enough that it
        // never claims ground and never adapts the terrain around it.
        super(ModStructurePieces.KARST_MARKER.get(), 0, new BoundingBox(pos));
    }

    public KarstMarkerPiece(CompoundTag tag) {
        super(ModStructurePieces.KARST_MARKER.get(), tag);
    }

    @Override
    protected void addAdditionalSaveData(StructurePieceSerializationContext context, CompoundTag tag) {
        // Nothing of its own to save: the bounding box the base class writes is the whole of it.
    }

    @Override
    public void postProcess(WorldGenLevel level, StructureManager structures, ChunkGenerator generator,
            RandomSource random, BoundingBox box, ChunkPos chunkPos, BlockPos pos) {
        // Intentionally empty -- see the class note.
    }
}
