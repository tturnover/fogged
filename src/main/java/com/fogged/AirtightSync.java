package com.fogged;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import io.netty.buffer.ByteBuf;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/**
 * Tells each player whether they are breathing a sealed room's air.
 *
 * <p>Breathing runs on both sides: the client ticks its own copy of the air bar so it moves smoothly,
 * and the server only sends a correction when its own value changes. The rooms live on the server
 * alone, so without this the client thinks a player in a sealed room is in the murk and drains the bar
 * it shows, while the server -- knowing better -- keeps the real air full and so never corrects it.
 * The nozzle filter's spheres avoid this by mirroring themselves to the client; a room is too big to
 * mirror cheaply, and the client only ever asks about its own player, so this sends just that answer,
 * and only when it changes.
 */
@EventBusSubscriber(modid = Fogged.MODID)
public final class AirtightSync {

    /** Whether the receiving player's eyes are in a sealed room's air. */
    public record Status(boolean sheltered) implements CustomPacketPayload {
        public static final Type<Status> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(Fogged.MODID, "airtight_status"));
        public static final StreamCodec<ByteBuf, Status> CODEC =
                ByteBufCodecs.BOOL.map(Status::new, Status::sheltered);

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * The cells of the room the receiving player is in, so the client spawns no murk particles in it
     * (see {@code AirtightView}); empty when they are in none. Plot coordinates for a room on a ship.
     */
    public record RoomCells(long anchor, boolean plot, long[] cells) implements CustomPacketPayload {
        public static final Type<RoomCells> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(Fogged.MODID, "airtight_room"));
        public static final StreamCodec<FriendlyByteBuf, RoomCells> CODEC = StreamCodec.of(
                (buf, r) -> {
                    buf.writeLong(r.anchor);
                    buf.writeBoolean(r.plot);
                    buf.writeLongArray(r.cells);
                },
                buf -> new RoomCells(buf.readLong(), buf.readBoolean(), buf.readLongArray()));

        static RoomCells none() {
            return new RoomCells(0L, false, new long[0]);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * The air cells of every other sealed room in the world near the receiving player, all together, so
     * the client spawns no murk particles in them (see {@code AirtightView}). World coordinates; rooms on
     * Sable ships are left to {@link RoomCells}.
     */
    public record NearbyCells(long[] cells) implements CustomPacketPayload {
        public static final Type<NearbyCells> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(Fogged.MODID, "airtight_nearby"));
        public static final StreamCodec<FriendlyByteBuf, NearbyCells> CODEC = StreamCodec.of(
                (buf, r) -> buf.writeLongArray(r.cells), buf -> new NearbyCells(buf.readLongArray()));

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * The sealed rooms on Sable ships near the receiving player: each ship room's compressor (where its
     * plot is found) and its air cells in that plot. The client maps them through the ship's pose every
     * frame, so they need sending again only when the air changes, not when the ship moves.
     */
    // origins: per room, the corner its cells are laid out from in the client's textures (ShipRooms),
    // worked out here from the room's held air, which the client cannot tell from the clean cells sent
    // with it.
    public record NearbyShipRooms(long[] anchors, long[] origins, long[][] cells) implements CustomPacketPayload {
        public static final Type<NearbyShipRooms> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(Fogged.MODID, "airtight_nearby_ships"));
        public static final StreamCodec<FriendlyByteBuf, NearbyShipRooms> CODEC = StreamCodec.of(
                (buf, r) -> {
                    buf.writeLongArray(r.anchors);
                    buf.writeLongArray(r.origins);
                    for (long[] c : r.cells) {
                        buf.writeLongArray(c);
                    }
                },
                buf -> {
                    long[] anchors = buf.readLongArray();
                    long[] origins = buf.readLongArray();
                    long[][] cells = new long[anchors.length][];
                    for (int i = 0; i < anchors.length; i++) {
                        cells[i] = buf.readLongArray();
                    }
                    return new NearbyShipRooms(anchors, origins, cells);
                });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /**
     * The air pockets near the receiving player ({@link AirPockets}): each one's id, air line and every
     * cell of its space, the murk's below the line as well as the air's above it. World coordinates. Sent
     * again whenever which pockets, their cells or their lines change.
     */
    public record NearbyPockets(int[] ids, double[] lines, long[][] cells) implements CustomPacketPayload {
        public static final Type<NearbyPockets> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(Fogged.MODID, "air_pockets_nearby"));
        public static final StreamCodec<FriendlyByteBuf, NearbyPockets> CODEC = StreamCodec.of(
                (buf, r) -> {
                    buf.writeVarInt(r.ids.length);
                    for (int i = 0; i < r.ids.length; i++) {
                        buf.writeVarInt(r.ids[i]);
                        buf.writeDouble(r.lines[i]);
                        buf.writeLongArray(r.cells[i]);
                    }
                },
                buf -> {
                    int n = buf.readVarInt();
                    int[] ids = new int[n];
                    double[] lines = new double[n];
                    long[][] cells = new long[n][];
                    for (int i = 0; i < n; i++) {
                        ids[i] = buf.readVarInt();
                        lines[i] = buf.readDouble();
                        cells[i] = buf.readLongArray();
                    }
                    return new NearbyPockets(ids, lines, cells);
                });

