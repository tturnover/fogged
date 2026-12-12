package com.fogged.block;

import java.util.List;

import net.minecraft.core.BlockPos;

/** What pays for the air. */
public interface CompressorDrive {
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
