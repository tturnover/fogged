package com.fogged.block;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.fogged.air.AirFill;
import com.fogged.air.AirBody;
import com.fogged.air.AirPockets;
import com.fogged.air.AirPocketMeasure;
import com.fogged.air.AirPocketPressure;
import com.fogged.Config;
import com.fogged.AirConfig;
import com.fogged.registry.ModParticles;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.Vec3;

/**
 * Everything an air compressor does, whichever {@link CompressorHost} drives it: it adds air to the room
 * its outlet opens into ({@link AirPockets}), never takes any away, and pays per block through its host's
 * {@link Drive}. It draws through its intakes, needing a filter on one that draws from the murk.
 */
public final class AirCompressorCore {

    /** What the unit's air is doing. */
    public enum State {
        /** No power. */
        OFF,
        NO_INTAKE,
        /** Its outlet is walled off. */
        BLOCKED,
        /** Its room is bigger than any that holds air ({@link Config#POCKET_MAX_VOLUME}). */
        OVERSIZE,
        /** Air is going out of its room through a hole below the air line. */
        LEAK,
        /** Pumping its room up. */
        PRESSURIZING,
        /** Its room is full. */
        SEALED,
        /** Every intake feeding it is in the murk without a filter. */
        UNFILTERED,
        /** Every intake that could feed it has a clogged filter: change them. */
        CLOGGED,
        /** A redstone signal has it stopped. */
        STOPPED,
        /** Its room is open to the air over the murk: there is nothing to hold. */
        VENTED;

        static State of(int ordinal) {
            return ordinal >= 0 && ordinal < values().length ? values()[ordinal] : OFF;
        }
    }

    /** What pays for the air. */
    public interface Drive {
        /** The share of full power the unit could run at this tick, 0..1, for a unit of {@code members}. */
        float power(List<BlockPos> members);

        /** Pay to pump up to {@code want} blocks of air this tick; returns how many it paid for. */
        int filter(int want);

        /** Whether this is a shaft, turned by Create rather than paid in FE. */
        default boolean shaft() {
            return false;
        }

        /**
         * The goggles' lines for what this drive is spending, client side: a grey label, then the amount
         * in aqua -- the way Create shows stress and Create Crafts & Additions shows energy.
         */
        default List<net.minecraft.network.chat.Component> readout() {
            return List.of();
        }
    }

    /** Intakes, outlets and an outlet with no room are looked at again this often. */
    private static final int FAST_RECHECK = 20;
    /** And whether the outlets still open into the same room, this often. */
    private static final int RECHECK_INTERVAL = 100;
    private static final float[] AIR_TINT = {0.92F, 0.96F, 1.0F};
    /** Power falls by this share of the gap per tick: rises at once, falls over a few seconds. */
    private static final float POWER_EASE = 0.05F;
    /** Below this the unit counts as off. */
    private static final float RUNNING = 0.02F;
    /** Ticks between keeping the client's readout current. */
    private static final int READOUT_INTERVAL = 10;

    private final BlockEntity be;
    private final CompressorHost host;
    private final Drive drive;

    // --- Power ---
    private float power;
    private boolean syncedRunning;

    // --- Air (server only) ---
    private State state = State.OFF;
    private int bodyId;          // the room it pumps, as AirPockets knows it; 0 for none yet
    private int measureIn;       // ticks until it looks for a room again, having none
    private boolean migrate;     // saved holding a sealed room before rooms were air bodies: it starts full
    private AirPocketMeasure.Measure last; // what it last found in front of its outlets
    private double carry;        // the part of a block of air owed from earlier ticks
    private double pumped;       // blocks/s it has been pumping, about a second's average
    private List<AirFill.Seed> seeds = List.of(); // where its air comes out: the outlet, or duct ends
    // The intakes feeding the unit, and the ducts between them and its back; looked up again every
    // FAST_RECHECK ticks.
    private java.util.Map<BlockPos, Integer> intakes; // each with the ducts between it and the unit
    private Set<BlockPos> intakeDucts = Set.of();
    private final List<BlockPos> liveMouths = new ArrayList<>(); // mouths of the intakes giving clean air
    // The intakes giving clean air, with what each supplies (blocks/s) and whether through a filter.
    private record Live(BlockPos pos, double flow, boolean filtered) {}
    private final List<Live> live = new ArrayList<>();
    private double supplyFlow; // blocks/s, all the live intakes together
    private boolean stopped;     // a redstone signal into the unit
    private int filterSignal;    // the comparator reading, see updateSignal