        static NearbyPockets none() {
            return new NearbyPockets(new int[0], new double[0], new long[0][]);
        }

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    /** One air pocket as the client knows it: its cells, and the height of its air line. */
    record ClientPocket(int id, LongOpenHashSet cells, double line) {
        /** Whether world height {@code y} in one of its cells is in its air. */
        boolean airAt(double y) {
            return y > line;
        }
    }

    /** The air pockets near the local player, read by the client renderers. */
    static volatile java.util.List<ClientPocket> nearbyPockets = java.util.List.of();

    // Per player, what they were last told of the pockets about them.
    private static final Map<UUID, Long> POCKET_SIGNATURE = new ConcurrentHashMap<>();

    /** The sealed rooms on ships near the local player, read by the client renderers. */
    static volatile java.util.List<ClientRoom> nearbyShips = java.util.List.of();

    /** How far from a player the sealed rooms they are told of reach, in blocks. */
    private static final double NEARBY_RANGE = 96.0;
    // Per player, what they were last told of the rooms about them: which rooms, and how many cells.
    private static final Map<UUID, Long> NEARBY_SIGNATURE = new ConcurrentHashMap<>();

    /** The sealed rooms' air near the local player, read by the client's particle spawners. */
    static volatile LongOpenHashSet nearbyCells = new LongOpenHashSet();

    /** How long a pressurizing room may grow before its new cells are sent again, in ticks. */
    private static final int ROOM_RESEND = 10;
    /** How far from a room's compressor a player can wander before the room is dropped from their view. */
    private static final double ROOM_KEEP = 64.0;

    // The room each player was last sent, and how many cells it had then.
    private static final Map<UUID, AirtightRooms.Space> ROOM = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> ROOM_SIZE = new ConcurrentHashMap<>();

    /**
     * The room the local player was last sent, read by the client renderers. A room on a Sable ship
     * ({@code plot}) has its cells in the ship's plot, found through its compressor at {@code anchor}.
     */
    // origin: where a ship room's textures start (see NearbyShipRooms), or null to start them at its
    // cells' lowest corner -- the player's own room, which is held air alone.
    record ClientRoom(LongOpenHashSet cells, BlockPos anchor, boolean plot, BlockPos origin) {
        static final ClientRoom NONE = new ClientRoom(new LongOpenHashSet(), BlockPos.ZERO, false, null);
    }

    static volatile ClientRoom clientRoom = ClientRoom.NONE;

    private static final Map<UUID, Boolean> LAST = new ConcurrentHashMap<>();

    /**
     * Each player's room-air signal, 0..1. Taken straight from Starship EVO, whose oxygen arrives in
     * occasional molecule hits: a tick in room air sets it to 1, a tick out of it decays it
     * exponentially, and the player breathes while it stays above {@link #THRESHOLD}. Here every tick
     * is a sure answer rather than a lucky hit, so the decay is not hiding gaps between samples -- it
     * is the air a player carries out of a room, which keeps a doorway, a cell boundary or a door
     * swinging from flickering the air bar. {@link Config#AIRTIGHT_GRACE} sets how long it lasts.
     */
    private static final Map<UUID, Float> SIGNAL = new ConcurrentHashMap<>();
    /** The signal a player breathes above. */
    private static final float THRESHOLD = 0.25F;
    /** The server's answer per player, smoothed; read by {@link #sheltered}. */
    private static final Map<UUID, Boolean> SHELTERED = new ConcurrentHashMap<>();

