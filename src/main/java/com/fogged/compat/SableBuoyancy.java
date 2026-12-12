package com.fogged.compat;

import com.fogged.murk.RuleEntries;
import com.fogged.murk.MurkField;

import com.fogged.Config;
import com.fogged.Fogged;
import com.fogged.air.AirBody;
import com.fogged.air.AirPockets;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.regex.Pattern;

import dev.ryanhcode.sable.api.physics.force.ForceGroup;
import dev.ryanhcode.sable.api.physics.force.ForceGroups;
import dev.ryanhcode.sable.api.physics.force.QueuedForceGroup;
import dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle;
import dev.ryanhcode.sable.api.physics.mass.MassData;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.BoundingBox3dc;
import dev.ryanhcode.sable.companion.math.BoundingBox3ic;
import dev.ryanhcode.sable.companion.math.Pose3dc;
import dev.ryanhcode.sable.physics.config.block_properties.PhysicsBlockPropertyHelper;
import dev.ryanhcode.sable.physics.config.dimension_physics.DimensionPhysicsData;
import dev.ryanhcode.sable.platform.SableEventPlatform;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;

import org.joml.Vector3d;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredRegister;

/**
 * Floats Sable's sub-levels -- its ships and contraptions -- on the murk, as water would float them.
 * Second of the two classes allowed to name Sable types (see {@link SableCompatibility}); {@link Fogged}
 * only reaches it when Sable is actually loaded.
 *
 * <p>Plain Archimedes, per block: every FLOAT block under the visible surface (see
 * {@link Config#SABLE_FLOAT_BLOCKS}) is pushed back along the dimension's gravity by the weight of the
 * murk it displaces, at the block's own position, so a hull that lists gets a righting torque out of
 * the geometry rather than out of a special case. Everything else on board is weight and nothing more,
 * which is what makes where the floats are built matter. The submerged part is then dragged, linearly
 * and in its spin, which is what settles the bob.
 *
 * <p>Sable's force API is body-local: positions are the plot block coordinates the sub-level's blocks
 * actually live at (the same space as {@link MassData#getCenterOfMass()}), and forces are in the
 * body's own frame, so each world-space force is rotated back through the pose before it is queued.
 * Sable resets the queued groups every physics substep and applies them just after the pre-tick event,
 * so everything here is queued afresh each substep and scaled by that substep's own timestep.
 */
public final class SableBuoyancy {
    /** Float blocks of one hull measured against the murk at most; more are sampled evenly. */
    public static final int PROBES = 512;
    /** Share of a submerged hull's spin the murk takes per second. */
    public static final double SPIN_DRAG = 3.0;


    // Cells one hull rebuild may look at. A bigger hull is walked on a coarser lattice instead (see
    // build), so this bounds the rebuild rather than the size of ship that can float.
    private static final long MAX_SCAN_CELLS = 262_144L; // 64^3
    // A lattice this coarse holds a ship four thousand blocks a side within MAX_SCAN_CELLS; none is bigger.
    private static final int MAX_STRIDE = 64;

    // Hulls are re-measured this often even when the mass says nothing changed -- cheap insurance
    // against a shape change that happens to keep the mass (a block swapped for an equal one).
    private static final long REBUILD_TICKS = 100;

    private static final Map<SubLevel, Hull> HULLS = new WeakHashMap<>();

    // The surface each level's hulls were last floated against, so a step of the surface can be told
    // from the steady state.
    private static final Map<Level, Double> LAST_SURFACE = new WeakHashMap<>();

    // What the configured list resolved to, rebuilt when the list itself changes (it is replaced
    // wholesale on a reload). Globs are matched against the registry once, here, rather than per block,
    // so what is left at lookup time is a map hit and a walk over however many tags were listed.
    private static List<? extends String> cachedFloatList;
    private static Map<Block, List<Lift>> floatBlocks = Map.of();
    private static List<FloatTag> floatTags = List.of();

    /**
     * How hard the murk lifts one listed block: a flat strength, or -- with {@code byWeight} -- that
     * multiple of the block's own Sable mass, which is only known once there is a block to weigh.
     */
    private record Lift(double strength, boolean byWeight) {}

