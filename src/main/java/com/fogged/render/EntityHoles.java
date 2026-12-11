package com.fogged.render;

import com.fogged.compat.SableCompatibility;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;

/**
 * The dissolve discs the plane opens where something crosses it: entities near the surface and the
 * hulls of Sable ships, packed for the fog_plane shader's EntityHoles uniform (and the shader pack's
 * fogged_Holes). Gathered per surface height each frame by {@link FogPlaneRenderer}.
 */
final class EntityHoles {

    private EntityHoles() {}

    // Entity dissolve discs: entities straddling / near the plane open a hitbox-sized hole in it (see the
    // fog_plane shader) so they poke through the depth-writing plane instead of being hard-cut at it.
    private static final int MAX_ENTITY_HOLES = 32;           // must match the shader's loop bound / array size
    private static final double ENTITY_HOLE_RANGE = 48.0;     // only entities within this horizontal dist get a hole
    private static final double ENTITY_HOLE_VERT = 1.0;       // vertical gap past the hitbox at which the hole closes
    private static final double ENTITY_HOLE_MARGIN = 0.4;     // extra radius past the hitbox so the disc clears the silhouette
    // Reused each frame to avoid per-frame allocation: 4 packed floats per disc (relX, relZ, radius, vgap).
    static final float[] BUF = new float[MAX_ENTITY_HOLES * 4];
    private static final double[] entityHoleDistSq = new double[MAX_ENTITY_HOLES];

    // Sable hulls get the same discs, laid along whatever part of the sub-level meets the plane: one
    // per HULL_HOLE_SPACING blocks of its footprint, each a little wider than the spacing so they
    // overlap into a continuous dissolve instead of a row of separate pits.
    private static final boolean SABLE = ModList.get().isLoaded("sable");
    private static final double HULL_HOLE_SPACING = 3.0;
    private static final double HULL_HOLE_RADIUS = 2.4;

    // Fill BUF with up to MAX_ENTITY_HOLES dissolve discs for entities near the plane, packed as
    // (camera-relative X, camera-relative Z, horizontal radius, vertical gap). An entity qualifies when its
    // hitbox is within ENTITY_HOLE_VERT of the plane vertically and ENTITY_HOLE_RANGE of the camera
    // horizontally. On overflow the farthest disc is dropped so the nearest ones survive. Returns the count.
    //
    // Queried via an AABB bounded to ENTITY_HOLE_RANGE/ENTITY_HOLE_VERT (mirroring WaterlineMap's entity
    // query) rather than level.entitiesForRendering(), which scans every rendering entity in the whole
    // loaded world every frame regardless of how far it is from the surface.
    //
    // The camera's own entity is excluded. A disc centred on the player is a hole that follows them
    // around -- the surface opening up wherever they stand, and closing behind them -- which is the one
    // shape this is not for. Everything else crossing the surface still gets one.
    static int gather(ClientLevel level, Vec3 cam, double surfaceY) {
        int count = 0;
        final double rangeSq = ENTITY_HOLE_RANGE * ENTITY_HOLE_RANGE;
        double vertMargin = ENTITY_HOLE_VERT + 4.0; // generous margin for tall mobs/boats straddling the plane
        AABB area = new AABB(cam.x - ENTITY_HOLE_RANGE, surfaceY - vertMargin, cam.z - ENTITY_HOLE_RANGE,
                cam.x + ENTITY_HOLE_RANGE, surfaceY + vertMargin, cam.z + ENTITY_HOLE_RANGE);
        for (Entity e : level.getEntities(Minecraft.getInstance().getCameraEntity(), area, e -> true)) {
            AABB b = e.getBoundingBox();
            // Vertical gap from the plane to the entity's box (0 while it straddles); skip once it clears.
            double vgap = Math.max(0.0, Math.max(surfaceY - b.maxY, b.minY - surfaceY));
            if (vgap > ENTITY_HOLE_VERT) {
                continue;
            }
            double dx = (b.minX + b.maxX) * 0.5 - cam.x;
            double dz = (b.minZ + b.maxZ) * 0.5 - cam.z;
            double dSq = dx * dx + dz * dz;
            if (dSq > rangeSq || sealedUnder(cam.x + dx, surfaceY, cam.z + dz)) {
                continue;
            }
            double radius = 0.5 * Math.max(b.maxX - b.minX, b.maxZ - b.minZ) + ENTITY_HOLE_MARGIN;
            count = addHole(count, dx, dz, dSq, radius, vgap);
        }

        // Sable ships and contraptions are not entities, so the query above never sees them; their
        // discs are sampled off the hulls themselves (see SableCompatibility.sampleHoles). Added after
        // the entities so that, with more discs than slots, the nearest of the two sets survive
        // together rather than a big hull crowding every mob out.
        if (SABLE) {
            final int[] held = { count };
            SableCompatibility.sampleHoles(level, surfaceY, ENTITY_HOLE_VERT, HULL_HOLE_SPACING,
                    HULL_HOLE_RADIUS, cam.x, cam.z, ENTITY_HOLE_RANGE,
                    (worldX, worldZ, radius, gap) -> {
                        double hx = worldX - cam.x;
                        double hz = worldZ - cam.z;
                        double dSq = hx * hx + hz * hz;
                        if (dSq <= rangeSq && !sealedUnder(worldX, surfaceY, worldZ)) {
                            held[0] = addHole(held[0], hx, hz, dSq, radius, gap);
                        }
                    });
            count = held[0];
        }
        return count;
    }

    // Whether a sealed room's air lies just under this height here. Then no surface is drawn at this
    // spot -- the room's air is masked out of the plane -- and a disc for a mob or a hull inside the room
    // only cut pits into the plane just outside its walls, flickering as they moved. Just under, not
    // at: a partly filled room's own air line has murk under it, and what crosses that line still
    // opens its disc there.
    private static boolean sealedUnder(double x, double surfaceY, double z) {
        return AirtightView.roomAirAt(new Vec3(x, surfaceY - 0.25, z));
    }

    // Take one disc into the buffer: a free slot while there is one, else the farthest disc held, and
    // only if this one is nearer than it. Returns the new count.
    private static int addHole(int count, double dx, double dz, double dSq, double radius, double vgap) {
        int slot;
        if (count < MAX_ENTITY_HOLES) {
            slot = count++;
        } else {
            int farthest = 0;
            for (int i = 1; i < MAX_ENTITY_HOLES; i++) {
                if (entityHoleDistSq[i] > entityHoleDistSq[farthest]) {
                    farthest = i;
                }
            }
            if (dSq >= entityHoleDistSq[farthest]) {
                return count;
            }
            slot = farthest;
        }
        entityHoleDistSq[slot] = dSq;
        BUF[slot * 4] = (float) dx;
        BUF[slot * 4 + 1] = (float) dz;
        BUF[slot * 4 + 2] = (float) radius;
        BUF[slot * 4 + 3] = (float) vgap;
        return count;
    }
}
