package com.fogged.zone;

import com.fogged.Config;
import com.fogged.WorldgenConfig;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentHashMap;

import com.google.common.hash.Hashing;

import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;

/**
 * The world's own MurkZones, rare craters and gorges: one at most per CLEARING_SPACING cell, decided by seed
 * and cell alone. Nothing is saved and only a hash of the seed (salt) is sent.
 */
public final class Clearings {

    private Clearings() {}

    /** The id every clearing carries: none of them is saved. */
    public static final int ID = -2;

    private record Params(boolean on, int spacing, double chance, int minR, int maxR, double gorge, double open, int floor) {
        static Params read() {
            int spacing = Config.synced(WorldgenConfig.CLEARING_SPACING);
            int maxR = Math.max(1, Math.min(Config.synced(WorldgenConfig.CLEARING_MAX_RADIUS), spacing / 4));
            int minR = Math.min(Config.synced(WorldgenConfig.CLEARING_MIN_RADIUS), maxR);
            return new Params(Config.synced(WorldgenConfig.CLEARINGS), spacing, Config.synced(WorldgenConfig.CLEARING_CHANCE), minR, maxR,
                    Config.synced(WorldgenConfig.CLEARING_GORGE_CHANCE), Config.synced(WorldgenConfig.CLEARING_OPEN_CHANCE),
                    Config.synced(WorldgenConfig.CLEARING_FLOOR));
        }
    }

    private static volatile Params params;
    private static volatile long paramsAt = Long.MIN_VALUE;

    // Each cell's clearing (or none) under the salt and params it was made with.
    private record Key(long salt, Params params, int cx, int cz) {}

    private static final Map<Key, Optional<MurkZone>> CACHE = new ConcurrentHashMap<>();
    private static final Map<ResourceKey<Level>, Long> SERVER_SALT = new ConcurrentHashMap<>();
    private static final Map<ResourceKey<Level>, Long> CLIENT_SALT = new ConcurrentHashMap<>();

    private static Params params() {
        long now = System.nanoTime();
        Params p = params;
        if (p == null || now - paramsAt > 1_000_000_000L) {
            p = Params.read();
            params = p;
            paramsAt = now;
        }
        return p;
    }

    /**
     * The number the clearings of {@code level}'s dimension are laid out from: a hash of the world seed
     * and the dimension on the server, what the server sent on the client; 0 where none is known yet.
     */
    public static long salt(Level level) {
        if (level instanceof ServerLevel server) {
            return SERVER_SALT.computeIfAbsent(level.dimension(), k -> Hashing.sha256().newHasher()
                    .putLong(server.getSeed()).putString(k.location().toString(), StandardCharsets.UTF_8)
                    .putString("fogged:clearings", StandardCharsets.UTF_8).hash().asLong() | 1L);
        }
        return CLIENT_SALT.getOrDefault(level.dimension(), 0L);
    }

    static void setClientSalt(ResourceKey<Level> dim, long salt) {
        CLIENT_SALT.put(dim, salt);
    }

    static void clearClient() {
        CLIENT_SALT.clear();
    }

    /** The clearing over the block column {@code x}, {@code z}'s cell, or null; whether it covers the column is the shape's to say. */
    public static MurkZone at(Level level, int x, int z) {
        Params p = params();
        if (!p.on() || p.chance() <= 0.0) {
            return null;
        }
        long salt = salt(level);
        return salt == 0L ? null : inCell(salt, p, Math.floorDiv(x, p.spacing()), Math.floorDiv(z, p.spacing()));
    }

    /** Every clearing whose cell meets the columns {@code minX}..{@code maxX}, {@code minZ}..{@code maxZ}. */
    public static List<MurkZone> near(Level level, int minX, int minZ, int maxX, int maxZ) {
        assert level != null : "clearings without a level";
        Params p = params();
        long salt = salt(level);
        List<MurkZone> out = new ArrayList<>();
        if (!p.on() || p.chance() <= 0.0 || salt == 0L) {
            return out;
        }
        for (int cz = Math.floorDiv(minZ, p.spacing()); cz <= Math.floorDiv(maxZ, p.spacing()); cz++) {
            for (int cx = Math.floorDiv(minX, p.spacing()); cx <= Math.floorDiv(maxX, p.spacing()); cx++) {
                MurkZone z = inCell(salt, p, cx, cz);
                if (z != null) {
                    out.add(z);
                }
            }
        }
        return out;
    }

    /** The edge of a clearing's cell now, in blocks. */
    public static int spacing() {
        return params().spacing();
    }

    private static MurkZone inCell(long salt, Params p, int cx, int cz) {
        assert p != null : "cell without params";
        assert CACHE.size() < 1 << 20 : "clearing cache grew unbounded";
        Key key = new Key(salt, p, cx, cz);
        Optional<MurkZone> hit = CACHE.get(key);
        if (hit == null) {
            if (CACHE.size() > 16_384) {
                CACHE.clear();
            }
            hit = Optional.ofNullable(make(salt, p, cx, cz));
            CACHE.put(key, hit);
        }
        return hit.orElse(null);
    }

    // The clearing in cell cx, cz, laid out from nothing but the salt, the params and the cell.
    private static MurkZone make(long salt, Params p, int cx, int cz) {
        assert p != null : "make without params";
        SplittableRandom r = new SplittableRandom(salt ^ (cx * 0x9E3779B97F4A7C15L) ^ (cz * 0xC2B2AE3D27D4EB4FL));
        if (r.nextDouble() >= p.chance()) {
            return null;
        }
        double radius = p.minR() + r.nextDouble() * (p.maxR() - p.minR());
        int floor = r.nextDouble() < p.open() ? MurkZone.CLEAR : p.floor();
        int s = p.spacing();
        int margin = (int) Math.ceil(radius) + 2;
        int x0 = cx * s, z0 = cz * s;
        int lo = margin, hi = Math.max(margin, s - 1 - margin);
        ZoneShape shape;
        if (r.nextDouble() < p.gorge()) {
            // A gorge: a meandering line across part of the cell, narrower than a crater.
            double width = Math.max(p.minR(), radius * 0.5);
            margin = (int) Math.ceil(width) + 2;
            lo = margin;
            hi = Math.max(margin, s - 1 - margin);
            double x = lo + r.nextDouble() * (hi - lo), z = lo + r.nextDouble() * (hi - lo);
            double heading = r.nextDouble() * Math.PI * 2.0;
            double step = s / 10.0;
            int points = 4 + r.nextInt(4);
            List<Integer> xs = new ArrayList<>(), zs = new ArrayList<>();
            for (int i = 0; i < points; i++) {
                xs.add(x0 + (int) Math.round(x));
                zs.add(z0 + (int) Math.round(z));
                heading += (r.nextDouble() - 0.5) * 1.4;
                double nx = x + Math.cos(heading) * step, nz = z + Math.sin(heading) * step;
                if (nx < lo || nx > hi || nz < lo || nz > hi) {
                    heading += Math.PI; // turn back from the cell's edge
                    nx = Math.clamp(x + Math.cos(heading) * step, lo, hi);
                    nz = Math.clamp(z + Math.sin(heading) * step, lo, hi);
                }
                x = nx;
                z = nz;
            }
            shape = new ZoneShape.Spline(xs, zs, width);
        } else {
            int x = lo + r.nextInt(hi - lo + 1), z = lo + r.nextInt(hi - lo + 1);
            shape = new ZoneShape.Circle(x0 + x, z0 + z, radius);
        }
        return new MurkZone(ID, shape, floor);
    }
}
