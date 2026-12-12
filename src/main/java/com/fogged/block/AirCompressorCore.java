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
import com.fogged.AirConfig;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

/**
 * Everything an air compressor does, whichever {@link CompressorHost} drives it: it adds air to the room
 * its outlet opens into ({@link AirPockets}), never takes any away, and pays per block through its host's
 * {@link CompressorDrive}. It draws through its intakes, needing a filter on one that draws from the murk.
 */
public final class AirCompressorCore {



    /** Intakes, outlets and an outlet with no room are looked at again this often. */
    private static final int FAST_RECHECK = 20;
    /** And whether the outlets still open into the same room, this often. */
    private static final int RECHECK_INTERVAL = 100;
    /** Power falls by this share of the gap per tick: rises at once, falls over a few seconds. */
    private static final float POWER_EASE = 0.05F;
    /** Below this the unit counts as off. */
    private static final float RUNNING = 0.02F;
    /** Ticks between keeping the client's readout current. */
    private static final int READOUT_INTERVAL = 10;

    private final BlockEntity be;
    private final CompressorHost host;
    private final CompressorDrive drive;

    // --- Power ---
    private float power;
    private boolean syncedRunning;

    // --- Air (server only) ---
    private CompressorState state = CompressorState.OFF;
    private int bodyId;          // the room it pumps, as AirPockets knows it; 0 for none yet
    private int measureIn;       // ticks until it looks for a room again, having none
    private boolean migrate;     // saved holding a sealed room before rooms were air bodies: it starts full
    private AirPocketMeasure.Measure last; // what it last found in front of its outlets
    private double carry;        // the part of a block of air owed from earlier ticks
    private double pumped;       // blocks/s it has been pumping, about a second's average
    private List<AirFill.Seed> seeds = List.of(); // where its air comes out: the outlet, or duct ends
    private final CompressorIntakes intakes = new CompressorIntakes();
    private boolean stopped;     // a redstone signal into the unit
    private int filterSignal;    // the comparator reading, see updateSignal

    // --- Client ---
    private float fanAngle;
    private float lastFanAngle;
    private final CompressorReadout readout = new CompressorReadout();

    public AirCompressorCore(BlockEntity be, CompressorHost host, CompressorDrive drive) {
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
        if (intakes.unknown() || slow) {
            intakes.find(level, members, facing);
        }
        CompressorState supply = intakes.supply(level, contributes());
        updateSignal(level);
        if (seeds.isEmpty() || slow) {
            List<AirFill.Seed> now = computeSeeds(level, members, facing, new HashSet<>());
            if (!now.equals(seeds)) {
                seeds = now;
                bodyId = 0; // the air comes out somewhere else: look again
                measureIn = 0;
            }
        }

        boolean canPump = contributes() && supply == CompressorState.PRESSURIZING;
        AirBody body = currentBody(level, t, canPump);
        bodyId = body == null ? 0 : body.id();
        if (body != null && canPump && intakes.inside(body)) {
            canPump = false; // breathing its own room's air back in: nothing clean comes in
            supply = CompressorState.NO_INTAKE;
        }

        double took = canPump && body != null ? pump(level, body) : 0.0;
        if (!canPump) {
            carry = 0.0;
        }
        pumped += (took * 20.0 - pumped) * 0.1;

        setState(stateOf(body, supply));
        CompressorSpecks.emit(level, state, seeds, leakPath(body), took);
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
        double perTick = Math.min(AirConfig.COMPRESSOR_FILL_RATE.getAsInt() * power, intakes.flow()) / 20.0;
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
        intakes.wear(level, took);
        return took;
    }

