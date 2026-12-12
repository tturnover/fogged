package com.fogged.air;

import com.fogged.Fogged;
import com.fogged.render.AirtightView;
import com.fogged.render.ShipRooms;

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
 * Tells each player whether they breathe a sealed room's air: the client ticks its own air bar, but rooms
 * live on the server, so without this the client drains a bar the server never corrects. Sent only when the
 * answer changes.
 */
@EventBusSubscriber(modid = Fogged.MODID)
public final class AirtightSync {
    /** Seconds a player keeps breathing a room's air after stepping out of it. */
    public static final double GRACE_SECONDS = 2.0;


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
     * The air pockets near the player: each one's id, air line and every cell of its space in world
     * coordinates, sent again when any change.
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
    public record ClientPocket(int id, LongOpenHashSet cells, double line) {
        /** Whether world height {@code y} in one of its cells is in its air. */
        public boolean airAt(double y) {
            return y > line;
        }
    }

    // The air pockets near the local player, read by the client renderers.
    private static volatile java.util.List<ClientPocket> nearbyPockets = java.util.List.of();

    /** The air pockets near the local player, as the server last told. */
    public static java.util.List<ClientPocket> nearbyPockets() {
        return nearbyPockets;
    }

    /** The sealed rooms on ships near the local player, as the server last told. */
    public static java.util.List<ClientRoom> nearbyShips() {
        return nearbyShips;
    }

    /** The room the local player was last sent, or {@link ClientRoom#NONE}. */
    public static ClientRoom clientRoom() {
        return clientRoom;
    }

    /** Forgets what the server told this client, on leaving a world: the next one tells its own. */
    public static void clearClient() {
        nearbyPockets = java.util.List.of();
        nearbyShips = java.util.List.of();
        clientRoom = ClientRoom.NONE;
        localSheltered = false;
    }

    /** Sets where the client finds its own player's eyes; called once by the client at load. */
    public static void setLocalEye(Supplier<Vec3> eye) {
        assert eye != null;
        if (eye != null) {
            localEye = eye;
        }
    }

    // Per player, what they were last told of the pockets about them.
    private static final Map<UUID, Long> POCKET_SIGNATURE = new ConcurrentHashMap<>();

    private static volatile java.util.List<ClientRoom> nearbyShips = java.util.List.of();

    /** How far from a player the sealed rooms they are told of reach, in blocks. */
    private static final double NEARBY_RANGE = 96.0;
    // Per player, what they were last told of the rooms about them: which rooms, and how many cells.
    private static final Map<UUID, Long> NEARBY_SIGNATURE = new ConcurrentHashMap<>();

    /** How long a pressurizing room may grow before its new cells are sent again, in ticks. */
    private static final int ROOM_RESEND = 10;
    /** How far from a room's compressor a player can wander before the room is dropped from their view. */
    private static final double ROOM_KEEP = 64.0;

    // The ship's room each player was last sent (its body's id), and how many air cells it had then.
    private static final Map<UUID, Integer> ROOM = new ConcurrentHashMap<>();
    private static final Map<UUID, Integer> ROOM_SIZE = new ConcurrentHashMap<>();

    /**
     * The room the local player was last sent, read by the client renderers. A room on a Sable ship
     * ({@code plot}) has its cells in the ship's plot, found through its compressor at {@code anchor}.
     */
    // origin: where a ship room's textures start (see NearbyShipRooms), or null to start them at its
    // cells' lowest corner -- the player's own room, which is held air alone.
    public record ClientRoom(LongOpenHashSet cells, BlockPos anchor, boolean plot, BlockPos origin) {
        public static final ClientRoom NONE = new ClientRoom(new LongOpenHashSet(), BlockPos.ZERO, false, null);
    }

    private static volatile ClientRoom clientRoom = ClientRoom.NONE;

    private static final Map<UUID, Boolean> LAST = new ConcurrentHashMap<>();

