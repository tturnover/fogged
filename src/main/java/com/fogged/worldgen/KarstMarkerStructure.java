package com.fogged.worldgen;

import com.fogged.Config;
import com.fogged.WorldgenConfig;

import java.util.Optional;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import com.fogged.registry.ModStructures;

import net.minecraft.core.BlockPos;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureType;

/**
 * A structure that builds nothing, marking the chunks KarstPillarsFeature raises towers in, so vanilla
 * /locate and structure tags find them. Both ask the same pure function of the seed, so a marker can't drift
 * off its tower.
 */
public class KarstMarkerStructure extends Structure {

    public static final MapCodec<KarstMarkerStructure> CODEC = RecordCodecBuilder.mapCodec(
            instance -> instance.group(
                    settingsCodec(instance),
                    KarstPillarsFeature.Layout.CODEC
                            .optionalFieldOf("kind", KarstPillarsFeature.Layout.ANY)
                            .forGetter(structure -> structure.kind))
                    .apply(instance, KarstMarkerStructure::new));

    // Which kind of group this marker looks for, so a ridge and a field of isles can be located apart
    // from each other rather than only as "a pillar somewhere".
    private final KarstPillarsFeature.Layout kind;

    // Chunks either side of the candidate that are searched for a tower. A tower's cell is chunk-sized
    // but its top leans away from its foot, so the tower nearest a chunk may be rooted in a neighbour.
    private static final int SEARCH_CHUNKS = 1;

    public KarstMarkerStructure(StructureSettings settings, KarstPillarsFeature.Layout kind) {
        super(settings);
        this.kind = kind;
    }

    @Override
    protected Optional<GenerationStub> findGenerationPoint(GenerationContext context) {
        if (!WorldgenConfig.GENERATE_PILLARS.get()) {
            return Optional.empty();
        }
        int centreX = context.chunkPos().getMiddleBlockX();
        int centreZ = context.chunkPos().getMiddleBlockZ();
        // Only as far as the search box: a hit further out belongs to a chunk nearer to it, and letting
        // this one claim it too would scatter markers over ground with no tower on it.
        int range = (SEARCH_CHUNKS + 1) * 16;
        BlockPos spawn = KarstPlacement.spawnAnchor(context.seed(), context.randomState().sampler());
        BlockPos tower = KarstPlacement.findNearest(context.seed(), spawn, centreX, centreZ, range,
                com.fogged.murk.MurkSchedule.peakHeight(), context.heightAccessor().getMinBuildHeight(),
                context.heightAccessor().getMaxBuildHeight(), kind);
        if (tower == null) {
            return Optional.empty();
        }
        return Optional.of(new GenerationStub(tower, builder -> builder.addPiece(new KarstMarkerPiece(tower))));
    }

    @Override
    public StructureType<?> type() {
        return ModStructures.KARST_MARKER.get();
    }
}
