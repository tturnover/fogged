package com.fogged.air;

import com.fogged.murk.MurkField;
import com.fogged.Config;
import com.fogged.AirConfig;
import com.fogged.compat.SableCompatibility;
import com.fogged.compat.SableFrames;
import com.fogged.murk.PlaneSensor;
import java.util.ArrayList;
import java.util.List;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import static com.fogged.air.AirPockets.*;
import static com.fogged.air.AirPocketSearch.*;
import static com.fogged.air.AirPocketReshape.*;
import static com.fogged.air.AirPocketsSaved.*;
import static com.fogged.air.AirPocketMeasure.*;
import static com.fogged.air.AirPocketDebug.*;

/** Air pocket pressure: how much air a pocket holds at its waterline, pumping, squeezing, and leaks through open faces. */
public final class AirPocketPressure {
    private AirPocketPressure() {
    }

    /** How much more air {@code p} takes before it bubbles out, in blocks at the surface's pressure. */
    public static double headroom(Level level, AirBody p) {
        return Math.max(0.0, limit(p, surfaceFor(level, p)) - p.air);
    }

    /**
     * Pump up to {@code blocks} of air into {@code p}, at the surface's pressure; returns how much it
     * took. It takes none past what fills it down to its lip -- the rest would bubble straight out.
     */
    public static double pump(Level level, AirBody p, double blocks) {
        Dim dim = DIMS.get(level.dimension());
        if (dim == null || dim.byId.get(p.id) != p || blocks <= 0.0) {
            return 0.0;
        }
        double s = surfaceFor(level, p);
        double take = Math.min(blocks, Math.max(0.0, limit(p, s) - p.air));
        if (take <= 0.0) {
            return 0.0;
        }
        double was = p.line;
        p.air += take;
        settle(p, s);
        if (was != p.line) {
            dim.version++;
        }
        dirty(dim);
        return take;
    }

    // The most air `p` holds: full down to its lip -- or, sealed, all of it. One whose air is all going
    // holds no more than it has.
    static double limit(AirBody p, double s) {
        if (p.drains()) {
            return p.air;
        }
        return airFor(p, p.sealed() ? p.bottom : Math.max(p.lip, p.bottom), s);
    }

    static void resqueeze(ServerLevel level, Dim dim) {
        assert level != null && dim != null : "resqueeze without a dimension";
        List<AirBody> gone = new ArrayList<>();
        for (AirBody p : dim.byId.values()) {
            double surface = surfaceFor(level, p);
            if (Double.isNaN(surface) || Math.abs(surface - p.pressedBy) < SQUEEZE_STEP) {
                continue; // no murk on it, or no deeper or shallower than it was by enough to matter
            }
            p.pressedBy = surface;
            if (p.sealed() || p.drains() ? p.bottom >= surface : p.lip > surface) {
                gone.add(p);
                continue;
            }
            double was = p.line;
            double had = p.air;
            settle(p, surface);
            if (!p.sealed() && p.line < was) {
                p.air = airFor(p, was, surface);
                p.line = was;
            }
            if (was != p.line) {
                dim.version++;
            }
            if (had != p.air) {
                dirty(dim);
            }
        }
        for (AirBody p : gone) {
            remove(dim, p);
        }
    }

    // How many of the space's open faces onto the murk its air reaches, from a cell over its line onto one
    // under the murk's top. Counted once a body leaks, as its space is fixed for its life.
    /** Blocks of air a second {@code p} is losing through its holes now; 0 when it is not leaking. */
    public static double leakRate(Level level, AirBody p) {
        return p.leaking() ? AirConfig.AIR_LEAK_RATE.get() * Math.max(1, holeFaces(level, p)) : 0.0;
    }

    static int holeFaces(Level level, AirBody p) {
        if (p.holeY == null) {
            it.unimi.dsi.fastutil.ints.IntArrayList ys = new it.unimi.dsi.fastutil.ints.IntArrayList();
            BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
            BlockPos.MutableBlockPos n = new BlockPos.MutableBlockPos();
            // The other frames that help wall it in -- a ship's room roofed by another ship, a room in the
            // world closed by a hull -- as the fill asks them (AirFill.Others.blocks).
            AirFill.Others others = p.foreign && SABLE
                    ? com.fogged.compat.SableFrames.frames(level, List.of(new AirFill.Seed(p.anchor, Direction.UP)), p.cells.size())
                    : null;
            for (it.unimi.dsi.fastutil.longs.LongIterator cIt = p.cells.iterator(); cIt.hasNext();) {
                long c = cIt.nextLong();
                at.set(c);
                for (Direction d : DIRECTIONS) {
                    n.setWithOffset(at, d);
                    if (p.cells.contains(n.asLong())) {
                        continue;
                    }
                    if (!level.isLoaded(n) || AirFillFaces.closes(level, n, level.getBlockState(n), d.getOpposite())
                            || AirFillFaces.closes(level, at, level.getBlockState(at), d)
                            || others != null && others.blocks(at, n)) {
                        continue;
                    }
                    ys.add(at.getY());
                    p.holeTo.add(n.asLong());
                }
            }
            p.holeY = ys.toIntArray(); // the height of each face's own cell; holeTo, the cell it opens onto
        }
        if (!fogged(level)) {
            return 0;
        }
        int line = Mth.floor(p.line);
        int count = 0;
        BlockPos.MutableBlockPos n = new BlockPos.MutableBlockPos();
        for (int i = 0; i < p.holeY.length; i++) {
            if (p.holeY[i] < line) {
                continue; // under the air line: murk on both sides already
            }
            // Under the murk's top there, as AirFill asks it of each cell's centre: above it is clean air,
            // the room's shape, never a way out.
            n.set(p.holeTo.getLong(i));
            Vec3 c = p.plot ? PlaneSensor.worldCenter(level, n) : Vec3.atCenterOf(n);
            if (c != null && c.y < MurkField.surface(level, c.x, c.z)) {
                count++;
            }
        }
        return count;
    }