    // What to say about the unit: a hole first, then why it cannot pump, then the room.
    private CompressorState stateOf(AirBody body, CompressorState supply) {
        if (body != null && body.leaking()) {
            return CompressorState.LEAK;
        }
        if (stopped) {
            return CompressorState.STOPPED;
        }
        if (!contributes()) {
            return CompressorState.OFF;
        }
        if (supply == null) {
            return state; // an intake's mouth is in a chunk not loaded yet: wait for it
        }
        if (supply != CompressorState.PRESSURIZING) {
            return supply;
        }
        if (body != null) {
            return AirPocketPressure.headroom(level(), body) > 0.5 ? CompressorState.PRESSURIZING : CompressorState.SEALED;
        }
        if (last == null) {
            return state;
        }
        return switch (last.result()) {
            case BLOCKED -> CompressorState.BLOCKED;
            case OVERSIZE -> CompressorState.OVERSIZE;
            case LEAK -> last.vented() ? CompressorState.VENTED : CompressorState.LEAK;
            case PARTIAL -> last.capped() ? CompressorState.OVERSIZE : CompressorState.SEALED; // a bell open to the clean air holds too
            case SEALED -> last.vented() && last.body() == null ? CompressorState.VENTED : CompressorState.SEALED; // all over the surface: clean already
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

    // The comparator reading: the average pollution of the unit's intake filters, 0 (clean or none) to 15
    // (every one clogged). Comparators are told when it changes.
    private void updateSignal(Level level) {
        int signal = (int) Math.ceil(intakes.averagePollution(level) * 15);
        if (signal == 15 && !intakes.allClogged(level)) {
            signal = 14; // 15 means every filter is clogged
        }
        if (signal != filterSignal) {
            filterSignal = signal;
            level.updateNeighbourForOutputSignal(pos(), level.getBlockState(pos()).getBlock());
        }
    }

    // --- Readings, server side, for Create's Display Link (com.fogged.create.AirCompressorDisplaySources) ---

    /** What the unit's air is doing. */
    /** Debug: the cells its air takes to the hole, the last two the last inside and first outside. */
    public long[] debugLeakPath() {
        return leakPath(body());
    }

    private static final long[] NO_PATH = new long[0];

    // The path its air takes to the hole: its room's, or what its last measure found.
    private long[] leakPath(AirBody body) {
        return body != null ? body.leakPath() : last != null ? last.leakPath() : NO_PATH;
    }

    /** Debug: what its last measure found. */
    public String debugLast() {
        return last == null ? "none" : last.result() + " vented " + last.vented() + " capped " + last.capped();
    }

    public CompressorState state() {
        return state;
    }

    /** Blocks of air per second its intakes supply now. */
    public double supplyFlow() {
        return intakes.flow();
    }

    /** The average pollution of the filters fitted to its intakes, 0..1; 0 with none fitted. */
    public double filterPollution() {
        return level() == null ? 0.0 : intakes.averagePollution(level());
    }

    /** How many of its intake filters are clogged. */
    public int cloggedFilters() {
        Level level = level();
        return level == null ? 0 : intakes.clogged(level);
    }

    /** What a comparator reads from this block: its intake filters' average pollution, 0..15. */
    public int comparatorSignal() {
        return filterSignal;
    }

    /** Whether a redstone signal has the unit stopped. */
    public boolean stopped() {
        Level level = level();
        return level != null && level.isClientSide ? readout.state() == CompressorState.STOPPED : stopped;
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
        return state == CompressorState.PRESSURIZING;
    }

    // The drive that pays for the unit: a shaft set into any of its blocks, or else its own.
    private CompressorDrive unitDrive(List<BlockPos> members) {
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

    private void setState(CompressorState next) {
        if (state != next) {
            state = next;
            be.setChanged();
        }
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
        tag.putInt("CompressorState", state.ordinal());
        AirBody b = body();
        tag.putInt("Volume", b == null ? 0 : b.cells().size());
        tag.putInt("Held", b == null ? 0 : (int) Math.round(b.airVolume()));
        tag.putDouble("Flow", intakes.flow());
        tag.putInt("Need", AirConfig.COMPRESSOR_FILL_RATE.getAsInt());
        tag.putDouble("Pumped", pumped);
        tag.putDouble("Loss", b != null && level() != null ? AirPocketPressure.leakRate(level(), b) : 0.0);
        Level level = level();
        if (level != null) {
            intakes.writeClient(tag, level);
        }
    }

    /** Read what {@link #writeClient} wrote. */
    public void readClient(CompoundTag tag) {
        assert tag != null : "read from nothing";
        assert host != null : "core without its block entity";
        power = tag.getFloat("Power");
        readout.read(tag);
    }

    /** The goggles' lines for this unit, read from its mirror. Client side. */
    public void goggleLines(List<net.minecraft.network.chat.Component> tooltip) {
        assert tooltip != null : "goggles without a tooltip";
        assert state != null : "core with no state";
        readout.goggleLines(tooltip, unitDrive(members()).readout());
    }

    /** Whether it is pumping, client side. */
    public boolean shownPressurizing() {
        return readout.state() == CompressorState.PRESSURIZING;
    }

    /** Write everything that is saved with the world. */
    public void save(CompoundTag tag) {
        tag.putInt("Air", state.ordinal());
        tag.putFloat("Power", power);
        tag.putBoolean("Bodies", true); // its room is an air body, saved with the world's
    }

    /** Read what {@link #save} wrote, as the block entity loads. */
    public void load(CompoundTag tag) {
        state = CompressorState.of(tag.getInt("Air"));
        // Saved holding a sealed room before rooms were air bodies (fogged_airtight): that room comes
        // back full, the air never having left it.
        migrate = !tag.getBoolean("Bodies") && tag.getInt("Air") == CompressorState.SEALED.ordinal();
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
