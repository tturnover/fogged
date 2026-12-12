package com.fogged.block;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fogged.air.AirBody;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

/** The intakes feeding one compressor unit: where they are, what each supplies, and their filters. */
final class CompressorIntakes {
    // Each intake with the ducts between it and the unit; null until first looked up.
    private Map<BlockPos, Integer> intakes;
    private Set<BlockPos> ducts = Set.of();
    private final List<BlockPos> liveMouths = new ArrayList<>(); // mouths of the intakes giving clean air
    // The intakes giving clean air, with what each supplies (blocks/s) and whether through a filter.
    private record Live(BlockPos pos, double flow, boolean filtered) {}
    private final List<Live> live = new ArrayList<>();
    private double supplyFlow; // blocks/s, all the live intakes together

    /** Whether they have never been looked up. */
    boolean unknown() {
        return intakes == null;
    }

    /** Blocks of air per second the live intakes supply. */
    double flow() {
        return supplyFlow;
    }

    // The intakes feeding the unit: one set right behind a member, feeding it, or one feeding a duct
    // network that runs from a member's back.
    void find(Level level, List<BlockPos> members, Direction facing) {
        assert level != null && members != null && facing != null : "intakes without a unit";
        assert !members.isEmpty() : "a unit of no blocks";
        Map<BlockPos, Integer> found = new LinkedHashMap<>();
        Set<BlockPos> walked = new HashSet<>();
        for (BlockPos m : members) {
            BlockPos back = m.relative(facing.getOpposite());
            BlockState there = level.getBlockState(back);
            if (there.getBlock() instanceof AirCompressorIntakeBlock
                    && there.getValue(AirCompressorIntakeBlock.FACING) == facing) {
                found.merge(back.immutable(), 0, Math::min);
            } else {
                Map<BlockPos, Integer> reached = AirDuctBlock.intakes(level, back, facing.getOpposite(), walked);
                for (Map.Entry<BlockPos, Integer> e : reached.entrySet()) {
                    Integer had = found.get(e.getKey());
                    found.put(e.getKey(), had == null ? e.getValue() : Math.min(had, e.getValue()));
                }
            }
        }
        intakes = found;
        ducts = walked;
    }

    // What the intakes give, as the state the unit settles in without it: PRESSURIZING when at least
    // one draws clean air, else UNFILTERED, CLOGGED or NO_INTAKE; null while an intake's mouth is unloaded.
    CompressorState supply(Level level, boolean contributes) {
        assert level != null && intakes != null : "supply before the intakes were found";
        assert ducts != null : "no duct set";
        liveMouths.clear();
        live.clear();
        supplyFlow = 0.0;
        boolean unknown = false;
        boolean murk = false;
        boolean clogged = false;
        boolean gone = false;
        for (Map.Entry<BlockPos, Integer> entry : intakes.entrySet()) {
            BlockPos in = entry.getKey();
            BlockState s = level.getBlockState(in);
            if (!(s.getBlock() instanceof AirCompressorIntakeBlock)) {
                gone = true;
                continue;
            }
            AirCompressorIntakeBlock.Supply supply = AirCompressorIntakeBlock.supply(level, in, s);
            if (level.getBlockEntity(in) instanceof AirCompressorIntakeBlockEntity ib) {
                ib.feeding(level.getGameTime(), contributes && supply.clean()
                        ? AirCompressorIntakeBlock.flow(level, in, s, supply, entry.getValue()) : 0.0);
            }
            switch (supply) {
                case CLEAN, FILTERED -> {
                    liveMouths.add(AirCompressorIntakeBlock.mouth(in, s));
                    double flow = AirCompressorIntakeBlock.flow(level, in, s, supply, entry.getValue());
                    live.add(new Live(in, flow, supply == AirCompressorIntakeBlock.Supply.FILTERED));
                    supplyFlow += flow;
                }
                case MURK -> murk = true;
                case CLOGGED -> clogged = true;
                case UNKNOWN -> unknown = true;
                case BLOCKED -> {
                }
            }
        }
        if (gone) {
            dropGone(level);
        }
        if (!liveMouths.isEmpty()) {
            return CompressorState.PRESSURIZING;
        }
        if (unknown) {
            return null;
        }
        return clogged ? CompressorState.CLOGGED
                : murk ? CompressorState.UNFILTERED : CompressorState.NO_INTAKE;
    }