    // --- Client ---
    private float fanAngle;
    private float lastFanAngle;
    // What the goggles read, mirrored from the server (see writeClient).
    private int shownState;
    private int shownVolume;     // the room's size, blocks
    private int shownHeld;       // blocks of it the air fills
    private double shownFlow;    // blocks/s the intakes supply
    private int shownNeed;       // blocks/s it could pump at full power
    private double shownPumped;  // blocks/s it is pumping
    private double shownLoss;    // blocks/s the room is losing
    private int shownIntakes;
    private int shownFilters;    // of them, how many have a filter
    private int shownPolluted;   // their filters' average pollution, percent
    private int shownClogged;    // and how many are clogged

    public AirCompressorCore(BlockEntity be, CompressorHost host, Drive drive) {
        this.be = be;
        this.host = host;
        this.drive = drive;
    }

    /** The block entity this core lives in. */
    public BlockEntity blockEntity() {
        return be;
    }

    private Level level() {
        return be.getLevel();
    }

    private BlockPos pos() {
        return be.getBlockPos();
    }

    public Direction facing() {
        return be.getBlockState().getValue(BlockStateProperties.FACING);
    }

    /** The two directions spanning the plane of a compressor's face, positive along their axes. */
    public static Direction[] plane(Direction facing) {
        return switch (facing.getAxis()) {
            case X -> new Direction[] {Direction.SOUTH, Direction.UP};
            case Y -> new Direction[] {Direction.EAST, Direction.SOUTH};
            case Z -> new Direction[] {Direction.EAST, Direction.UP};
        };
    }

    /** Every compressor is a unit of its own. */
    public boolean isController() {
        return true;
    }

    /** A compressor is one block. */
    public int size() {
        return 1;
    }

    /** This compressor. */
    public AirCompressorCore controller() {
        return this;
    }

    /** This compressor: its room is its body's, and it reads it for itself. */
    public AirCompressorCore holder() {
        return this;
    }

    /** This compressor's own position: the block that blows. */
    public List<BlockPos> members() {
        return List.of(pos());
    }

    // ================================================================================================
    // Server tick
    // ================================================================================================

    /** Run from the host's server tick. */
    public void serverTick() {
        assert level() instanceof ServerLevel : "server tick off the server";
        assert host != null : "core without its block entity";
        ServerLevel level = (ServerLevel) level();
        Direction facing = facing();
        List<BlockPos> members = members();
        long t = level.getGameTime();
        boolean slow = t % FAST_RECHECK == Math.floorMod(pos().asLong(), FAST_RECHECK);

        // A redstone signal stops it: it spends nothing and draws no air. Its room keeps its air.
        boolean wasStopped = stopped;
        stopped = level.hasNeighborSignal(pos());
        if (stopped != wasStopped) {
            host.syncToClient(); // the fan, and a kinetic one's load
        }
        updatePower(members);
        if (intakes == null || slow) {
            findIntakes(level, members, facing);
        }
        State supply = supply(level);
        updateSignal(level);
        if (seeds.isEmpty() || slow) {
            List<AirFill.Seed> now = computeSeeds(level, members, facing, new HashSet<>());
            if (!now.equals(seeds)) {
                seeds = now;
                bodyId = 0; // the air comes out somewhere else: look again
                measureIn = 0;
            }
        }

        boolean canPump = contributes() && supply == State.PRESSURIZING;
        AirBody body = currentBody(level, t, canPump);
        bodyId = body == null ? 0 : body.id();
        if (body != null && canPump && intakesInside(body)) {
            canPump = false; // breathing its own room's air back in: nothing clean comes in
            supply = State.NO_INTAKE;
        }

        double took = canPump && body != null ? pump(level, body) : 0.0;
        if (!canPump) {
            carry = 0.0;
        }
        pumped += (took * 20.0 - pumped) * 0.1;

        setState(stateOf(body, supply));
        emit(level, body, took);
        // Keep the goggles' readout current: the room and the drive change all the time.
        if (t % READOUT_INTERVAL == Math.floorMod(pos().asLong(), READOUT_INTERVAL)) {
            host.syncToClient();
        }
    }

