package com.fogged.zone;

import com.fogged.Fogged;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/**
 * Every MurkZone in every dimension on each side: saved zones kept with the world and sent to players, and
 * owned zones held by a fog_clearing block, published by each side itself. Each side has its own maps (inside
 * an integrated server they'd overwrite each other); reads go lock-free through an immutable index rebuilt on
 * change.
 */
@EventBusSubscriber(modid = Fogged.MODID)
public final class MurkZones {

    /** What {@link #floorAt} gives where no zone covers the column. */
    public static final int NONE = Integer.MAX_VALUE;

    private static final int CELL = 6;

    private static final Side SERVER = new Side();
    private static final Side CLIENT = new Side();

    private static final class Side {
        final Map<ResourceKey<Level>, Dim> dims = new ConcurrentHashMap<>();
        final AtomicInteger version = new AtomicInteger();

        Dim dim(ResourceKey<Level> key) {
            return dims.computeIfAbsent(key, k -> new Dim());
        }
    }

    private static final class Dim {
        volatile List<MurkZone> saved = List.of();
        final Map<BlockPos, MurkZone> owned = new ConcurrentHashMap<>();
        volatile Index index = Index.EMPTY;
    }

    private record Index(List<MurkZone> all, Long2ObjectOpenHashMap<MurkZone[]> cells) {
        static final Index EMPTY = new Index(List.of(), new Long2ObjectOpenHashMap<>());

        static Index of(List<MurkZone> all) {
            assert all != null : "index of no zones";
            assert all.size() < 1 << 20 : "zone count " + all.size();
            Long2ObjectOpenHashMap<List<MurkZone>> build = new Long2ObjectOpenHashMap<>();
            for (MurkZone z : all) {
                ZoneShape s = z.shape();
                for (int cz = s.minZ() >> CELL; cz <= s.maxZ() >> CELL; cz++) {
                    for (int cx = s.minX() >> CELL; cx <= s.maxX() >> CELL; cx++) {
                        build.computeIfAbsent(key(cx, cz), k -> new ArrayList<>()).add(z);
                    }
                }
            }
            Long2ObjectOpenHashMap<MurkZone[]> cells = new Long2ObjectOpenHashMap<>(build.size());
            for (it.unimi.dsi.fastutil.longs.Long2ObjectMap.Entry<List<MurkZone>> e : build.long2ObjectEntrySet()) {
                cells.put(e.getLongKey(), e.getValue().toArray(new MurkZone[0]));
            }
            return new Index(List.copyOf(all), cells);
        }
    }

    private static long key(int cx, int cz) {
        return ((long) cx << 32) ^ (cz & 0xFFFFFFFFL);
    }

    private static Side side(Level level) {
        return level.isClientSide() ? CLIENT : SERVER;
    }

    private static void reindex(Side side, Dim dim) {
        synchronized (dim) {
            List<MurkZone> all = new ArrayList<>(dim.saved);
            all.addAll(dim.owned.values());
            dim.index = Index.of(all);
        }
        side.version.incrementAndGet();
    }

    // --- reading ---

    /**
     * The lowest floor of the zones over the block column {@code x}, {@code z}: {@link MurkZone#CLEAR}
     * where one clears the murk away, {@link #NONE} where no zone covers it.
     */
    public static int floorAt(Level level, int x, int z) {
        int low = NONE;
        MurkZone wild = Clearings.at(level, x, z);
        if (wild != null && wild.shape().contains(x, z)) {
            low = wild.floor();
        }
        Dim dim = side(level).dims.get(level.dimension());
        if (dim == null) {
            return low;
        }
        MurkZone[] near = dim.index.cells().get(key(x >> CELL, z >> CELL));
        if (near == null) {
            return low;
        }
        for (MurkZone zone : near) {
            if (zone.floor() < low && zone.shape().contains(x, z)) {
                low = zone.floor();
            }
        }
        return low;
    }

    /**
     * Every zone whose bounds meet the columns {@code minX}..{@code maxX}, {@code minZ}..{@code maxZ}:
     * saved, owned and the world's own clearings ({@link Clearings}).
     */
    public static List<MurkZone> near(Level level, int minX, int minZ, int maxX, int maxZ) {
        assert level != null : "near without a level";
        assert minX <= maxX && minZ <= maxZ : "box turned inside out";
        List<MurkZone> out = new ArrayList<>();
        for (MurkZone z : Clearings.near(level, minX, minZ, maxX, maxZ)) {
            if (overlaps(z.shape(), minX, minZ, maxX, maxZ)) {
                out.add(z);
            }
        }
        for (MurkZone z : all(level)) {
            if (overlaps(z.shape(), minX, minZ, maxX, maxZ)) {
                out.add(z);
            }
        }
        return out;
    }

