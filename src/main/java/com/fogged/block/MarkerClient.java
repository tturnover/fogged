package com.fogged.block;

import com.fogged.registry.ModBlocks;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

/** The client's side of {@link MarkerBlock}: kept apart so the block itself never names a client class. */
public final class MarkerClient {

    private MarkerClient() {}

    /** Whether the player holds a marker block, so markers are shown. */
    static boolean holdingMarker() {
        LocalPlayer player = Minecraft.getInstance().player;
        if (player == null) {
            return false;
        }
        return player.isHolding(ModBlocks.FOG_CLEARING.get().asItem()) || player.isHolding(ModBlocks.FOG_DEPTH.get().asItem());
    }
}