    // The room its air goes into: the one it last found, rechecked now and then (a door may have shut
    // between them), or measured afresh from its seeds when it has none.
    private AirBody currentBody(ServerLevel level, long t, boolean canPump) {
        assert level != null : "body without a level";
        assert bodyId >= 0 : "body id " + bodyId;
        AirBody body = bodyId == 0 ? null : AirPockets.byId(level, bodyId);
        if (body != null && t % RECHECK_INTERVAL == Math.floorMod(pos().asLong(), RECHECK_INTERVAL)) {
            body = null;
            measureIn = 0;
        }
        if (body == null && !seeds.isEmpty() && --measureIn <= 0) {
            last = AirPocketMeasure.measure(level, seeds, canPump || migrate, migrate);
            measureIn = last.result() == AirFill.Result.UNLOADED ? 10 : FAST_RECHECK;
            if (last.result() != AirFill.Result.UNLOADED) {
                migrate = false;
            }
            body = last.body();
        }
        return body;
    }

    // Pump this tick's air into `body`: as fast as the unit pushes or its intakes supply, whichever is
    // less, as far as the drive pays for, and no more than the room takes. The air drawn comes in through
    // the intakes by their share of the flow; through a filter, it wears it.
    private double pump(ServerLevel level, AirBody body) {
        double room = AirPocketPressure.headroom(level, body);
        if (room <= 0.0) {
            carry = 0.0;
            return 0.0;
        }
        double perTick = Math.min(AirConfig.COMPRESSOR_FILL_RATE.getAsInt() * power, supplyFlow) / 20.0;
        carry = Math.min(carry + perTick, perTick + 1.0);
        int want = (int) Math.min(carry, Math.ceil(room));
        if (want <= 0) {
            return 0.0;
        }
        int paid = unitDrive(members()).filter(want);
        if (paid <= 0) {
            return 0.0;
        }
        carry -= paid;
        double took = AirPocketPressure.pump(level, body, paid);
        if (supplyFlow > 0.0) {
            for (Live in : live) {
                if (in.filtered()) {
                    AirCompressorIntakeBlock.wear(level, in.pos(), took * in.flow() / supplyFlow);
                }
            }
        }
        return took;
    }

    // What to say about the unit: a hole first, then why it cannot pump, then the room.
    private State stateOf(AirBody body, State supply) {
        if (body != null && body.leaking()) {
            return State.LEAK;
        }
        if (stopped) {
            return State.STOPPED;
        }
        if (!contributes()) {
            return State.OFF;
        }
        if (supply == null) {
            return state; // an intake's mouth is in a chunk not loaded yet: wait for it
        }
        if (supply != State.PRESSURIZING) {
            return supply;
        }
        if (body != null) {
            return AirPocketPressure.headroom(level(), body) > 0.5 ? State.PRESSURIZING : State.SEALED;
        }
        if (last == null) {
            return state;
        }
        return switch (last.result()) {
            case BLOCKED -> State.BLOCKED;
            case OVERSIZE -> State.OVERSIZE;
            case LEAK -> last.vented() ? State.VENTED : State.LEAK;
            case PARTIAL -> last.capped() ? State.OVERSIZE : State.SEALED; // a bell open to the clean air holds too
            case SEALED -> last.vented() && last.body() == null ? State.VENTED : State.SEALED; // all over the surface: clean already
            case UNLOADED -> state;
        };
    }

    // Whether this unit pumps: running, and not stopped by redstone.
    private boolean contributes() {
        return !stopped && power >= RUNNING;
    }

    // Where this unit's air comes out: out of each outlet face -- or, where an air duct is set on it, out
    // of the duct network's open ends instead (AirDuctBlock.ends), the ducts walked going to `ducts`.
    private List<AirFill.Seed> computeSeeds(Level level, List<BlockPos> members, Direction facing, Set<BlockPos> ducts) {
        assert level != null && members != null && facing != null : "seeds without a unit";
        assert ducts != null : "seeds without a walked set";
        List<AirFill.Seed> seeds = new ArrayList<>(members.size());
        for (BlockPos m : members) {
            BlockPos out = m.relative(facing);
            List<AirFill.Seed> ends = AirDuctBlock.ends(level, out, facing, ducts);
            if (ends.isEmpty() && !(level.getBlockState(out).getBlock() instanceof AirDuctBlock)) {
                seeds.add(new AirFill.Seed(out, facing));
            } else {
                seeds.addAll(ends); // a duct with no open end (all capped) lets nothing out
            }
        }
        return seeds;
    }

