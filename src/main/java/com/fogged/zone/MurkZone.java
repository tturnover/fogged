package com.fogged.zone;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

/**
 * A stretch of the world where the murk stands lower than everywhere else: over every column of
 * {@code shape} its top is {@code floor} (world Y), or, with {@link #CLEAR}, there is no murk there at all.
 * Where zones overlap the lowest floor wins, so overlapping shapes run together into one.
 *
 * @param id    the zone's number in its dimension ({@link MurkZones}); {@link #OWNED} for one a block holds
 */
public record MurkZone(int id, ZoneShape shape, int floor) {

    /** A floor that means no murk at any height. */
    public static final int CLEAR = Integer.MIN_VALUE;
    /** The id of a zone a block holds open while it stands, rather than one saved with the world. */
    public static final int OWNED = -1;

    public static final Codec<MurkZone> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.INT.fieldOf("id").forGetter(MurkZone::id),
            ZoneShape.CODEC.fieldOf("shape").forGetter(MurkZone::shape),
            Codec.INT.optionalFieldOf("floor", CLEAR).forGetter(MurkZone::floor)).apply(i, MurkZone::new));

    public boolean clear() {
        return floor == CLEAR;
    }
}