    /** Whether {@code player} breathes a sealed room's air, smoothed (see {@link #SIGNAL}). */
    static boolean sheltered(net.minecraft.world.entity.player.Player player) {
        if (player.level().isClientSide) {
            return localSheltered; // the client only ever asks about its own player
        }
        return SHELTERED.getOrDefault(player.getUUID(), false);
    }

    // Per-tick decay that takes the signal from 1 down to THRESHOLD in the configured grace time.
    private static float decay() {
        double ticks = Config.AIRTIGHT_GRACE.get() * 20.0;
        return ticks <= 0.0 ? 0.0F : (float) Math.pow(THRESHOLD, 1.0 / ticks);
    }

    // --- Client side ---

    /** What the server last said about the local player. */
    static volatile boolean localSheltered;
    /** The local player's eye position, supplied by the client (null on a dedicated server). */
    static volatile Supplier<Vec3> localEye = () -> null;

    /**
     * Client-side answer for a point: true only for the local player's own eyes, while the server
     * says they are in a room's air. Every client-side question about breathing is about that player.
     */
    static boolean clientBreathable(Vec3 point) {
        if (!localSheltered) {
            return false;
        }
        Vec3 eye = localEye.get();
        return eye != null && eye.distanceToSqr(point) < 0.25;
    }

    // --- Server side ---

    @SubscribeEvent
    static void onServerTick(ServerTickEvent.Post event) {
        float decay = decay();
        for (ServerPlayer player : event.getServer().getPlayerList().getPlayers()) {
            UUID id = player.getUUID();
            float signal = AirtightRooms.isBreathable(player.level(), player.getEyePosition())
                    ? 1.0F
                    : SIGNAL.getOrDefault(id, 0.0F) * decay;
            SIGNAL.put(id, signal);
            boolean now = signal > THRESHOLD;
            SHELTERED.put(id, now);
            Boolean was = LAST.put(id, now);
            if (was == null ? now : was != now) {
                send(player, new Status(now));
            }
            syncRoom(player, id, event.getServer().getTickCount());
            if ((event.getServer().getTickCount() + id.hashCode()) % ROOM_RESEND == 0) {
                syncNearby(player, id);
                syncPockets(player, id);
            }
        }
    }

    // Send the room the player stands in, again as it grows, and nothing once they are well clear of
    // it or it has gone. Stepping out of a door does not clear it: the client decides from the cells
    // whether the camera is inside, so the murk closes in the moment it leaves, with no round trip.
    private static void syncRoom(ServerPlayer player, UUID id, int tick) {
        AirtightRooms.Space last = ROOM.get(id);
        AirtightRooms.Space here = AirtightRooms.spaceAt(player.level(), player.getEyePosition());
        AirtightRooms.Space keep = here != null ? here : last;
        if (keep != null && (!AirtightRooms.isOpen(player.level(), keep) || keep.cells().isEmpty()
                || AirtightRooms.worldAnchor(player.level(), keep).distanceToSqr(player.position())
                        > ROOM_KEEP * ROOM_KEEP)) {
            keep = null;
        }
        int size = keep == null ? 0 : keep.cells().size();
        Integer lastSize = ROOM_SIZE.get(id);
        boolean changed = keep != last
                || (lastSize != null && size != lastSize && tick % ROOM_RESEND == 0);
        if (!changed) {
            return;
        }
        if (keep == null) {
            ROOM.remove(id);
        } else {
            ROOM.put(id, keep);
        }
        ROOM_SIZE.put(id, size);
        send(player, keep == null ? RoomCells.none()
                : new RoomCells(keep.anchor.asLong(), keep.plot, keep.cells().toLongArray()));
    }