    private static boolean overlaps(ZoneShape s, int minX, int minZ, int maxX, int maxZ) {
        return s.minX() <= maxX && s.maxX() >= minX && s.minZ() <= maxZ && s.maxZ() >= minZ;
    }

    /** Every saved and owned zone in {@code level}'s dimension on its side (not the clearings: see {@link #near}). */
    public static List<MurkZone> all(Level level) {
        Dim dim = side(level).dims.get(level.dimension());
        return dim == null ? List.of() : dim.index.all();
    }

    /**
     * The nearest column of open air a zone holds at {@code point}'s height (its middle, at that height), or
     * null when none is within {@code maxDist}: where a drowning mob runs.
     */
    public static net.minecraft.world.phys.Vec3 nearestOpen(Level level, net.minecraft.world.phys.Vec3 point, double maxDist) {
        assert level != null && point != null : "nearest without a point";
        net.minecraft.world.phys.Vec3 best = null;
        double bestSqr = maxDist * maxDist;
        int r = (int) Math.ceil(maxDist);
        int px = net.minecraft.util.Mth.floor(point.x), pz = net.minecraft.util.Mth.floor(point.z);
        for (MurkZone zone : near(level, px - r, pz - r, px + r, pz + r)) {
            if (zone.floor() > point.y) {
                continue;
            }
            double[] c = zone.shape().nearest(point.x, point.z);
            double d = (c[0] - point.x) * (c[0] - point.x) + (c[1] - point.z) * (c[1] - point.z);
            if (d <= bestSqr) {
                bestSqr = d;
                best = new net.minecraft.world.phys.Vec3(c[0], point.y, c[1]);
            }
        }
        return best;
    }

    /** Goes up whenever any zone on {@code level}'s side comes, goes or changes. */
    public static int version(Level level) {
        return side(level).version.get();
    }

    // --- owned zones ---

    /** Publish or refresh the zone the block at {@code owner} holds open. */
    public static void setOwned(Level level, BlockPos owner, ZoneShape shape, int floor) {
        Side side = side(level);
        Dim dim = side.dim(level.dimension());
        MurkZone next = new MurkZone(MurkZone.OWNED, shape, floor);
        if (!next.equals(dim.owned.put(owner.immutable(), next))) {
            reindex(side, dim);
        }
    }

    /** Drop the zone the block at {@code owner} held open, if any. */
    public static void removeOwned(Level level, BlockPos owner) {
        Side side = side(level);
        Dim dim = side.dims.get(level.dimension());
        if (dim != null && dim.owned.remove(owner) != null) {
            reindex(side, dim);
        }
    }

    // --- saved zones (server) ---

    /** Save a new zone with the world and tell the dimension's players. Returns its id. */
    public static int add(ServerLevel level, ZoneShape shape, int floor) {
        Data data = data(level);
        int id;
        synchronized (data) {
            id = data.nextId++;
            data.zones.add(new MurkZone(id, shape, floor));
            data.setDirty();
        }
        changed(level, data);
        return id;
    }

    /** Remove the saved zone {@code id}. False when there is none. */
    public static boolean remove(ServerLevel level, int id) {
        assert level != null : "remove without a level";
        assert id >= 0 : "zone id " + id;
        Data data = data(level);
        boolean gone;
        synchronized (data) {
            gone = removeById(data.zones, id);
            if (gone) {
                data.setDirty();
            }
        }
        if (gone) {
            changed(level, data);
        }
        return gone;
    }

    /** The saved zones of {@code level}, in the order they were made. */
    public static List<MurkZone> saved(ServerLevel level) {
        Data data = data(level);
        synchronized (data) {
            return List.copyOf(data.zones);
        }
    }

    private static void changed(ServerLevel level, Data data) {
        assert level != null && data != null : "changed without data";
        assert !level.isClientSide() : "saved zones change on the server";
        Dim dim = SERVER.dim(level.dimension());
        synchronized (data) {
            dim.saved = List.copyOf(data.zones);
        }
        reindex(SERVER, dim);
        Sync sync = new Sync(level.dimension().location(), Clearings.salt(level), dim.saved);
        level.getServer().execute(() -> {
            for (ServerPlayer p : level.players()) {
                send(p, sync);
            }
        });
    }