    /** One listed block tag and the lift it gives what it covers. */
    private record FloatTag(TagKey<Block> tag, Lift lift) {}

    private static void ensureFloatBlocks() {
        List<? extends String> raw = Config.SABLE_FLOAT_BLOCKS.get();
        if (raw == cachedFloatList) {
            return;
        }
        cachedFloatList = raw;
        Map<Pattern, List<Lift>> globs = new LinkedHashMap<>();
        List<FloatTag> tags = new ArrayList<>();
        for (String entry : raw) {
            RuleEntries.FloatBlock parsed = RuleEntries.parseFloatBlock(entry);
            if (parsed == null) {
                Fogged.LOGGER.warn("Fogged: ignoring malformed sableFloatBlocks entry \"{}\" -- expected "
                        + "\"block[=strength]\".", entry);
                continue;
            }
            Lift lift = new Lift(parsed.strength(), parsed.byWeight());
            if (parsed.id().startsWith("#")) {
                ResourceLocation key = ResourceLocation.tryParse(parsed.id().substring(1));
                if (key != null) {
                    tags.add(new FloatTag(TagKey.create(Registries.BLOCK, key), lift));
                }
            } else {
                globs.computeIfAbsent(RuleEntries.idGlob(parsed.id()), g -> new ArrayList<>()).add(lift);
            }
        }
        Map<Block, List<Lift>> blocks = new HashMap<>();
        if (!globs.isEmpty()) {
            for (Block block : BuiltInRegistries.BLOCK) {
                String id = BuiltInRegistries.BLOCK.getKey(block).toString();
                for (Map.Entry<Pattern, List<Lift>> glob : globs.entrySet()) {
                    if (glob.getKey().matcher(id).matches()) {
                        blocks.computeIfAbsent(block, b -> new ArrayList<>()).addAll(glob.getValue());
                    }
                }
            }
        }
        floatBlocks = Map.copyOf(blocks);
        floatTags = List.copyOf(tags);
        HULLS.clear(); // every measured hull was measured against the old list
    }

    // How hard the murk lifts this block, 0 for anything unlisted. Every entry that names it is worked
    // out and the strongest taken, so a tag can be given a baseline and one block inside it raised,
    // lowered or -- at 0 -- taken back out, without the order entries happen to be written in deciding
    // it. Settled here rather than at load because a weighed entry needs the block itself: Sable's mass
    // is the block's own, and a pack is free to have changed it.
    private static double floatStrength(Level level, BlockPos pos, BlockState state) {
        double best = 0.0;
        List<Lift> listed = floatBlocks.get(state.getBlock());
        if (listed != null) {
            for (Lift lift : listed) {
                best = Math.max(best, resolve(lift, level, pos, state));
            }
        }
        for (FloatTag tag : floatTags) {
            if (state.is(tag.tag())) {
                best = Math.max(best, resolve(tag.lift(), level, pos, state));
            }
        }
        return best;
    }

    private static double resolve(Lift lift, Level level, BlockPos pos, BlockState state) {
        if (!lift.byWeight()) {
            return lift.strength();
        }
        return lift.strength() * Math.max(0.0, PhysicsBlockPropertyHelper.getMass(level, pos, state));
    }

    // The murk's own entry in Sable's force registry, so its readout says where the force comes from:
    // under balloon_lift, which is where this used to file, a hull's buoyancy was listed as a balloon's.
    // Registered into Sable's registry with NeoForge's own DeferredRegister rather than through Veil's
    // provider, which this mod does not compile against.
    private static final DeferredRegister<ForceGroup> FORCE_GROUPS =
            DeferredRegister.create(ForceGroups.REGISTRY_KEY, Fogged.MODID);

    // The murk's own green, as the plane is drawn by default, so its arrows are told apart at a glance.
    private static final int MURK_COLOR = 0x406440;

    private static final DeferredHolder<ForceGroup, ForceGroup> FOG_BUOYANCY = FORCE_GROUPS.register(
            "fog_buoyancy", () -> new ForceGroup(
                    Component.translatable("force_group.fogged.fog_buoyancy"), null, MURK_COLOR, true));

