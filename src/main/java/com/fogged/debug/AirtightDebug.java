package com.fogged.debug;

import com.fogged.Fogged;
import com.fogged.air.AirBody;
import com.fogged.air.AirPockets;
import com.fogged.air.AirtightSync;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.fogged.block.AirCompressorCore;

import com.mojang.brigadier.builder.LiteralArgumentBuilder;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/**
 * /fogged airtight toggles a view of the air bodies for the player who runs it: while on, the server sends
 * them a Snapshot of nearby bodies, their state and leak path, whenever any change.
 */
@EventBusSubscriber(modid = Fogged.MODID)
public final class AirtightDebug {

    /** How far from the player a compressor may be for its room to be sent, in blocks. */
    private static final double RANGE = 96.0;
    /** Ticks between looks for a change; a pressurizing room changes every tick, so this throttles it. */
    private static final int INTERVAL = 5;
    /** Cells sent per room at most, so a debug packet can never be the one that is too big. */
    private static final int MAX_CELLS = 65_536;

    /**
     * One body as the debug view sees it: a cell of it, a compressor state for its colour, its size and
     * the room its air fills, in blocks. Cells and the leak path are packed block positions.
     */
    public record Room(long anchor, int state, int volume, int capacity, long[] cells, long[] leak) {
        static Room read(FriendlyByteBuf buf) {
            return new Room(buf.readLong(), buf.readVarInt(), buf.readVarInt(), buf.readVarInt(),
                    buf.readLongArray(), buf.readLongArray());
        }

        void write(FriendlyByteBuf buf) {
            buf.writeLong(anchor);
            buf.writeVarInt(state);
            buf.writeVarInt(volume);
            buf.writeVarInt(capacity);
            buf.writeLongArray(cells);
            buf.writeLongArray(leak);
        }
    }

    /** Every room near the player; an empty one clears the view. */
    public record Snapshot(List<Room> rooms) implements CustomPacketPayload {
        public static final Type<Snapshot> TYPE =
                new Type<>(ResourceLocation.fromNamespaceAndPath(Fogged.MODID, "airtight_debug"));
        public static final StreamCodec<RegistryFriendlyByteBuf, Snapshot> CODEC = StreamCodec.of(
                (buf, snap) -> {
                    buf.writeVarInt(snap.rooms.size());
                    for (Room r : snap.rooms) {
                        r.write(buf);
                    }
                },
                buf -> {
                    int n = buf.readVarInt();
                    List<Room> rooms = new ArrayList<>(n);
                    for (int i = 0; i < n; i++) {
                        rooms.add(Room.read(buf));
                    }
                    return new Snapshot(rooms);
                });

        @Override
        public Type<? extends CustomPacketPayload> type() {
            return TYPE;
        }
    }

    // Who has the view on, and a fingerprint of what each was last sent, to send only on a change.
    private static final Set<UUID> WATCHING = ConcurrentHashMap.newKeySet();
    private static final Map<UUID, Long> LAST_SENT = new ConcurrentHashMap<>();

    /** {@code /fogged airtight}: toggle the view for the running player. Needs permission level 2. */
    public static LiteralArgumentBuilder<CommandSourceStack> command() {
        assert RANGE > 0 : "range " + RANGE;
        assert WATCHING != null : "no watch set";
        return Commands.literal("airtight")
                .requires(src -> src.hasPermission(2))
                .executes(ctx -> {
                    ServerPlayer player = ctx.getSource().getPlayerOrException();
                    boolean on = WATCHING.add(player.getUUID());
                    if (!on) {
                        WATCHING.remove(player.getUUID());
                        LAST_SENT.remove(player.getUUID());
                        AirtightSync.send(player, new Snapshot(List.of()));
                    }
                    ctx.getSource().sendSuccess(() -> Component.literal(on
                            ? "Airtight debug view on: the air of each body near you -- green full, yellow not full, red going out (and the way it goes)."
                            : "Airtight debug view off."), false);
                    return 1;
                });
    }

    @SubscribeEvent
    static void onServerTick(ServerTickEvent.Post event) {
        if (WATCHING.isEmpty() || event.getServer().getTickCount() % INTERVAL != 0) {
            return;
        }
        net.minecraft.server.players.PlayerList players = event.getServer().getPlayerList();
        for (UUID id : WATCHING) {
            ServerPlayer player = players.getPlayer(id);
            if (player == null) {
                continue;
            }
            List<Room> rooms = new ArrayList<>();
            ResourceLocation dim = player.level().dimension().location();
            long print = dim.hashCode();
            for (AirBody p : AirPockets.near(player.level(), player.blockPosition(), RANGE)) {
                long[] cells = p.airCells();
                if (cells.length > MAX_CELLS) {
                    cells = java.util.Arrays.copyOf(cells, MAX_CELLS);
                }
                long[] leak = p.leaking() ? p.leakPath() : new long[0];
                // Coloured as a compressor's state would be: going, full, or not full.
                int state = (p.leaking() ? AirCompressorCore.State.LEAK
                        : p.fullness() >= 0.999 ? AirCompressorCore.State.SEALED
                        : AirCompressorCore.State.PRESSURIZING).ordinal();
                int volume = p.cells().size();
                int air = (int) Math.round(p.airVolume());
                rooms.add(new Room(p.anchor().asLong(), state, volume, air, cells, leak));
                print = print * 31 + p.id();
                print = print * 31 + state;
                print = print * 31 + volume;
                print = print * 31 + air;
                print = print * 31 + cells.length;
                print = print * 31 + java.util.Arrays.hashCode(leak);
            }
            Long last = LAST_SENT.put(id, print);
            if (last == null || last != print) {
                AirtightSync.send(player, new Snapshot(rooms));
            }
        }
    }

    // A player who left stops watching; one who changes dimension is re-sent from scratch.
    @SubscribeEvent
    static void onLogout(PlayerEvent.PlayerLoggedOutEvent event) {
        WATCHING.remove(event.getEntity().getUUID());
        LAST_SENT.remove(event.getEntity().getUUID());
    }

    @SubscribeEvent
    static void onChangeDimension(PlayerEvent.PlayerChangedDimensionEvent event) {
        LAST_SENT.remove(event.getEntity().getUUID());
    }

    /** Registered from {@link Fogged}: the client handler lives in {@code AirtightDebugRenderer}. */
    public static void registerPayloads(RegisterPayloadHandlersEvent event) {
        event.registrar("1").optional().playToClient(Snapshot.TYPE, Snapshot.CODEC,
                (snap, ctx) -> ctx.enqueueWork(() -> ClientHook.accept(snap)));
    }

    /**
     * Indirection to the client renderer, so this class loads on a dedicated server without naming a
     * client class: the handler only ever runs on a client.
     */
    static final class ClientHook {
        private static volatile java.util.function.Consumer<Snapshot> sink = snap -> {};

        static void setSink(java.util.function.Consumer<Snapshot> to) {
            assert to != null;
            if (to != null) {
                sink = to;
            }
        }

        static void accept(Snapshot snap) {
            sink.accept(snap);
        }
    }

    private AirtightDebug() {}
}
