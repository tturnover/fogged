package com.fogged.gametest;

import com.mojang.authlib.GameProfile;
import io.netty.channel.embedded.EmbeddedChannel;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.level.GameType;

/**
 * Stand-in players for game tests, one per name with a UUID made from that name. The same player comes
 * back every run (and is reused while still online), so the test world saves one file per test, not one per run.
 */
final class TestPlayers {
    private TestPlayers() {
    }

    /** The creative stand-in called {@code name} (16 characters at most) in the test's level. */
    static ServerPlayer join(GameTestHelper helper, String name) {
        assert name != null && !name.isEmpty() && name.length() <= 16;
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        PlayerList players = server.getPlayerList();
        UUID id = UUID.nameUUIDFromBytes(("fogged-gametest:" + name).getBytes(StandardCharsets.UTF_8));
        ServerPlayer online = players.getPlayer(id);
        if (online != null && online.level() == level) {
            return online;
        }
        if (online != null) {
            players.remove(online); // in another level from an earlier run: join again here
        }
        CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(id, name), false);
        ServerPlayer player = new ServerPlayer(server, level, cookie.gameProfile(), cookie.clientInformation());
        // As GameTestHelper's own mock: an embedded channel stands in for the network.
        Connection connection = new Connection(PacketFlow.SERVERBOUND);
        new EmbeddedChannel(connection);
        players.placeNewPlayer(connection, player, cookie);
        player.setGameMode(GameType.CREATIVE);
        return player;
    }
}