    // Sable's own drag group: what this adds there IS drag, and reads correctly under that name. Looked
    // up in the registry rather than through ForceGroups' registry objects, which are Veil types this
    // mod does not compile against. Null if Sable ever renames it: the drag is then simply not grouped.
    private static final ResourceLocation DRAG_GROUP = ResourceLocation.fromNamespaceAndPath("sable", "drag");

    private SableBuoyancy() {}

    public static void register(IEventBus modEventBus) {
        FORCE_GROUPS.register(modEventBus);
        SableEventPlatform.INSTANCE.onPhysicsTick(SableBuoyancy::prePhysicsTick);
    }

    private static void prePhysicsTick(SubLevelPhysicsSystem system, double timeStep) {
        if (!Config.SABLE_BUOYANCY.get()) {
            return;
        }
        Level level = system.getLevel();
        if (!Config.dimensionEnabled(level)) {
            return;
        }
        SubLevelContainer container = SubLevelContainer.getContainer(level);
        if (container == null) {
            return;
        }
        ensureFloatBlocks();
        if (floatBlocks.isEmpty() && floatTags.isEmpty()) {
            return; // nothing is buoyant, so nothing to work out
        }
        double surfaceY = MurkField.openSurface(level);
        Double last = LAST_SURFACE.put(level, surfaceY);
        // Rapier sleeps a hull once it settles, and Sable only wakes one when a force group jumps past
        // its own threshold -- which a quarter-block step of the surface does not reliably do. Left
        // asleep, the hull hangs at the old surface, so every one the step reaches is woken by hand.
        double reach = last == null || last == surfaceY ? Double.NaN : Math.max(last, surfaceY);
        for (SubLevel sub : container.getAllSubLevels()) {
            if (sub instanceof ServerSubLevel server && !server.isRemoved()) {
                if (server.boundingBox().minY() < reach) {
                    system.getPipeline().wakeUp(server);
                }
                buoy(server, system, surfaceY, timeStep);
            }
        }
    }

    private static void buoy(ServerSubLevel sub, SubLevelPhysicsSystem system, double surfaceY, double timeStep) {
        BoundingBox3dc bounds = sub.boundingBox();
        if (bounds.minY() >= surfaceY) {
            return; // rides entirely above the surface: nothing is displacing murk
        }
        MassData mass = sub.getMassTracker();
        if (mass == null || mass.isInvalid() || mass.getMass() <= 0.0) {
            return;
        }
        RigidBodyHandle handle = system.getPhysicsHandle(sub);
        if (handle == null || !handle.isValid()) {
            return;
        }
        Hull hull = hull(sub, mass.getMass());
        if (hull == null) {
            return;
        }
        Pose3dc pose = sub.logicalPose();
        Vector3d gravity = DimensionPhysicsData.getGravity(sub.getLevel(), pose.position());
        double g = gravity.length();
        if (g <= 0.0) {
            return; // nothing to float against
        }
        Vector3d up = gravity.div(-g); // world-space up: the way the displaced murk pushes
        double density = Config.SABLE_MURK_DENSITY.get();
        // The debug force overlay keeps whatever vectors it is handed, so it gets copies; with the
        // overlay off nothing is retained and one pair of scratch vectors does for the whole hull.
        boolean tracking = sub.isTrackingIndividualQueuedForces();
        QueuedForceGroup lift = sub.getOrCreateQueuedForceGroup(FOG_BUOYANCY.get());
        Vector3d point = new Vector3d();
        Vector3d world = new Vector3d();
        Vector3d impulse = new Vector3d();
        net.minecraft.core.BlockPos.MutableBlockPos cell = new net.minecraft.core.BlockPos.MutableBlockPos();
        double displaced = 0.0;
        for (int i = 0; i < hull.size; i++) {
            point.set(hull.x[i] + 0.5, hull.y[i] + 0.5, hull.z[i] + 0.5);
            pose.transformPosition(point, world);
            double depth = murkDepth(sub, hull, i, world, cell);
            if (depth <= 0.0) {
                continue;
            }
            // Eased over the block straddling the surface, so a rising hull loses its lift smoothly.
            double share = Math.min(1.0, depth) * hull.lift[i];
            displaced += share;
            if (density <= 0.0) {
                continue;
            }
            impulse.set(up).mul(density * share * g * timeStep);
            pose.orientation().transformInverse(impulse);
            lift.applyAndRecordPointForce(tracking ? new Vector3d(point) : point,
                    tracking ? new Vector3d(impulse) : impulse);
        }

        double submerged = hull.liftTotal <= 0.0 ? 0.0 : displaced / hull.liftTotal;
        if (submerged > 0.0) {
            drag(sub, handle, pose, mass, submerged, timeStep);
        }
    }