    // Air going out of every body whose air reaches below its way out, a little each tick, until its
    // line is up at the hole -- or, open in its roof, until it has all gone. What it reached under the
    // hole is no longer its space once the line is over it.
    static void leak(ServerLevel level, Dim dim) {
        assert level != null && dim != null : "leak without a dimension";
        double perFace = AirConfig.AIR_LEAK_RATE.get() / 20.0;
        List<AirBody> gone = null;
        List<AirBody> trim = null;
        for (AirBody p : dim.byId.values()) {
            if (!p.leaking()) {
                continue;
            }
            double s = surfaceFor(level, p);
            double least = least(p, s);
            double floor = p.drains() ? least : Math.max(least, airFor(p, p.lip, s));
            double was = p.line;
            // The bigger the hole, the faster it goes: as much again for every open face its air reaches.
            double rate = perFace * Math.max(1, holeFaces(level, p));
            p.air = Math.max(floor, p.air - rate);
            settle(p, s);
            if (was != p.line) {
                dim.version++;
            }
            dirty(dim);
            if (p.air <= least + EPS) {
                (gone == null ? gone = new ArrayList<>() : gone).add(p);
            } else if (!p.leaking() && p.bottom < Mth.floor(p.lip)) {
                (trim == null ? trim = new ArrayList<>() : trim).add(p);
            }
        }
        if (gone != null) {
            for (AirBody p : gone) {
                remove(dim, p);
            }
        }
        if (trim != null) {
            for (AirBody p : trim) {
                LongOpenHashSet cells = new LongOpenHashSet();
                int keep = Mth.floor(p.lip);
                for (it.unimi.dsi.fastutil.longs.LongIterator cIt = p.cells.iterator(); cIt.hasNext();) {
                    long c = cIt.nextLong();
                    if (BlockPos.getY(c) >= keep) {
                        cells.add(c);
                    }
                }
                remove(dim, p);
                if (!cells.isEmpty()) {
                    // Its way out is where it was: kept, so shutting that door is noticed at once.
                    install(level, dim, new AirBody(p.id, cells, p.lip, p.air, p.plot, p.foreign, p.leakPath));
                }
            }
        }
    }

    // The least air `p` has while it is still a body: what fills its room over the surface, which is the
    // open air's anyway. A ship's goes on until it has none.
    static double least(AirBody p, double s) {
        return Double.isNaN(s) ? 0.0 : p.volumeAbove(s);
    }

    // A ship's blocks change, and other frames move against a body, without a block change telling it:
    // those are measured again every so often.
    static void recheckMoving(ServerLevel level, Dim dim) {
        long t = level.getGameTime();
        for (AirBody p : dim.byId.values()) {
            if ((p.plot || p.foreign) && Math.floorMod(t + p.id, MOVING_RECHECK) == 0) {
                dim.dirty.add(p.id);
            }
        }
    }

    /**
     * Where the air line sits with the surface at s, found by halving: the room over the line shrinks as it
     * rises while the squeezed air needs more, so they cross once. Air past the whole space bubbles out.
     */
    static void settle(AirBody p, double s) {
        assert p != null : "settle no body";
        p.air = Math.min(p.air, airFor(p, p.bottom, s));
        if (!Double.isNaN(s)) {
            p.air = Math.max(p.air, p.volumeAbove(s));
        }
        double floor = p.bottom;
        if (p.volumeAbove(floor) <= need(p, floor, s) + EPS) {
            p.line = floor;
            return;
        }
        double lo = floor;
        double hi = p.top + 1.0;
        for (int i = 0; i < 32; i++) {
            double mid = (lo + hi) * 0.5;
            if (p.volumeAbove(mid) > need(p, mid, s)) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        p.line = (lo + hi) * 0.5;
    }

    // The air that, with the surface at `s`, puts the line of `p` at `line`: the room over it, at the
    // pressure there.
    static double airFor(AirBody p, double line, double s) {
        double room = p.volumeAbove(line);
        if (p.sealed()) {
            return room;
        }
        return room / Math.max(1.0 / pressure(line, s), MIN_VOLUME);
    }

    // The room the air of `p` takes up with its line at `line`: a sealed body's is fixed.
    static double need(AirBody p, double line, double s) {
        if (p.sealed()) {
            return p.air;
        }
        return Math.max(p.air / pressure(line, s), p.air * MIN_VOLUME);
    }

    static double pressure(double line, double s) {
        if (Double.isNaN(s)) {
            return 1.0;
        }
        return 1.0 + Math.max(0.0, s - line) / DEPTH_PER_ATMOSPHERE;
    }

}
