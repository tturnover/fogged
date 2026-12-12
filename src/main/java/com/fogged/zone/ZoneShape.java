package com.fogged.zone;

import java.util.List;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;

/**
 * The ground plan of a {@link MurkZone}: which block columns it covers. Columns are tested by their
 * integer coordinates, so every shape cuts the murk on the block grid.
 */
public sealed interface ZoneShape permits ZoneShape.Circle, ZoneShape.Box, ZoneShape.Spline {

    /** Whether the block column {@code x}, {@code z} is in the shape. */
    boolean contains(int x, int z);

    /** The shape's bounds, in block columns, inclusive. */
    int minX();

    int minZ();

    int maxX();

    int maxZ();

    /** The column in the shape nearest {@code x}, {@code z}, as {x, z} (its middle). */
    double[] nearest(double x, double z);

    String type();

    Codec<ZoneShape> CODEC = Codec.STRING.dispatch("type", ZoneShape::type, t -> switch (t) {
        case "circle" -> Circle.MAP_CODEC;
        case "box" -> Box.MAP_CODEC;
        case "spline" -> Spline.MAP_CODEC;
        default -> throw new IllegalArgumentException("unknown zone shape " + t);
    });

    /** Every column whose offset from the middle one is within {@code radius}. */
    record Circle(int x, int z, double radius) implements ZoneShape {
        static final MapCodec<Circle> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                Codec.INT.fieldOf("x").forGetter(Circle::x),
                Codec.INT.fieldOf("z").forGetter(Circle::z),
                Codec.DOUBLE.fieldOf("radius").forGetter(Circle::radius)).apply(i, Circle::new));

        @Override
        public boolean contains(int cx, int cz) {
            long dx = cx - x, dz = cz - z;
            return dx * dx + dz * dz <= radius * radius;
        }

        @Override
        public int minX() {
            return x - (int) Math.floor(radius);
        }

        @Override
        public int minZ() {
            return z - (int) Math.floor(radius);
        }

        @Override
        public int maxX() {
            return x + (int) Math.floor(radius);
        }

        @Override
        public int maxZ() {
            return z + (int) Math.floor(radius);
        }

        @Override
        public double[] nearest(double px, double pz) {
            return new double[] { x + 0.5, z + 0.5 };
        }

        @Override
        public String type() {
            return "circle";
        }
    }

    /** Every column from one corner to the other, both included. */
    record Box(int minX, int minZ, int maxX, int maxZ) implements ZoneShape {
        static final MapCodec<Box> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                Codec.INT.fieldOf("min_x").forGetter(Box::minX),
                Codec.INT.fieldOf("min_z").forGetter(Box::minZ),
                Codec.INT.fieldOf("max_x").forGetter(Box::maxX),
                Codec.INT.fieldOf("max_z").forGetter(Box::maxZ)).apply(i, Box::of));

        /** A box between any two corners. */
        public static Box of(int x1, int z1, int x2, int z2) {
            return new Box(Math.min(x1, x2), Math.min(z1, z2), Math.max(x1, x2), Math.max(z1, z2));
        }

        @Override
        public boolean contains(int x, int z) {
            return x >= minX && x <= maxX && z >= minZ && z <= maxZ;
        }

        @Override
        public double[] nearest(double x, double z) {
            return new double[] { Math.clamp(Math.floor(x), minX, maxX) + 0.5, Math.clamp(Math.floor(z), minZ, maxZ) + 0.5 };
        }

        @Override
        public String type() {
            return "box";
        }
    }

    /**
     * Every column within {@code radius} of a smooth curve through {@code points} (Catmull-Rom), as a
     * river or a road of clear air. One point is a circle.
     */
    final class Spline implements ZoneShape {
        static final MapCodec<Spline> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
                Codec.INT.listOf().fieldOf("xs").forGetter(Spline::xs),
                Codec.INT.listOf().fieldOf("zs").forGetter(Spline::zs),
                Codec.DOUBLE.fieldOf("radius").forGetter(Spline::radius)).apply(i, Spline::new));

        /** Curve samples per block of a segment's length. */
        private static final double SAMPLES_PER_BLOCK = 2.0;
        /** Edge of a cell of the segment index, as a shift. */
        private static final int CELL = 4;

        private final List<Integer> xs;
        private final List<Integer> zs;
        private final double radius;
        // The curve as a polyline, and which of its segments come near each 16-block cell.
        private final double[] px;
        private final double[] pz;
        private final Long2ObjectOpenHashMap<int[]> cells = new Long2ObjectOpenHashMap<>();
        private final int minX, minZ, maxX, maxZ;

        public Spline(List<Integer> xs, List<Integer> zs, double radius) {
            assert radius >= 0.0 : "negative radius";
            if (xs.isEmpty() || xs.size() != zs.size()) {
                throw new IllegalArgumentException("a spline needs as many x as z, and at least one point");
            }
            this.xs = List.copyOf(xs);
            this.zs = List.copyOf(zs);
            this.radius = radius;
            int n = xs.size();
            java.util.List<double[]> line = new java.util.ArrayList<>();
            line.add(new double[] { xs.get(0), zs.get(0) });
            for (int s = 0; s + 1 < n; s++) {
                double x0 = xs.get(Math.max(s - 1, 0)), z0 = zs.get(Math.max(s - 1, 0));
                double x1 = xs.get(s), z1 = zs.get(s);
                double x2 = xs.get(s + 1), z2 = zs.get(s + 1);
                double x3 = xs.get(Math.min(s + 2, n - 1)), z3 = zs.get(Math.min(s + 2, n - 1));
                int steps = Math.max(1, (int) Math.ceil(Math.hypot(x2 - x1, z2 - z1) * SAMPLES_PER_BLOCK));
                for (int k = 1; k <= steps; k++) {
                    double t = (double) k / steps;
                    line.add(new double[] { catmull(x0, x1, x2, x3, t), catmull(z0, z1, z2, z3, t) });
                }
            }
            px = new double[line.size()];
            pz = new double[line.size()];
            double lx = Double.MAX_VALUE, lz = Double.MAX_VALUE, hx = -Double.MAX_VALUE, hz = -Double.MAX_VALUE;
            for (int k = 0; k < line.size(); k++) {
                px[k] = line.get(k)[0];
                pz[k] = line.get(k)[1];
                lx = Math.min(lx, px[k]);
                lz = Math.min(lz, pz[k]);
                hx = Math.max(hx, px[k]);
                hz = Math.max(hz, pz[k]);
            }
            minX = (int) Math.floor(lx - radius);
            minZ = (int) Math.floor(lz - radius);
            maxX = (int) Math.ceil(hx + radius);
            maxZ = (int) Math.ceil(hz + radius);
            // Index the segments (a lone point is a segment from itself to itself) by the cells their box,
            // grown by the radius, touches.
            Long2ObjectOpenHashMap<IntArrayList> build = new Long2ObjectOpenHashMap<>();
            int segs = Math.max(1, px.length - 1);
            for (int k = 0; k < segs; k++) {
                int b = Math.min(k + 1, px.length - 1);
                int cx0 = (int) Math.floor(Math.min(px[k], px[b]) - radius) >> CELL;
                int cx1 = (int) Math.floor(Math.max(px[k], px[b]) + radius) >> CELL;
                int cz0 = (int) Math.floor(Math.min(pz[k], pz[b]) - radius) >> CELL;
                int cz1 = (int) Math.floor(Math.max(pz[k], pz[b]) + radius) >> CELL;
                for (int cz = cz0; cz <= cz1; cz++) {
                    for (int cx = cx0; cx <= cx1; cx++) {
                        build.computeIfAbsent(cellKey(cx, cz), q -> new IntArrayList()).add(k);
                    }
                }
            }
            for (it.unimi.dsi.fastutil.longs.Long2ObjectMap.Entry<IntArrayList> e : build.long2ObjectEntrySet()) {
                cells.put(e.getLongKey(), e.getValue().toIntArray());
            }
        }

        private static double catmull(double p0, double p1, double p2, double p3, double t) {
            double t2 = t * t, t3 = t2 * t;
            return 0.5 * (2 * p1 + (-p0 + p2) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t2 + (-p0 + 3 * p1 - 3 * p2 + p3) * t3);
        }

        private static long cellKey(int cx, int cz) {
            return ((long) cx << 32) ^ (cz & 0xFFFFFFFFL);
        }

        public List<Integer> xs() {
            return xs;
        }

        public List<Integer> zs() {
            return zs;
        }

        /** The curve as a polyline, sampled about two points a block: x and z of each point. */
        public double[] lineX() {
            return px.clone();
        }

        public double[] lineZ() {
            return pz.clone();
        }

        public double radius() {
            return radius;
        }

        @Override
        public boolean contains(int x, int z) {
            if (x < minX || x > maxX || z < minZ || z > maxZ) {
                return false;
            }
            int[] segs = cells.get(cellKey(x >> CELL, z >> CELL));
            if (segs == null) {
                return false;
            }
            double r2 = radius * radius;
            for (int k : segs) {
                if (distSqr(k, x, z) <= r2) {
                    return true;
                }
            }
            return false;
        }

        // Squared distance from x, z to segment k.
        private double distSqr(int k, double x, double z) {
            int b = Math.min(k + 1, px.length - 1);
            double ax = px[k], az = pz[k], dx = px[b] - ax, dz = pz[b] - az;
            double len = dx * dx + dz * dz;
            double t = len <= 0.0 ? 0.0 : Math.clamp(((x - ax) * dx + (z - az) * dz) / len, 0.0, 1.0);
            double ex = ax + dx * t - x, ez = az + dz * t - z;
            return ex * ex + ez * ez;
        }

        @Override
        public double[] nearest(double x, double z) {
            assert Double.isFinite(x) && Double.isFinite(z) : "point off the map";
            assert px.length > 0 : "a spline of no points";
            int best = 0;
            double bestD = Double.MAX_VALUE;
            for (int k = 0; k < px.length; k++) {
                double d = (px[k] - x) * (px[k] - x) + (pz[k] - z) * (pz[k] - z);
                if (d < bestD) {
                    bestD = d;
                    best = k;
                }
            }
            return new double[] { Math.floor(px[best]) + 0.5, Math.floor(pz[best]) + 0.5 };
        }

        @Override
        public int minX() {
            return minX;
        }

        @Override
        public int minZ() {
            return minZ;
        }

        @Override
        public int maxX() {
            return maxX;
        }

        @Override
        public int maxZ() {
            return maxZ;
        }

        @Override
        public String type() {
            return "spline";
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Spline s && s.radius == radius && s.xs.equals(xs) && s.zs.equals(zs);
        }

        @Override
        public int hashCode() {
            return (xs.hashCode() * 31 + zs.hashCode()) * 31 + Double.hashCode(radius);
        }
    }
}