    // How deep hull block i (at world) sits in murk, 0 or less where it displaces none: over the surface
    // or a well's floor, in a pumped room aboard, or with the ship in a sealed space of the world.
    private static double murkDepth(ServerSubLevel sub, Hull hull, int i, Vector3d world,
            net.minecraft.core.BlockPos.MutableBlockPos cell) {
        double depth = MurkField.surface(sub.getLevel(), world.x, world.z) - world.y;
        if (depth <= 0.0) {
            return 0.0;
        }
        if (AirPockets.keptFromMurk(sub.getLevel(), cell.set(hull.x[i], hull.y[i], hull.z[i]))) {
            return 0.0;
        }
        // keptFromMurk knows only the ship's own rooms, asked in its plot.
        if (AirPockets.worldBodyAt(sub.getLevel(), new net.minecraft.world.phys.Vec3(world.x, world.y, world.z)) != null) {
            return 0.0;
        }
        return depth;
    }

    // The murk's viscosity: bleed a share of the submerged hull's speed and spin per second. Capped at
    // taking all of it in one substep, so a large drag can never push the motion back the other way.
    private static void drag(ServerSubLevel sub, RigidBodyHandle handle, Pose3dc pose, MassData mass,
            double submerged, double timeStep) {
        double linear = Math.min(1.0, Config.SABLE_MURK_DRAG.get() * submerged * timeStep);
        double spin = Math.min(1.0, SPIN_DRAG * submerged * timeStep);
        if (linear <= 0.0 && spin <= 0.0) {
            return;
        }
        Vector3d velocity = handle.getLinearVelocity(new Vector3d());
        Vector3d spinning = handle.getAngularVelocity(new Vector3d());
        pose.orientation().transformInverse(velocity);
        pose.orientation().transformInverse(spinning);
        // Momentum, not velocity: the impulse that removes this share of the motion. The inertia tensor
        // is the body's own, which is why the spin has to be in the body's frame first.
        velocity.mul(-mass.getMass() * linear);
        mass.getInertiaTensor().transform(spinning).mul(-spin);
        QueuedForceGroup drag = group(sub, DRAG_GROUP);
        if (drag != null) {
            drag.getForceTotal().applyLinearAndAngularImpulse(velocity, spinning);
        }
    }

    /** The sub-level's queue for one of Sable's force groups, or null when Sable has no such group. */
    private static QueuedForceGroup group(ServerSubLevel sub, ResourceLocation id) {
        ForceGroup group = ForceGroups.REGISTRY.get(id);
        return group == null ? null : sub.getOrCreateQueuedForceGroup(group);
    }

    /** The hull's float blocks, remeasured when its mass moves or the cache goes stale. */
    private static Hull hull(ServerSubLevel sub, double mass) {
        Hull cached = HULLS.get(sub);
        long now = sub.getLevel().getGameTime();
        if (cached != null && now - cached.builtTick < REBUILD_TICKS
                && Math.abs(mass - cached.mass) <= 0.01 * cached.mass) {
            return cached.size == 0 ? null : cached;
        }
        Hull built = build(sub, mass, now);
        HULLS.put(sub, built);
        return built.size == 0 ? null : built;
    }