    /**
     * Each player's room-air signal, 0..1, after Starship EVO's oxygen: a tick in room air sets it to 1, out
     * of it decays it, and the player breathes above THRESHOLD. The decay is the air carried out of a room,
     * so doorways don't flicker the bar.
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
        double ticks = GRACE_SECONDS * 20.0;
        return ticks <= 0.0 ? 0.0F : (float) Math.pow(THRESHOLD, 1.0 / ticks);
    }

    // --- Client side ---

    // What the server last said about the local player, and where that player's eyes are (null on a server).
    private static volatile boolean localSheltered;
    private static volatile Supplier<Vec3> localEye = () -> null;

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
        assert event != null && event.getServer() != null : "tick without a server";
        assert THRESHOLD > 0.0F && THRESHOLD < 1.0F : "threshold " + THRESHOLD;
        float decay = decay();
        net.minecraft.server.players.PlayerList players = event.getServer().getPlayerList();
        for (ServerPlayer player : players.getPlayers()) {
            UUID id = player.getUUID();
            float signal = AirPockets.isBreathable(player.level(), player.getEyePosition())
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

    // Sends the ship room the player stands in, again as its air changes, until they are well clear; the
    // client decides from its cells whether the camera is inside, with no round trip.
    private static void syncRoom(ServerPlayer player, UUID id, int tick) {
        assert player != null && id != null : "sync without a player";
        Integer lastId = ROOM.get(id);
        AirBody last = lastId == null ? null : AirPockets.byId(player.level(), lastId);
        AirBody here = AirPockets.bodyAt(player.level(), player.getEyePosition());
        if (here != null && !here.plot()) {
            here = null;
        }
        AirBody keep = here != null ? here : last;
        if (keep != null && AirPockets.worldAnchor(player.level(), keep).distanceToSqr(player.position())
                > ROOM_KEEP * ROOM_KEEP) {
            keep = null;
        }
        long[] cells = keep == null ? new long[0] : keep.airCells();
        Integer lastSize = ROOM_SIZE.get(id);
        boolean changed = keep != last || (lastId != null && keep == null)
                || (lastSize != null && cells.length != lastSize && tick % ROOM_RESEND == 0);
        if (!changed) {
            return;
        }
        if (keep == null) {
            ROOM.remove(id);
        } else {
            ROOM.put(id, keep.id());
        }
        ROOM_SIZE.put(id, cells.length);
        send(player, keep == null ? RoomCells.none() : new RoomCells(keep.anchor().asLong(), true, cells));
    }

    // Where a ship room's textures start, axis by axis: as far toward its lowest cell as they can while
    // still reaching its highest. The client keeps only ShipRooms.TILE blocks from it.
    private static long origin(long[] all) {
        assert all != null : "origin of nothing";
        assert all.length > 0 : "origin of no cells";
        int[] lo = { Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE };
        for (long c : all) {
            lo[0] = Math.min(lo[0], BlockPos.getX(c));
            lo[1] = Math.min(lo[1], BlockPos.getY(c));
            lo[2] = Math.min(lo[2], BlockPos.getZ(c));
        }
        int[] hlo = { Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE };
        int[] hhi = { Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE };
        for (long c : all) {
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
        assert player != null && id != null : "sync without a player";
        java.util.List<AirBody> near = new java.util.ArrayList<>();
        for (AirBody p : AirPockets.near(player.level(), player.blockPosition(), NEARBY_RANGE)) {
            if (!p.plot()) {
                near.add(p);
            }
        }
        long signature = 23L;
        for (AirBody p : near) {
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
            AirBody p = near.get(k);
            ids[k] = p.id();
            lines[k] = p.line();
            cells[k] = p.cells().toLongArray();
        }
        send(player, new NearbyPockets(ids, lines, cells));
    }

    // Tell the player of the rooms on ships near them, again whenever which rooms, or the cells their
    // air reaches, change. Summed, so the cells' order does not matter.
    private static void syncNearby(ServerPlayer player, UUID id) {
        long signature = 17L;
        java.util.List<AirBody> ships = new java.util.ArrayList<>();
        java.util.List<long[]> cells = new java.util.ArrayList<>();
        for (AirBody p : AirPockets.near(player.level(), player.blockPosition(), NEARBY_RANGE)) {
            if (!p.plot()) {
                continue;
            }
            long[] air = p.airCells();
            if (air.length == 0) {
                continue;
            }
            ships.add(p);
            cells.add(air);
            long h = air.length;
            for (long c : air) {
                h += it.unimi.dsi.fastutil.HashCommon.mix(c);
            }
            signature = signature * 31 + p.id() * 7L + h;
        }
        Long last = NEARBY_SIGNATURE.put(id, signature);
        if (last != null && last == signature) {
            return;
        }
        long[] anchors = new long[ships.size()];
        long[] origins = new long[ships.size()];
        long[][] shipCells = new long[ships.size()][];
        for (int k = 0; k < ships.size(); k++) {
            anchors[k] = ships.get(k).anchor().asLong();
            shipCells[k] = cells.get(k);
            origins[k] = origin(shipCells[k]);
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
            send(player, new NearbyShipRooms(new long[0], new long[0], new long[0][]));
            POCKET_SIGNATURE.remove(player.getUUID());
            send(player, NearbyPockets.none());
        }
    }

    public static void registerPayloads(RegisterPayloadHandlersEvent event) {
        assert event != null : "no event";
        assert Status.TYPE != null && RoomCells.TYPE != null : "payload types unset";
        event.registrar("1").optional().playToClient(Status.TYPE, Status.CODEC,
                (status, ctx) -> ctx.enqueueWork(() -> localSheltered = status.sheltered()));
        event.registrar("1").optional().playToClient(RoomCells.TYPE, RoomCells.CODEC,
                (room, ctx) -> ctx.enqueueWork(() -> clientRoom = room.cells().length == 0 ? ClientRoom.NONE
                        : new ClientRoom(new LongOpenHashSet(room.cells()), BlockPos.of(room.anchor()), room.plot(), null)));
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
    public static void send(ServerPlayer player, CustomPacketPayload payload) {
        if (player.connection.hasChannel(payload)) {
            PacketDistributor.sendToPlayer(player, payload);
        }
    }

    private AirtightSync() {}
}
