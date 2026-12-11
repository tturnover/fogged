package com.fogged.murk;

import com.fogged.Config;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.world.level.Level;

import static com.fogged.Config.synced;

/**
 * The open murk's height over time: the configured schedule (planeHeightSchedule, a height per day,
 * optionally cycling) plus the offset that eases between noon and midnight, snapped to a quarter block.
 * {@link MurkField#openSurface} is the only thing most code needs; this is where it comes from.
 *
 * <p>The schedule's heights are what the config lists. The surface itself sits {@link #SURFACE_OFFSET}
 * under them, so the plane never lies on the eighth-block grid the game builds its thin blocks on.
 */
public final class MurkSchedule {

    private MurkSchedule() {}

    // -7/16 exactly, which puts the surface half a snow layer off the eighth-block grid the game builds
    // its thin blocks on: a snow layer's top, a slab's, a carpet's. -0.38 left the plane 0.005 under the
    // top of five-layer snow, close enough that the two fought for the same pixels.
    private static final double SURFACE_OFFSET = -7.0 / 16.0;

    private static final int TICKS_PER_DAY = 24000;
    private static final int NOON_TICK = 6000; // dayTime 0 = sunrise (06:00), so noon is 6000 ticks in

    // The scheduled height snaps to this step, so the plane rests at a fixed Y between steps instead of
    // drifting sub-block (and z-fighting) as the schedule and the offset move.
    private static final double HEIGHT_STEP = 0.25;

    // One-entry memo: the surface depends only on the level's day-time, but it is asked for every entity
    // every tick and for many blocks in the scour sweep, so a tick's calls collapse to one computation.
    private static Level cachedLevel;
    private static long cachedDayTime = Long.MIN_VALUE;
    private static double cachedSurface;

    /** World Y of the open surface in {@code level} now. */
    public static double surface(Level level) {
        long dayTime = level.getDayTime();
        if (level == cachedLevel && dayTime == cachedDayTime) {
            return cachedSurface;
        }
        double result = surfaceAt(dayTime);
        cachedLevel = level;
        cachedDayTime = dayTime;
        cachedSurface = result;
        return result;
    }

    /** World Y of the open surface at world day-time {@code dayTime}. */
    public static double surfaceAt(long dayTime) {
        double day = (double) dayTime / TICKS_PER_DAY;
        int timeOfDay = (int) Math.floorMod(dayTime, TICKS_PER_DAY);
        double raw = scheduledHeight(day) + overdayOffset(timeOfDay);
        return Math.round(raw / HEIGHT_STEP) * HEIGHT_STEP + SURFACE_OFFSET;
    }

    /**
     * The highest the schedule ever puts the murk, in the schedule's own heights (the surface lies
     * {@link #SURFACE_OFFSET} under it): the tallest listed height plus the larger of the two overday
     * offsets. The murk's high-water mark, which the karst towers are sized against.
     *
     * <p>Deliberately independent of the world clock. Worldgen happens once, whenever a chunk is first
     * reached, so sizing towers against the current height would make them depend on how far into the
     * game the player was when they walked that way; against the peak, every group is cut to one line.
     */
    public static double peakHeight() {
        ensureSchedule();
        double peak = Double.NEGATIVE_INFINITY;
        for (double h : schedHeights) {
            peak = Math.max(peak, h);
        }
        if (peak == Double.NEGATIVE_INFINITY) {
            peak = 0.0; // empty schedule: scheduledHeight falls back the same way
        }
        return peak + Math.max(synced(Config.OVERDAY_OFFSET_NOON), synced(Config.OVERDAY_OFFSET_MIDNIGHT));
    }

    /** Drop the memo: the server's synced schedule may differ from what it was worked out with. */
    public static void forget() {
        cachedLevel = null;
    }

    // Linear interpolation of the day -> height schedule, clamped flat outside the listed range.
    private static double scheduledHeight(double day) {
        ensureSchedule();
        double[] days = schedDays;
        double[] heights = schedHeights;
        if (days.length == 0) {
            return 0.0;
        }
        // Cycle mode: fold the day count into a triangle wave over [first, last] so the height
        // ping-pongs instead of holding flat. The folded day stays in range for the interpolation below.
        if (synced(Config.PLANE_HEIGHT_CYCLE) && days.length >= 2) {
            double lo = days[0];
            double span = days[days.length - 1] - lo;
            if (span > 0.0) {
                double period = 2.0 * span;
                double m = (day - lo) - period * Math.floor((day - lo) / period); // mod, in [0, period)
                day = lo + (m <= span ? m : period - m);                          // reflect second half
            }
        }
        if (day <= days[0]) {
            return heights[0];
        }
        int last = days.length - 1;
        if (day >= days[last]) {
            return heights[last];
        }
        for (int i = 0; i < last; i++) {
            if (day <= days[i + 1]) {
                double t = (day - days[i]) / (days[i + 1] - days[i]);
                return heights[i] + t * (heights[i + 1] - heights[i]);
            }
        }
        return heights[last];
    }

    // Offset eased from the noon value to the midnight value and back over one day.
    private static double overdayOffset(int timeOfDay) {
        double min = synced(Config.OVERDAY_OFFSET_NOON);
        double max = synced(Config.OVERDAY_OFFSET_MIDNIGHT);
        // f = 0 at noon (6000), 1 at midnight (18000); smooth cosine in between.
        double f = (1.0 - Math.cos(2.0 * Math.PI * (timeOfDay - NOON_TICK) / TICKS_PER_DAY)) / 2.0;
        return min + (max - min) * f;
    }

    // Parsed schedule, sorted ascending by day. Re-parsed when the underlying list changes.
    private static List<? extends String> cachedScheduleRaw;
    private static double[] schedDays = new double[0];
    private static double[] schedHeights = new double[0];

    private static void ensureSchedule() {
        List<? extends String> raw = synced(Config.PLANE_HEIGHT_SCHEDULE);
        if (raw == cachedScheduleRaw) {
            return;
        }
        cachedScheduleRaw = raw;
        List<double[]> entries = new ArrayList<>();
        for (String s : raw) {
            double[] parsed = parse(s);
            if (parsed != null) {
                entries.add(parsed);
            }
        }
        entries.sort((a, b) -> Double.compare(a[0], b[0]));
        schedDays = new double[entries.size()];
        schedHeights = new double[entries.size()];
        for (int i = 0; i < entries.size(); i++) {
            schedDays[i] = entries.get(i)[0];
            schedHeights[i] = entries.get(i)[1];
        }
    }

    // Parses one "day=height" entry into {day, height}, or null if malformed.
    public static double[] parse(String entry) {
        int eq = entry.indexOf('=');
        if (eq < 0) {
            return null;
        }
        try {
            return new double[] {
                    Double.parseDouble(entry.substring(0, eq).trim()),
                    Double.parseDouble(entry.substring(eq + 1).trim()) };
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