    // Walk the sub-level's own block bounds and keep every float block. A hull too big to
    // walk whole is walked on a lattice, and one with more blocks than the probe budget keeps every
    // k-th of them -- spread through the hull, not taken off its keel, or the lift would all be applied
    // low and the ship would float on its bottom layer. Each kept block keeps its own lift, scaled by
    // the blocks it stands in for, so how deep the ship floats does not change with the sampling and
    // where it floats still follows where the float blocks are.
    private static Hull build(ServerSubLevel sub, double mass, long tick) {
        BoundingBox3ic bounds = sub.getPlot().getBoundingBox();
        Level level = sub.getLevel();
        int width = bounds.maxX() - bounds.minX() + 1;
        int height = bounds.maxY() - bounds.minY() + 1;
        int length = bounds.maxZ() - bounds.minZ() + 1;
        if (width <= 0 || height <= 0 || length <= 0) {
            return new Hull(0, tick, mass);
        }
        int stride = 1;
        long cells = (long) width * height * length;
        for (; stride < MAX_STRIDE && cells / ((long) stride * stride * stride) > MAX_SCAN_CELLS; stride++) {
            // the coarsest lattice that keeps the scan within MAX_SCAN_CELLS
        }
        double latticeShare = (double) stride * stride * stride; // blocks each scanned cell stands in for
        // First pass: how many float blocks there are, and how much lift they carry between them.
        int found = 0;
        double liftTotal = 0.0;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = bounds.minY(); y <= bounds.maxY(); y += stride) {
            for (int x = bounds.minX(); x <= bounds.maxX(); x += stride) {
                for (int z = bounds.minZ(); z <= bounds.maxZ(); z += stride) {
                    double lift = liftVolume(level, pos.set(x, y, z));
                    if (lift > 0.0) {
                        found++;
                        liftTotal += lift * latticeShare;
                    }
                }
            }
        }
        if (found == 0) {
            return new Hull(0, tick, mass);
        }
        int keepEvery = (found + PROBES - 1) / PROBES;
        Hull hull = new Hull((found + keepEvery - 1) / keepEvery, tick, mass);
        hull.liftTotal = liftTotal;
        sample(level, bounds, stride, hull, keepEvery, latticeShare * (double) found / (double) hull.size);
        return hull;
    }

    // Every keepEvery-th float block into the hull, each with its own lift (so the hull sits as it is
    // built), scaled by `thinned` so the total stays the same however thinly it is sampled.
    private static void sample(Level level, BoundingBox3ic bounds, int stride, Hull hull, int keepEvery, double thinned) {
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        int seen = 0;
        int kept = 0;
        for (int y = bounds.minY(); y <= bounds.maxY() && kept < hull.size; y += stride) {
            for (int x = bounds.minX(); x <= bounds.maxX() && kept < hull.size; x += stride) {
                for (int z = bounds.minZ(); z <= bounds.maxZ() && kept < hull.size; z += stride) {
                    double lift = liftVolume(level, pos.set(x, y, z));
                    if (lift <= 0.0) {
                        continue;
                    }
                    if (seen++ % keepEvery != 0) {
                        continue;
                    }
                    hull.x[kept] = x;
                    hull.y[kept] = y;
                    hull.z[kept] = z;
                    hull.lift[kept] = lift * thinned;
                    kept++;
                }
            }
        }
    }

    /**
     * What the block at {@code pos} is worth to the lift: its Sable volume times its listed strength, so
     * one entry can float harder than another. 0 for everything unlisted -- air, and the rest of the
     * ship, which is weight without lift.
     */
    private static double liftVolume(Level level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        double strength = floatStrength(level, pos, state);
        return strength <= 0.0 ? 0.0 : strength * Math.max(0.0, PhysicsBlockPropertyHelper.getVolume(state));
    }

    // One hull's float blocks, in the sub-level's own plot coordinates, with the lift each one carries
    // (its displaced volume times its listed strength). Cheap to walk every substep; rebuilt only when
    // the sub-level changes.
    /**
     * Debug: every float block on every ship in {@code level}, a line each: where it is on the plot,
     * how deep under the murk, whether it lifts, and its neighbours (A: the body's air, S: solid, M: other).
     */
    public static List<String> describeFloats(net.minecraft.server.level.ServerLevel level) {
        List<String> out = new java.util.ArrayList<>();
        SubLevelContainer container = SubLevelContainer.getContainer(level);
        if (container == null) {
            return out;
        }
        ensureFloatBlocks();
        out.addAll(AirPockets.describe(level));
        double surfaceY = MurkField.openSurface(level);
        for (SubLevel sub : container.getAllSubLevels()) {
            if (!(sub instanceof ServerSubLevel server) || server.isRemoved()) {
                continue;
            }
            MassData mass = server.getMassTracker();
            Hull hull = mass == null ? null : hull(server, mass.getMass());
            if (hull == null) {
                out.add("sub-level: no hull");
                continue;
            }
            out.add("sub-level " + hull.size + " float blocks, level " + server.getLevel().dimension().location()
                    + " same as server level " + (server.getLevel() == level));
            describeCompressors(server, hull, out);
            describeBlocks(server, hull, out);
        }
        return out;
    }

    // Each compressor within three blocks of the hull's float blocks: its state, last fill and leak path.
    private static void describeCompressors(ServerSubLevel server, Hull hull, List<String> out) {
        int lx = Integer.MAX_VALUE, ly = Integer.MAX_VALUE, lz = Integer.MAX_VALUE, hx = Integer.MIN_VALUE, hy = Integer.MIN_VALUE, hz = Integer.MIN_VALUE;
        for (int i = 0; i < hull.size; i++) {
            lx = Math.min(lx, hull.x[i]); hx = Math.max(hx, hull.x[i]);
            ly = Math.min(ly, hull.y[i]); hy = Math.max(hy, hull.y[i]);
            lz = Math.min(lz, hull.z[i]); hz = Math.max(hz, hull.z[i]);
        }
        for (BlockPos b : BlockPos.betweenClosed(lx - 3, ly - 3, lz - 3, hx + 3, hy + 3, hz + 3)) {
            if (server.getLevel().getBlockEntity(b) instanceof com.fogged.block.CompressorHost host) {
                long[] path = host.core().debugLeakPath();
                StringBuilder ps = new StringBuilder();
                for (long c : path) {
                    BlockPos q = BlockPos.of(c);
                    ps.append(' ').append(q.getX()).append(',').append(q.getY()).append(',').append(q.getZ())
                            .append('=').append(net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(
                                    server.getLevel().getBlockState(q).getBlock()).getPath());
                }
                out.add("  compressor at " + b.toShortString() + " state " + host.core().state()
                        + " last " + host.core().debugLast() + " leak path" + ps);
            }
        }
    }

    // Each float block: its depth in the murk, whether it lifts (as buoy asks), and what each face touches.
    private static void describeBlocks(ServerSubLevel server, Hull hull, List<String> out) {
        Pose3dc pose = server.logicalPose();
        Vector3d world = new Vector3d();
        BlockPos.MutableBlockPos cell = new BlockPos.MutableBlockPos();
        for (int i = 0; i < hull.size; i++) {
            pose.transformPosition(new Vector3d(hull.x[i] + 0.5, hull.y[i] + 0.5, hull.z[i] + 0.5), world);
            double depth = MurkField.surface(server.getLevel(), world.x, world.z) - world.y;
            cell.set(hull.x[i], hull.y[i], hull.z[i]);
            boolean kept = AirPockets.keptFromMurk(server.getLevel(), cell)
                    || AirPockets.worldBodyAt(server.getLevel(),
                            new net.minecraft.world.phys.Vec3(world.x, world.y, world.z)) != null; // as buoy() asks
            StringBuilder faces = new StringBuilder();
            for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values()) {
                BlockPos n = cell.relative(d);
                AirBody p = AirPockets.at(server.getLevel(), n);
                faces.append(d.getName().charAt(0)).append(p != null ? (p.airAt(n.getY() + 0.5) ? 'A' : 'a')
                        : com.fogged.Solidity.blocksMotion(server.getLevel().getBlockState(n)) ? 'S' : 'M');
            }
            out.add(String.format(java.util.Locale.ROOT, "  %d %d %d %s depth %.2f %s faces %s",
                    hull.x[i], hull.y[i], hull.z[i], server.getLevel().getBlockState(cell).getBlock(),
                    depth, depth <= 0 ? "dry" : kept ? "KEPT" : "LIFTS", faces));
        }
    }

    private static final class Hull {
        final int[] x;
        final int[] y;
        final int[] z;
        final double[] lift;
        final int size;
        final long builtTick;
        final double mass;
        double liftTotal;

        Hull(int size, long builtTick, double mass) {
            this.size = size;
            this.x = new int[size];
            this.y = new int[size];
            this.z = new int[size];
            this.lift = new double[size];
            this.builtTick = builtTick;
            this.mass = mass;
        }
    }
}
