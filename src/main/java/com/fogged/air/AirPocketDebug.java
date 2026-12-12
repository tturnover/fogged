package com.fogged.air;

import com.fogged.murk.MurkField;
import com.fogged.Config;
import com.fogged.AirConfig;
import java.util.ArrayList;
import java.util.List;
import com.fogged.registry.ModAttachments;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import static com.fogged.air.AirPocketPressure.*;
import static com.fogged.air.AirPocketSearch.*;
import static com.fogged.air.AirPocketReshape.*;
import static com.fogged.air.AirPocketsSaved.*;
import static com.fogged.air.AirPocketMeasure.*;
import static com.fogged.air.AirPockets.*;

/** Debug text about air pockets, for the HUD and commands. */
public final class AirPocketDebug {
    private AirPocketDebug() {
    }

    /** Debug: a line per body in {@code level}'s dimension: id, frame, extent, cells, air line and lip. */
    public static List<String> describe(Level level) {
        assert level != null : "describe without a level";
        List<String> out = new ArrayList<>();
        Dim dim = DIMS.get(level.dimension());
        if (dim == null) {
            return out;
        }
        for (AirBody p : dim.byId.values()) {
            int x0 = Integer.MAX_VALUE, z0 = Integer.MAX_VALUE, x1 = Integer.MIN_VALUE, z1 = Integer.MIN_VALUE;
            for (it.unimi.dsi.fastutil.longs.LongIterator cIt = p.cells.iterator(); cIt.hasNext();) {
                long c = cIt.nextLong();
                x0 = Math.min(x0, BlockPos.getX(c));
                x1 = Math.max(x1, BlockPos.getX(c));
                z0 = Math.min(z0, BlockPos.getZ(c));
                z1 = Math.max(z1, BlockPos.getZ(c));
            }
            String holes = "";
            if (p.leaking()) {
                holeFaces(level, p);
                holes = " leak " + leakRate(level, p) + "/s, surface " + surfaceFor(level, p) + ", open faces " + p.holeY.length;
            }
            out.add(String.format(java.util.Locale.ROOT, "body %d plot %s foreign %s cells %d x %d..%d y %d..%d z %d..%d line %.2f lip %.2f air %.1f%s",
                    p.id, p.plot, p.foreign, p.cells.size(), x0, x1, p.bottom, p.top, z0, z1, p.line, p.lip, p.air, holes));
        }
        return out;
    }

    // Whether `fill` holds air: shut in, or open into the murk below the air -- not to the open air
    // above the surface, and not past the biggest space that holds any.
    /**
     * What the search would make of the space at {@code pos} now, step by step: for /fogged pockets
     * probe, to tell why a space the murk has closed over holds no air.
     */
    public static String probe(ServerLevel level, BlockPos pos) {
        assert level != null && pos != null : "probe without a level or position";
        assert !level.isClientSide() : "probe on the client";
        Dim dim = DIMS.computeIfAbsent(level.dimension(), k -> new Dim());
        double surface = MurkField.openSurface(level);
        LevelChunk chunk = level.getChunkAt(pos);
        StringBuilder out = new StringBuilder();
        out.append(String.format(java.util.Locale.ROOT, "at %s: surface %.2f, band top %d, chunk last seen at %d, %d searches queued, %d cells walked; ",
                pos.toShortString(), surface, MurkField.openTopBlock(level), chunk.getData(ModAttachments.POCKET_TOP),
                dim.searches.size() + (dim.current == null ? 0 : 1), dim.walked.size()));
        out.append("on ").append(on(level)).append(", open ").append(open(level, pos))
                .append(", under the heightmap ").append(pos.getY() < chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, pos.getX() & 15, pos.getZ() & 15))
                .append(", walked ").append(dim.walked.contains(pos.asLong()))
                .append(", in a body ").append(dim.index.containsKey(pos.asLong()))
                .append(", candidate ").append(candidate(level, dim, chunk, pos, surface));
        AirFill fill = AirFill.run(level, List.of(new AirFill.Seed(pos.immutable(), Direction.DOWN)), AirConfig.POCKET_MAX_VOLUME.get());
        out.append("; fill ").append(fill.result()).append(" spilled ").append(fill.spilled())
                .append(" vented ").append(fill.vented()).append(" capped ").append(fill.capped())
                .append(" foreign ").append(fill.foreign()).append(", air ").append(fill.air().size())
                .append(", clean ").append(fill.clean().size()).append(", walked ").append(fill.order().size())
                .append(", floor ").append(fill.airFloorY()).append("; holds ").append(holds(fill));
        return out.toString();
    }

}