    private static Data data(ServerLevel level) {
        return level.getDataStorage().computeIfAbsent(new SavedData.Factory<>(Data::new, Data::load, null), "fogged_zones");
    }

    /** The saved zones of one dimension, as stored with it. */
    static final class Data extends SavedData {
        final List<MurkZone> zones = new ArrayList<>();
        int nextId = 1;

        static Data load(CompoundTag tag, HolderLookup.Provider registries) {
            Data d = new Data();
            d.nextId = Math.max(1, tag.getInt("next_id"));
            MurkZone.CODEC.listOf().parse(NbtOps.INSTANCE, tag.get("zones"))
                    .resultOrPartial(e -> Fogged.LOGGER.warn("Fogged: some murk zones could not be read: {}", e))
                    .ifPresent(d.zones::addAll);
            return d;
        }

        @Override
        public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
            tag.putInt("next_id", nextId);
            Tag list = MurkZone.CODEC.listOf().encodeStart(NbtOps.INSTANCE, zones).getOrThrow();
            tag.put("zones", list);
            return tag;
        }
    }

    @SubscribeEvent
    static void onLevelLoad(LevelEvent.Load event) {
        if (event.getLevel() instanceof ServerLevel level) {
            Data data = data(level);
            Dim dim = SERVER.dim(level.dimension());
            synchronized (data) {
                dim.saved = List.copyOf(data.zones);
            }
            reindex(SERVER, dim);
        }
    }

    @SubscribeEvent
    static void onLevelUnload(LevelEvent.Unload event) {
        // The server's only: the client keeps what it was told until it leaves the world (clearClient), as
        // a respawn may unload a level and load the same dimension again without being told anew.
        if (event.getLevel() instanceof ServerLevel level && SERVER.dims.remove(level.dimension()) != null) {
            SERVER.version.incrementAndGet();
        }
    }

    @SubscribeEvent
    static void onLogin(PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer p) {
            sendDim(p);
        }
    }

    @SubscribeEvent
    static void onChangedDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        if (event.getEntity() instanceof ServerPlayer p) {
            sendDim(p);
        }
    }

    private static void sendDim(ServerPlayer p) {
        Level level = p.level();
        ResourceKey<Level> key = level.dimension();
        Dim dim = SERVER.dims.get(key);
        send(p, new Sync(key.location(), Clearings.salt(level), dim == null ? List.of() : dim.saved));
    }

    private static void send(ServerPlayer p, Sync sync) {
        if (p.connection.hasChannel(sync)) {
            PacketDistributor.sendToPlayer(p, sync);
        }
    }

    /** Called by the client when it leaves a world: what it was told of that one no longer holds. */
    public static void clearClient() {
        CLIENT.dims.clear();
        Clearings.clearClient();
        CLIENT.version.incrementAndGet();
    }

    /**
     * Every saved zone of one dimension, sent whole whenever any of them changes, and the number its
     * clearings are laid out from ({@link Clearings#salt}).
     */
    public record Sync(ResourceLocation dim, long clearingSalt, List<MurkZone> zones) implements CustomPacketPayload {
        public static final Type<Sync> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(Fogged.MODID, "murk_zones"));
        public static final StreamCodec<io.netty.buffer.ByteBuf, Sync> CODEC = StreamCodec.composite(
                ResourceLocation.STREAM_CODEC, Sync::dim,
                ByteBufCodecs.VAR_LONG, Sync::clearingSalt,
                ByteBufCodecs.fromCodec(MurkZone.CODEC.listOf()), Sync::zones,
                Sync::new);

        @Override
        public Type<Sync> type() {
            return TYPE;
        }
    }

    public static void registerPayloads(RegisterPayloadHandlersEvent event) {
        event.registrar("1").optional().playToClient(Sync.TYPE, Sync.CODEC, (sync, ctx) -> ctx.enqueueWork(() -> {
            ResourceKey<Level> key = ResourceKey.create(Registries.DIMENSION, sync.dim());
            Clearings.setClientSalt(key, sync.clearingSalt());
            Dim dim = CLIENT.dim(key);
            dim.saved = List.copyOf(sync.zones());
            reindex(CLIENT, dim);
        }));
    }

    private MurkZones() {}

    // Removes the zone with this id from zones; whether there was one.
    private static boolean removeById(List<MurkZone> zones, int id) {
        java.util.Iterator<MurkZone> it = zones.iterator();
        boolean gone = false;
        while (it.hasNext()) {
            if (it.next().id() == id) {
                it.remove();
                gone = true;
            }
        }
        return gone;
    }
}