    // Where a ship room's textures start, axis by axis: as far toward its lowest cell as they can while
    // still reaching its highest block of held air, and never past its lowest. The client keeps only
    // ShipRooms.TILE blocks from it, and clean space reaching out past the held air -- an upper deck, a
    // vented hold -- would otherwise push the start out and drop the far end of the held air.
    private static long origin(LongOpenHashSet held, long[] all) {
        int[] lo = { Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE };
        for (long c : all) {
            lo[0] = Math.min(lo[0], BlockPos.getX(c));
            lo[1] = Math.min(lo[1], BlockPos.getY(c));
            lo[2] = Math.min(lo[2], BlockPos.getZ(c));
        }
        if (held.isEmpty()) {
            return BlockPos.asLong(lo[0], lo[1], lo[2]);
        }
        int[] hlo = { Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE };
        int[] hhi = { Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE };
        for (long c : held) {
            int[] p = { BlockPos.getX(c), BlockPos.getY(c), BlockPos.getZ(c) };
            for (int a = 0; a < 3; a++) {
                hlo[a] = Math.min(hlo[a], p[a]);
                hhi[a] = Math.max(hhi[a], p[a]);
            }
        }
        int[] o = new int[3];
        for (int a = 0; a < 3; a++) {
            o[a] = Math.min(hlo[a], Math.max(lo[a], hhi[a] - (ShipRooms.TILE - 1)));
        }
        return BlockPos.asLong(o[0], o[1], o[2]);
    }

    // Tell the player of the air pockets near them, again whenever one comes or goes, its space changes,
    // or its air line moves.
    private static void syncPockets(ServerPlayer player, UUID id) {
        java.util.List<AirPockets.Pocket> near = AirPockets.near(player.level(), player.blockPosition(), NEARBY_RANGE);
        long signature = 23L;
        for (AirPockets.Pocket p : near) {
            signature = signature * 31 + p.id();
            signature = signature * 31 + p.cells().size();
            signature = signature * 31 + Double.hashCode(p.line());
        }
        Long last = POCKET_SIGNATURE.put(id, signature);
        if (last != null && last == signature) {
            return;
        }
        int[] ids = new int[near.size()];
        double[] lines = new double[near.size()];
        long[][] cells = new long[near.size()][];
        for (int k = 0; k < near.size(); k++) {
            AirPockets.Pocket p = near.get(k);
            ids[k] = p.id();
            lines[k] = p.line();
            cells[k] = p.cells().toLongArray();
        }
        send(player, new NearbyPockets(ids, lines, cells));
    }

    // What a ship room's clean cells are, not only how many: as a ship rolls, one side's cells sink and
    // the other's rise, and the set changes at the same size. Summed, so their order does not matter.
    private static long cleanHash(long[] clean) {
        long h = clean.length;
        for (long c : clean) {
            h += it.unimi.dsi.fastutil.HashCommon.mix(c);
        }
        return h;
    }

    // Tell the player of the sealed rooms near them, again whenever which rooms or how much air in them
    // changes.
    private static void syncNearby(ServerPlayer player, UUID id) {
        long signature = 17L;
        int total = 0;
        java.util.List<AirtightRooms.Space> rooms = new java.util.ArrayList<>();
        java.util.List<AirtightRooms.Space> ships = new java.util.ArrayList<>();
        for (AirtightRooms.Space s : AirtightRooms.near(player.level(), player.blockPosition(), NEARBY_RANGE)) {
            // A ship's room with all its air over the surface holds no cells yet but is still its room:
            // what dips under is clean the moment it does, so it has to be on the client before then.
            if (s.cells().isEmpty() && (!s.plot || s.clean().length == 0)) {
                continue;
            }
            if (s.plot) {
                ships.add(s);
            } else {
                rooms.add(s);
                total += s.cells().size();
            }
            signature = signature * 31 + s.anchor.asLong() * 7 + s.cells().size() + (s.plot ? 1 : 0)
                    + (s.plot ? 1009L * cleanHash(s.clean()) : 0L);
        }
        Long last = NEARBY_SIGNATURE.put(id, signature);
        if (last != null && last == signature) {
            return;
        }
        long[] cells = new long[total];
        int i = 0;
        for (AirtightRooms.Space s : rooms) {
            for (long c : s.cells()) {
                cells[i++] = c;
            }
        }
        send(player, new NearbyCells(cells));
        long[] anchors = new long[ships.size()];
        long[] origins = new long[ships.size()];
        long[][] shipCells = new long[ships.size()][];
        for (int k = 0; k < ships.size(); k++) {
            anchors[k] = ships.get(k).anchor.asLong();
            // With the room's clean space over the surface: for drawing the murk around a ship, which
            // rides the swell, the two are one room -- what dips under is clean the moment it does.
            AirtightRooms.Space ship = ships.get(k);
            long[] clean = ship.clean();
            LongOpenHashSet all = new LongOpenHashSet(ship.cells());
            for (long c : clean) {
                all.add(c);
            }
            shipCells[k] = all.toLongArray();
            origins[k] = origin(ship.cells(), shipCells[k]);
        }
        send(player, new NearbyShipRooms(anchors, origins, shipCells));
    }

