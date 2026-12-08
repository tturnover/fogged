package com.fogged.zone;

import java.util.ArrayList;
import java.util.List;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import io.netty.buffer.ByteBuf;

import net.minecraft.core.BlockPos;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/**
 * A zone being drawn with the zone wand, kept on the wand itself: the blocks clicked so far (as
 * {@link BlockPos#asLong}), the radius, and whether it clears the murk away or holds it down to the
 * lowest block clicked.
 */
public record ZoneDraft(List<Long> points, int radius, boolean clear) {

    /** The radii the wand steps through. */
    public static final int[] RADII = { 2, 4, 8, 16, 32, 64, 128 };
    /** The most points a draft holds. */
    public static final int MAX_POINTS = 64;

    public static final ZoneDraft EMPTY = new ZoneDraft(List.of(), 8, true);

    public static final Codec<ZoneDraft> CODEC = RecordCodecBuilder.create(i -> i.group(
            Codec.LONG.listOf().fieldOf("points").forGetter(ZoneDraft::points),
            Codec.INT.fieldOf("radius").forGetter(ZoneDraft::radius),
            Codec.BOOL.fieldOf("clear").forGetter(ZoneDraft::clear)).apply(i, ZoneDraft::new));

    public static final StreamCodec<ByteBuf, ZoneDraft> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_LONG.apply(ByteBufCodecs.list()), ZoneDraft::points,
            ByteBufCodecs.VAR_INT, ZoneDraft::radius,
            ByteBufCodecs.BOOL, ZoneDraft::clear,
            ZoneDraft::new);

    public ZoneDraft {
        points = List.copyOf(points);
    }

    public ZoneDraft withPoint(BlockPos pos) {
        if (points.size() >= MAX_POINTS) {
            return this;
        }
        List<Long> next = new ArrayList<>(points);
        next.add(pos.asLong());
        return new ZoneDraft(next, radius, clear);
    }

    public ZoneDraft withoutPoints() {
        return new ZoneDraft(List.of(), radius, clear);
    }

    /** The next radius up, back to the smallest after the largest. */
    public ZoneDraft nextRadius() {
        int next = RADII[0];
        for (int r : RADII) {
            if (r > radius) {
                next = r;
                break;
            }
        }
        return new ZoneDraft(points, next, clear);
    }

    public ZoneDraft toggleClear() {
        return new ZoneDraft(points, radius, !clear);
    }

    /** The shape so far: a circle about a lone point, a spline through several; null with none. */
    public ZoneShape shape() {
        if (points.isEmpty()) {
            return null;
        }
        if (points.size() == 1) {
            BlockPos p = BlockPos.of(points.get(0));
            return new ZoneShape.Circle(p.getX(), p.getZ(), radius);
        }
        List<Integer> xs = new ArrayList<>(), zs = new ArrayList<>();
        for (long l : points) {
            xs.add(BlockPos.getX(l));
            zs.add(BlockPos.getZ(l));
        }
        return new ZoneShape.Spline(xs, zs, radius);
    }

    /** The zone's floor: none ({@link MurkZone#CLEAR}), or the top of the lowest block clicked. */
    public int floor() {
        if (clear || points.isEmpty()) {
            return MurkZone.CLEAR;
        }
        int low = Integer.MAX_VALUE;
        for (long l : points) {
            low = Math.min(low, BlockPos.getY(l));
        }
        return low + 1;
    }
}
