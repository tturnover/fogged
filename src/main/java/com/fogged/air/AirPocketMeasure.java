package com.fogged.air;

import com.fogged.Config;
import com.fogged.AirConfig;
import com.fogged.compat.SableCompatibility;
import java.util.List;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.server.level.ServerLevel;
import static com.fogged.air.AirPocketPressure.*;
import static com.fogged.air.AirPocketSearch.*;
import static com.fogged.air.AirPocketReshape.*;
import static com.fogged.air.AirPocketsSaved.*;
import static com.fogged.air.AirPockets.*;
import static com.fogged.air.AirPocketDebug.*;

/** Measures a space from seed blocks: floods it, decides whether it holds air, and optionally makes it a pocket. */
public final class AirPocketMeasure {
    private AirPocketMeasure() {
    }

    /**
     * What a compressor's outlets open into: the result of the fill from them, and the body they reach,
     * if any -- made when asked to ({@code create}) and the space can hold air. {@code leakPath} leads to
     * the way out of a space that cannot.
     */
    public record Measure(AirFill.Result result, boolean vented, boolean capped, AirBody body, long[] leakPath) {}

    /**
     * Measures the space a compressor's seeds open into: an existing body is returned, re-measured soon if
     * stale; with create, a space without one gets a body of the clean air already in it, or full when full.
     * Server only.
     */
    public static Measure measure(ServerLevel level, List<AirFill.Seed> seeds, boolean create, boolean full) {
        Dim dim = DIMS.computeIfAbsent(level.dimension(), k -> new Dim());
        AirFill fill = AirFill.run(level, seeds, AirConfig.POCKET_MAX_VOLUME.get());
        AirFill.Result r = fill.result();
        if (r == AirFill.Result.UNLOADED || r == AirFill.Result.BLOCKED) {
            return new Measure(r, false, false, null, new long[0]);
        }
        boolean holds = holds(fill);
        // A body the air reaches: the held part first, then anywhere the fill went.
        AirBody found = null;
        boolean inside = true;
        LongArrayList held = new LongArrayList(fill.air());
        held.addAll(fill.clean());
        for (int i = 0; i < held.size() && found == null; i++) {
            found = dim.index.get(held.getLong(i));
        }
        if (found != null) {
            for (int i = 0; i < held.size() && inside; i++) {
                inside = dim.index.get(held.getLong(i)) == found;
            }
        } else {
            LongArrayList order = fill.order();
            for (int i = 0; i < order.size() && found == null; i++) {
                found = dim.index.get(order.getLong(i));
            }
        }
        if (found != null) {
            if (!inside || (holds && held.size() != found.cells.size() && !found.leaking())) {
                dim.dirty.add(found.id); // grown, or shrunk: see to it soon
            }
            return new Measure(r, fill.vented(), fill.capped(), found, fill.leakPath());
        }
        if (!holds || !create || held.isEmpty()) {
            return new Measure(r, fill.vented(), fill.capped(), null, fill.leakPath());
        }
        boolean sealed = r == AirFill.Result.SEALED;
        boolean plot = SABLE && SableCompatibility.inPlot(level, seeds.get(0).pos());
        if (fill.air().isEmpty() && !plot) {
            // Over the surface, all of it: clean already, nothing to hold.
            return new Measure(r, fill.vented(), fill.capped(), null, new long[0]);
        }
        AirBody p = new AirBody(dim.nextId++, new LongOpenHashSet(held), sealed ? Double.NaN : lowest(fill.air(), held),
                full ? Double.MAX_VALUE : fill.clean().size(), plot, fill.foreign(), new long[0]);
        install(level, dim, p);
        return new Measure(r, fill.vented(), fill.capped(), p, new long[0]);
    }

}