    @SubscribeEvent
    static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        UUID id = event.getEntity().getUUID();
        NEARBY_SIGNATURE.remove(id);
        POCKET_SIGNATURE.remove(id);
        LAST.remove(id);
        SIGNAL.remove(id);
        SHELTERED.remove(id);
        ROOM.remove(id);
        ROOM_SIZE.remove(id);
    }

    @SubscribeEvent
    static void onChangeDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        ROOM.remove(event.getEntity().getUUID());
        ROOM_SIZE.remove(event.getEntity().getUUID());
        if (event.getEntity() instanceof ServerPlayer player) {
            send(player, RoomCells.none());
            NEARBY_SIGNATURE.remove(player.getUUID());
            send(player, new NearbyCells(new long[0]));
            send(player, new NearbyShipRooms(new long[0], new long[0], new long[0][]));
            POCKET_SIGNATURE.remove(player.getUUID());
            send(player, NearbyPockets.none());
        }
    }

    static void registerPayloads(RegisterPayloadHandlersEvent event) {
        event.registrar("1").optional().playToClient(Status.TYPE, Status.CODEC,
                (status, ctx) -> ctx.enqueueWork(() -> localSheltered = status.sheltered()));
        event.registrar("1").optional().playToClient(RoomCells.TYPE, RoomCells.CODEC,
                (room, ctx) -> ctx.enqueueWork(() -> clientRoom = room.cells().length == 0 ? ClientRoom.NONE
                        : new ClientRoom(new LongOpenHashSet(room.cells()), BlockPos.of(room.anchor()), room.plot(), null)));
        event.registrar("1").optional().playToClient(NearbyCells.TYPE, NearbyCells.CODEC,
                (nearby, ctx) -> ctx.enqueueWork(() -> nearbyCells = new LongOpenHashSet(nearby.cells())));
        event.registrar("1").optional().playToClient(NearbyShipRooms.TYPE, NearbyShipRooms.CODEC,
                (ships, ctx) -> ctx.enqueueWork(() -> {
                    java.util.List<ClientRoom> list = new java.util.ArrayList<>(ships.anchors().length);
                    for (int k = 0; k < ships.anchors().length; k++) {
                        list.add(new ClientRoom(new LongOpenHashSet(ships.cells()[k]), BlockPos.of(ships.anchors()[k]), true,
                                BlockPos.of(ships.origins()[k])));
                    }
                    nearbyShips = java.util.List.copyOf(list);
                }));
        event.registrar("1").optional().playToClient(NearbyPockets.TYPE, NearbyPockets.CODEC,
                (pockets, ctx) -> ctx.enqueueWork(() -> {
                    java.util.List<ClientPocket> list = new java.util.ArrayList<>(pockets.ids().length);
                    for (int k = 0; k < pockets.ids().length; k++) {
                        list.add(new ClientPocket(pockets.ids()[k], new LongOpenHashSet(pockets.cells()[k]),
                                pockets.lines()[k]));
                    }
                    nearbyPockets = java.util.List.copyOf(list);
                }));
    }

    /**
     * Send {@code payload} to {@code player} if their connection takes it. The payloads are optional, so
     * a client without the mod (or a server-side fake player) may join; sending one it never agreed to
     * throws, and from the server tick that took the whole server down.
     */
    static void send(ServerPlayer player, CustomPacketPayload payload) {
        if (player.connection.hasChannel(payload)) {
            PacketDistributor.sendToPlayer(player, payload);
        }
    }

    private AirtightSync() {}
}