    // Broken or replaced: drop it now; the next look (a re-check, or soon) finds any new one.
    private void dropGone(Level level) {
        intakes = new LinkedHashMap<>(intakes);
        java.util.Iterator<BlockPos> it = intakes.keySet().iterator();
        while (it.hasNext()) {
            Block block = level.getBlockState(it.next()).getBlock();
            if (!(block instanceof AirCompressorIntakeBlock)) {
                it.remove();
            }
        }
    }

    // Wear the filters the air drawn this tick came through, by each intake's share of the flow.
    void wear(Level level, double took) {
        assert level != null && took >= 0.0 : "wear " + took;
        if (supplyFlow <= 0.0) {
            return;
        }
        for (Live in : live) {
            if (in.filtered()) {
                AirCompressorIntakeBlock.wear(level, in.pos(), took * in.flow() / supplyFlow);
            }
        }
    }

    // Whether every clean intake draws from inside the room it pumps: the unit would breathe its own air
    // back in. One intake drawing from outside is enough.
    boolean inside(AirBody body) {
        assert body != null : "inside no room";
        if (liveMouths.isEmpty()) {
            return false; // nothing drawing at all: that is the supply's to say, not this
        }
        for (BlockPos mouth : liveMouths) {
            if (!body.cells().contains(mouth.asLong())) {
                return false;
            }
        }
        return true;
    }

    // The unit's intakes.
    List<BlockPos> list() {
        return intakes == null ? List.of() : new ArrayList<>(intakes.keySet());
    }

    // The average pollution, 0..1, of the filters fitted to the intakes; 0 with none fitted.
    double averagePollution(Level level) {
        assert level != null : "pollution without a level";
        assert intakes == null || intakes.size() < 4096 : "intake count " + intakes.size();
        double sum = 0.0;
        int n = 0;
        for (BlockPos in : list()) {
            BlockState s = level.getBlockState(in);
            if (s.getBlock() instanceof AirCompressorIntakeBlock && s.getValue(AirCompressorIntakeBlock.FILTERED)
                    && level.getBlockEntity(in) instanceof AirCompressorIntakeBlockEntity be) {
                sum += s.getValue(AirCompressorIntakeBlock.POLLUTION) >= AirCompressorIntakeBlock.CLOGGED ? 1.0 : be.worn();
                n++;
            }
        }
        return n == 0 ? 0.0 : sum / n;
    }

    // Whether the intakes have filters fitted and every one is clogged.
    boolean allClogged(Level level) {
        assert level != null : "clogged without a level";
        int n = 0;
        for (BlockPos in : list()) {
            BlockState s = level.getBlockState(in);
            if (s.getBlock() instanceof AirCompressorIntakeBlock && s.getValue(AirCompressorIntakeBlock.FILTERED)) {
                if (s.getValue(AirCompressorIntakeBlock.POLLUTION) < AirCompressorIntakeBlock.CLOGGED) {
                    return false;
                }
                n++;
            }
        }
        return n > 0;
    }

    // How many of the intake filters are clogged.
    int clogged(Level level) {
        assert level != null : "clogged without a level";
        assert intakes == null || intakes.size() < 4096 : "intake count " + intakes.size();
        int n = 0;
        for (BlockPos in : list()) {
            BlockState s = level.getBlockState(in);
            if (s.getBlock() instanceof AirCompressorIntakeBlock && s.getValue(AirCompressorIntakeBlock.FILTERED)
                    && s.getValue(AirCompressorIntakeBlock.POLLUTION) >= AirCompressorIntakeBlock.CLOGGED) {
                n++;
            }
        }
        return n;
    }

    // The intake half of the goggles' mirror (see AirCompressorCore#writeClient).
    void writeClient(CompoundTag tag, Level level) {
        assert tag != null && level != null : "intake mirror without a tag or level";
        List<BlockPos> all = list();
        int fitted = 0;
        for (BlockPos in : all) {
            BlockState st = level.getBlockState(in);
            if (st.getBlock() instanceof AirCompressorIntakeBlock && st.getValue(AirCompressorIntakeBlock.FILTERED)) {
                fitted++;
            }
        }
        tag.putInt("Intakes", all.size());
        tag.putInt("Filters", fitted);
        tag.putInt("Polluted", (int) Math.round(averagePollution(level) * 100));
        tag.putInt("Clogged", clogged(level));
    }
}