    // Whether every clean intake draws from inside the room it pumps: the unit would breathe its own air
    // back in. One intake drawing from outside is enough.
    private boolean intakesInside(AirBody body) {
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

    // The comparator reading: the average pollution of the unit's intake filters, 0 (clean or none) to 15
    // (every one clogged). Comparators are told when it changes.
    private void updateSignal(Level level) {
        int signal = (int) Math.ceil(averagePollution(level) * 15);
        if (signal == 15 && !allClogged(level)) {
            signal = 14; // 15 means every filter is clogged
        }
        if (signal != filterSignal) {
            filterSignal = signal;
            level.updateNeighbourForOutputSignal(pos(), level.getBlockState(pos()).getBlock());
        }
    }

    // The unit's intakes.
    private List<BlockPos> roomIntakes() {
        return intakes == null ? List.of() : new ArrayList<>(intakes.keySet());
    }

    // The average pollution, 0..1, of the filters fitted to the intakes; 0 with none fitted.
    private double averagePollution(Level level) {
        assert level != null : "pollution without a level";
        assert intakes == null || intakes.size() < 4096 : "intake count " + intakes.size();
        double sum = 0.0;
        int n = 0;
        for (BlockPos in : roomIntakes()) {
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
    private boolean allClogged(Level level) {
        int n = 0;
        for (BlockPos in : roomIntakes()) {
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

    // --- Readings, server side, for Create's Display Link (com.fogged.create.AirCompressorDisplaySources) ---

    /** What the unit's air is doing. */
    /** Debug: the cells its air takes to the hole, the last two the last inside and first outside. */
    public long[] debugLeakPath() {
        AirBody body = body();
        return body != null ? body.leakPath() : last != null ? last.leakPath() : new long[0];
    }

    /** Debug: what its last measure found. */
    public String debugLast() {
        return last == null ? "none" : last.result() + " vented " + last.vented() + " capped " + last.capped();
    }

    public State state() {
        return state;
    }

    /** Blocks of air per second its intakes supply now. */
    public double supplyFlow() {
        return supplyFlow;
    }

    /** The average pollution of the filters fitted to its intakes, 0..1; 0 with none fitted. */
    public double filterPollution() {
        return level() == null ? 0.0 : averagePollution(level());
    }

    /** How many of its intake filters are clogged. */
    public int cloggedFilters() {
        assert host != null : "core without its block entity";
        assert intakes == null || intakes.size() < 4096 : "intake count " + intakes.size();
        Level level = level();
        int n = 0;
        if (level != null) {
            for (BlockPos in : roomIntakes()) {
                BlockState s = level.getBlockState(in);
                if (s.getBlock() instanceof AirCompressorIntakeBlock && s.getValue(AirCompressorIntakeBlock.FILTERED)
                        && s.getValue(AirCompressorIntakeBlock.POLLUTION) >= AirCompressorIntakeBlock.CLOGGED) {
                    n++;
                }
            }
        }
        return n;
    }

    /** What a comparator reads from this block: its intake filters' average pollution, 0..15. */
    public int comparatorSignal() {
        return filterSignal;
    }

    /** Whether a redstone signal has the unit stopped. */
    public boolean stopped() {
        Level level = level();
        return level != null && level.isClientSide ? State.of(shownState) == State.STOPPED : stopped;
    }

    // The room it pumps, server side; null for none.
    private AirBody body() {
        Level level = level();
        return level == null || level.isClientSide || bodyId == 0 ? null : AirPockets.byId(level, bodyId);
    }

    /** Blocks of its room the air fills now. */
    public int heldBlocks() {
        AirBody b = body();
        return b == null ? 0 : (int) Math.round(b.airVolume());
    }

    /** How big its room is, in blocks. */
    public int roomVolume() {
        AirBody b = body();
        return b == null ? 0 : b.cells().size();
    }

    /** Whether it is pumping right now. */
    public boolean pressurizing() {
        return state == State.PRESSURIZING;
    }

    // The drive that pays for the unit: a shaft set into any of its blocks, or else its own.
    private Drive unitDrive(List<BlockPos> members) {
        return drive;
    }

    private void updatePower(List<BlockPos> members) {
        // Up at once, down slowly: one starved for a moment (a supply a little short of the draw, a shaft
        // network still loading) rides it out. Stopped by redstone, it asks nothing of its drive.
        float raw = stopped ? 0.0F : Mth.clamp(unitDrive(members).power(members), 0.0F, 1.0F);
        power = raw >= power ? raw : power + (raw - power) * POWER_EASE;
        boolean running = power >= RUNNING;
        if (running != syncedRunning) {
            syncedRunning = running;
            host.syncToClient(); // the client only needs on or off, for the fan
        }
    }

    private void setState(State next) {
        if (state != next) {
            state = next;
            be.setChanged();
        }
    }

    // ================================================================================================
    // Specks
    // ================================================================================================

    private static ParticleOptions speck() {
        return ColorParticleOption.create(ModParticles.AIR.get(), AIR_TINT[0], AIR_TINT[1], AIR_TINT[2]);
    }

    private void emit(ServerLevel level, AirBody body, double took) {
        RandomSource rand = level.random;
        if (seeds.isEmpty()) {
            return;
        }
        switch (state) {
            case PRESSURIZING -> {
                // Air pouring out of the outlets, as much as is going in.
                for (int k = Math.min(4, (int) Math.ceil(took)); k > 0; k--) {
                    seedSpeck(level, seeds.get(rand.nextInt(seeds.size())), 0.12, rand);
                }
            }
            case SEALED -> {
                // A breath out of an outlet now and then: it is running, and the room is full.
                if (rand.nextInt(10) == 0) {
                    seedSpeck(level, seeds.get(rand.nextInt(seeds.size())), 0.05, rand);
                }
            }
            case LEAK -> {
                long[] path = body != null ? body.leakPath() : last != null ? last.leakPath() : new long[0];
                if (path.length < 2 || level.getGameTime() % 2 != 0) {
                    return;
                }
                // Specks streaming down the path the air takes to the hole...
                for (int k = 0; k < 3; k++) {
                    int i = rand.nextInt(path.length - 1);
                    flowSpeck(level, path[i], path[i + 1], 0.12);
                }
                // ...and spraying out of it.
                int end = path.length - 1;
                flowSpeck(level, path[end - 1], path[end], 0.25);
            }
            case OVERSIZE, VENTED -> {
                // Sputtering: the air goes out and never comes back up to pressure.
                if (rand.nextInt(6) == 0) {
                    seedSpeck(level, seeds.get(rand.nextInt(seeds.size())), 0.15, rand);
                }
            }
            default -> {
            }
        }
    }

    // The intakes feeding the unit: one set right behind a member, feeding it, or one feeding a duct
    // network that runs from a member's back.
    private void findIntakes(Level level, List<BlockPos> members, Direction facing) {
        assert level != null && members != null && facing != null : "intakes without a unit";
        assert !members.isEmpty() : "a unit of no blocks";
        java.util.Map<BlockPos, Integer> found = new java.util.LinkedHashMap<>();
        Set<BlockPos> ducts = new HashSet<>();
        for (BlockPos m : members) {
            BlockPos back = m.relative(facing.getOpposite());
            BlockState there = level.getBlockState(back);
            if (there.getBlock() instanceof AirCompressorIntakeBlock
                    && there.getValue(AirCompressorIntakeBlock.FACING) == facing) {
                found.merge(back.immutable(), 0, Math::min);
            } else {
                java.util.Map<BlockPos, Integer> reached = AirDuctBlock.intakes(level, back, facing.getOpposite(), ducts);
                for (java.util.Map.Entry<BlockPos, Integer> e : reached.entrySet()) {
                    Integer had = found.get(e.getKey());
                    found.put(e.getKey(), had == null ? e.getValue() : Math.min(had, e.getValue()));
                }
            }
        }
        intakes = found;
        intakeDucts = ducts;
    }

    // What the intakes give, as the state the unit settles in without it: PRESSURIZING when at least
    // one draws clean air (and liveMouths says where), UNFILTERED when the only open ones draw murk,
    // NO_INTAKE when there is none or every one is stopped up. Null when an intake's mouth is not
    // loaded yet and nothing else is drawing.
    private State supply(Level level) {
        liveMouths.clear();
        live.clear();
        supplyFlow = 0.0;
        boolean unknown = false;
        boolean murk = false;
        boolean clogged = false;
        boolean gone = false;
        for (java.util.Map.Entry<BlockPos, Integer> entry : intakes.entrySet()) {
            BlockPos in = entry.getKey();
            BlockState s = level.getBlockState(in);
            if (!(s.getBlock() instanceof AirCompressorIntakeBlock)) {
                gone = true;
                continue;
            }
            AirCompressorIntakeBlock.Supply supply = AirCompressorIntakeBlock.supply(level, in, s);
            if (level.getBlockEntity(in) instanceof AirCompressorIntakeBlockEntity ib) {
                ib.feeding(level.getGameTime(), contributes() && supply.clean()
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
            // Broken or replaced: drop it now; the next look (a re-check, or soon) finds any new one.
            intakes = new java.util.LinkedHashMap<>(intakes);
            java.util.Iterator<BlockPos> it = intakes.keySet().iterator();
            while (it.hasNext()) {
                net.minecraft.world.level.block.Block block = level.getBlockState(it.next()).getBlock();
                if (!(block instanceof AirCompressorIntakeBlock)) {
                    it.remove();
                }
            }
        }
        if (!liveMouths.isEmpty()) {
            return State.PRESSURIZING;
        }
        if (unknown) {
            return null;
        }
        return clogged ? State.CLOGGED : murk ? State.UNFILTERED : State.NO_INTAKE;
    }

    // A speck in from -> to, starting somewhere in the `from` cell and drifting toward `to`.
    private static void flowSpeck(ServerLevel level, long from, long to, double speed) {
        assert level != null && speed >= 0.0 : "speck without a level, speed " + speed;
        if (from == Long.MIN_VALUE) {
            return;
        }
        RandomSource rand = level.random;
        double fx = BlockPos.getX(from) + 0.2 + rand.nextDouble() * 0.6;
        double fy = BlockPos.getY(from) + 0.2 + rand.nextDouble() * 0.6;
        double fz = BlockPos.getZ(from) + 0.2 + rand.nextDouble() * 0.6;
        Vec3 dir = new Vec3(BlockPos.getX(to) - BlockPos.getX(from), BlockPos.getY(to) - BlockPos.getY(from),
                BlockPos.getZ(to) - BlockPos.getZ(from));
        if (dir.lengthSqr() < 1.0E-6) {
            dir = new Vec3(rand.nextGaussian(), rand.nextGaussian(), rand.nextGaussian());
        }
        dir = dir.normalize().scale(speed);
        // count 0: the offset is the velocity, so the speck moves exactly along the flow.
        level.sendParticles(speck(), fx, fy, fz, 0, dir.x, dir.y, dir.z, 1.0);
    }

    // A speck out of the face the air comes in through: the outlet, or a duct's open end.
    private static void seedSpeck(ServerLevel level, AirFill.Seed seed, double speed, RandomSource rand) {
        Direction facing = seed.into();
        BlockPos member = seed.pos().relative(facing.getOpposite());
        Vec3 face = Vec3.atCenterOf(member).add(Vec3.atLowerCornerOf(facing.getNormal()).scale(0.55));
        double x = face.x + (rand.nextDouble() - 0.5) * 0.7 * (facing.getAxis() == Direction.Axis.X ? 0 : 1);
        double y = face.y + (rand.nextDouble() - 0.5) * 0.7 * (facing.getAxis() == Direction.Axis.Y ? 0 : 1);
        double z = face.z + (rand.nextDouble() - 0.5) * 0.7 * (facing.getAxis() == Direction.Axis.Z ? 0 : 1);
        level.sendParticles(speck(), x, y, z, 0,
                facing.getStepX() * speed, facing.getStepY() * speed, facing.getStepZ() * speed, 1.0);
    }

    // ================================================================================================
    // Client: the fan
    // ================================================================================================

    /** Run from the host's client tick. */
    public void clientTick() {
        lastFanAngle = fanAngle;
        fanAngle = (fanAngle + 24.0F * power) % 360.0F;
        if (fanAngle < lastFanAngle) {
            lastFanAngle -= 360.0F;
        }
    }

    /** Whether the unit has power: the renderer spins its fan faces while it does. */
    public boolean running() {
        return power >= RUNNING;
    }

    /** The fan's angle in degrees at this frame. */
    public float fanAngle(float partialTick) {
        return Mth.lerp(partialTick, lastFanAngle, fanAngle);
    }

    // ================================================================================================
    // Save / sync / lifecycle -- the host forwards these
    // ================================================================================================

    /** Write what the client needs: whether it runs, and what the goggles read. */
    public void writeClient(CompoundTag tag) {
        assert tag != null : "write into nothing";
        assert power >= 0.0F : "negative power";
        tag.putFloat("Power", power);
        tag.putInt("State", state.ordinal());
        AirBody b = body();
        tag.putInt("Volume", b == null ? 0 : b.cells().size());
        tag.putInt("Held", b == null ? 0 : (int) Math.round(b.airVolume()));
        tag.putDouble("Flow", supplyFlow);
        tag.putInt("Need", AirConfig.COMPRESSOR_FILL_RATE.getAsInt());
        tag.putDouble("Pumped", pumped);
        tag.putDouble("Loss", b != null && level() != null ? AirPocketPressure.leakRate(level(), b) : 0.0);
        Level level = level();
        if (level != null) {
            List<BlockPos> roomIntakes = roomIntakes();
            int fitted = 0;
            for (BlockPos in : roomIntakes) {
                BlockState st = level.getBlockState(in);
                if (st.getBlock() instanceof AirCompressorIntakeBlock && st.getValue(AirCompressorIntakeBlock.FILTERED)) {
                    fitted++;
                }
            }
            tag.putInt("Intakes", roomIntakes.size());
            tag.putInt("Filters", fitted);
            tag.putInt("Polluted", (int) Math.round(averagePollution(level) * 100));
            tag.putInt("Clogged", cloggedFilters());
        }
    }

    /** Read what {@link #writeClient} wrote. */
    public void readClient(CompoundTag tag) {
        assert tag != null : "read from nothing";
        assert host != null : "core without its block entity";
        power = tag.getFloat("Power");
        shownState = tag.getInt("State");
        shownVolume = tag.getInt("Volume");
        shownHeld = tag.getInt("Held");
        shownFlow = tag.getDouble("Flow");
        shownNeed = tag.getInt("Need");
        shownPumped = tag.getDouble("Pumped");
        shownLoss = tag.getDouble("Loss");
        shownIntakes = tag.getInt("Intakes");
        shownFilters = tag.getInt("Filters");
        shownPolluted = tag.getInt("Polluted");
        shownClogged = tag.getInt("Clogged");
    }

    /**
     * The goggles' lines for this unit, read from its mirror: what its air is doing, its room and how
     * full it is, what comes in, the filters. Client side.
     */
    public void goggleLines(List<net.minecraft.network.chat.Component> tooltip) {
        assert tooltip != null : "goggles without a tooltip";
        assert state != null : "core with no state";
        net.minecraft.ChatFormatting aqua = net.minecraft.ChatFormatting.AQUA;
        net.minecraft.ChatFormatting gold = net.minecraft.ChatFormatting.GOLD;
        net.minecraft.ChatFormatting red = net.minecraft.ChatFormatting.RED;
        // First in the tooltip, the header sits beside the goggles' icon: leave room for it.
        tooltip.add(net.minecraft.network.chat.Component.literal(tooltip.isEmpty() ? "    " : "")
                .append(net.minecraft.network.chat.Component.translatable("fogged.goggles.compressor"))
                .withStyle(net.minecraft.ChatFormatting.WHITE));
        State shown = State.of(shownState);
        net.minecraft.network.chat.MutableComponent status = net.minecraft.network.chat.Component.literal(" ")
                .append(net.minecraft.network.chat.Component.translatable(
                        "fogged.goggles.state." + shown.name().toLowerCase(java.util.Locale.ROOT)))
                .withStyle(shown == State.SEALED ? net.minecraft.ChatFormatting.GREEN
                        : shown == State.PRESSURIZING ? net.minecraft.ChatFormatting.YELLOW : red);
        if (shownLoss > 0.0 && shownHeld > 0) {
            status.append(net.minecraft.network.chat.Component.translatable("fogged.goggles.losing_rate",
                    amount(shownLoss)).withStyle(gold));
        }
        pair(tooltip, "fogged.goggles.status", status);
        if (shownVolume > 0) {
            // The room, and how much of it the air fills: squeezed by the murk, leaking, or filling up.
            pair(tooltip, "fogged.goggles.room", net.minecraft.network.chat.Component.translatable(
                    "fogged.goggles.room_size", amount(shownVolume)).withStyle(aqua));
            int percent = shownHeld >= shownVolume ? 100 : Math.min(99, shownHeld * 100 / shownVolume);
            net.minecraft.network.chat.MutableComponent air = net.minecraft.network.chat.Component.translatable(
                    "fogged.goggles.air_value", percent).withStyle(percent >= 100 ? aqua : gold);
            if (shownPumped >= 0.05) {
                air.append(net.minecraft.network.chat.Component.translatable("fogged.goggles.filling_rate",
                        amount(shownPumped)).withStyle(aqua));
            }
            pair(tooltip, "fogged.goggles.air", air);
        }
        // Air coming in: just the rate, with what is missing only when the intakes fall short.
        boolean noIntake = shownIntakes == 0;
        boolean short_ = !noIntake && shownFlow + 0.5 < shownNeed;
        pair(tooltip, "fogged.goggles.air_in", (noIntake
                ? net.minecraft.network.chat.Component.translatable("fogged.goggles.air_in_none")
                : short_
                        ? net.minecraft.network.chat.Component.translatable("fogged.goggles.air_in_short",
                                amount(shownFlow), amount(shownNeed))
                        : net.minecraft.network.chat.Component.translatable("fogged.goggles.air_in_ok",
                                amount(shownFlow)))
                .withStyle(noIntake ? red : short_ ? gold : aqua));
        if (shownFilters > 0) {
            pair(tooltip, "fogged.goggles.filters", net.minecraft.network.chat.Component.translatable(
                    "fogged.goggles.filters_value", shownPolluted, shownClogged)
                    .withStyle(shownClogged > 0 ? red : shownPolluted >= 75 ? gold : aqua));
        }
        // What the unit is spending, from whatever drives it.
        for (net.minecraft.network.chat.Component spend : unitDrive(members()).readout()) {
            tooltip.add(line(spend));
        }
    }

    /** Whether it is pumping, client side. */
    public boolean shownPressurizing() {
        return State.of(shownState) == State.PRESSURIZING;
    }

    /** An amount the way Create Crafts & Additions writes energy: 950, 1.2k, 3.4M, 5.6G. */
    public static String amount(double value) {
        if (value >= 1.0E9) {
            return Math.round(value / 1.0E8) / 10.0 + "G";
        }
        if (value >= 1.0E6) {
            return Math.round(value / 1.0E5) / 10.0 + "M";
        }
        if (value >= 1000) {
            return Math.round(value / 100.0) / 10.0 + "k";
        }
        return Integer.toString((int) Math.round(value));
    }

    // A grey label, and its value on the line below, both indented under the header.
    private static void pair(List<net.minecraft.network.chat.Component> tooltip, String label,
            net.minecraft.network.chat.Component value) {
        tooltip.add(line(net.minecraft.network.chat.Component.translatable(label)
                .withStyle(net.minecraft.ChatFormatting.GRAY)));
        tooltip.add(line(value));
    }

    /** A goggle line indented under the header, as Create's own are. */
    public static net.minecraft.network.chat.Component line(net.minecraft.network.chat.Component text) {
        return net.minecraft.network.chat.Component.literal("    ").append(text);
    }

    /** Write everything that is saved with the world. */
    public void save(CompoundTag tag) {
        tag.putInt("Air", state.ordinal());
        tag.putFloat("Power", power);
        tag.putBoolean("Bodies", true); // its room is an air body, saved with the world's
    }

    /** Read what {@link #save} wrote, as the block entity loads. */
    public void load(CompoundTag tag) {
        state = State.of(tag.getInt("Air"));
        // Saved holding a sealed room before rooms were air bodies (fogged_airtight): that room comes
        // back full, the air never having left it.
        migrate = !tag.getBoolean("Bodies") && tag.getInt("Air") == State.SEALED.ordinal();
        power = Mth.clamp(tag.getFloat("Power"), 0.0F, 1.0F);
        syncedRunning = power >= RUNNING;
    }

    /** The block entity is in the level. */
    public void onLoad() {
    }

    /** The block entity is gone. Its room keeps its air: that is the room's, not the compressor's. */
    public void onRemoved() {
    }

    /** The block entity's chunk is unloading. */
    public void onChunkUnloaded() {
    }
}
