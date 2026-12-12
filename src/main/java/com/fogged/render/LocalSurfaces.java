package com.fogged.render;

import com.fogged.murk.MurkField;
import com.fogged.Config;
import com.fogged.RenderConfig;
import com.fogged.debug.AutoPilot;
import org.joml.Matrix4f;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.world.phys.Vec3;

/**
 * The murk's surface where it is not the open plane: under rooms' and pockets' air, ships' rooms and wells'
 * floors, each drawn with the plane's shader as a LocalSurface kind with foam from its own edges.
 */
final class LocalSurfaces {
    // Render thread scratch for drawing ship rooms.
    private static final org.joml.Matrix4d SHIP_TO_WORLD = new org.joml.Matrix4d();
    private static final it.unimi.dsi.fastutil.ints.IntArrayList SHIP_FACES = new it.unimi.dsi.fastutil.ints.IntArrayList();
    private static final it.unimi.dsi.fastutil.ints.IntArrayList SHIP_SIDES = new it.unimi.dsi.fastutil.ints.IntArrayList();
    private static final org.joml.Vector3d SHIP_W = new org.joml.Vector3d();
    private static final org.joml.Vector3d CORNER_W = new org.joml.Vector3d();


    private LocalSurfaces() {}

    // The murk's surface where it meets sealed rooms' air from below (RoomSurfaces), on ships and in wells,
    // fogged as the camera's surroundings are rather than with the plane's tighter fog from inside.
    static void draw(ShaderInstance shader, Minecraft mc, Vec3 cam, float fadeStart, float fadeEnd,
            float depthValid, float fogStart, float fogEnd, float[] fogColor, float partial) {
        java.util.List<RoomSurfaces.Surface> surfaces = RoomSurfaces.surfaces(mc.level);
        if (surfaces.isEmpty() && ShipRooms.ships().isEmpty() && ClearWells.wells().isEmpty()) {
            return;
        }
        float start = RenderSystem.getShaderFogStart();
        float end = RenderSystem.getShaderFogEnd();
        float[] color = RenderSystem.getShaderFogColor().clone();
        RenderSystem.setShaderFogStart(fogStart);
        RenderSystem.setShaderFogEnd(fogEnd);
        RenderSystem.setShaderFogColor(fogColor[0], fogColor[1], fogColor[2], fogColor[3]);
        float[] plane = Config.planeColor();
        float[] fade = { fadeStart, fadeEnd, depthValid };
        for (RoomSurfaces.Surface surface : AutoPilot.skip("rooms") ? java.util.List.<RoomSurfaces.Surface>of() : surfaces) {
            begin(shader, mc, cam, fade, surface.y(), 1.0F);
            BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
            roomFaces(bb, surface.faces(), cam, surface.y(), plane[0], plane[1], plane[2], false);
            BufferUploader.drawWithShader(bb.buildOrThrow());
        }
        for (ShipRooms.Ship ship : ShipRooms.ships()) {
            if (!(ship.faces().isEmpty() && ship.sides().isEmpty() || AutoPilot.skip("ships"))) {
                drawShip(shader, mc, cam, fade, ship, plane, partial);
            }
        }
        // Wells drawn as a ship room's surface is, a piece per floor height (ClearWells), but on the
        // world's grid (kind 3), so they take the foam map too.
        for (ClearWells.Well well : AutoPilot.skip("rooms") ? java.util.List.<ClearWells.Well>of() : ClearWells.wells()) {
            begin(shader, mc, cam, fade, well.floor(), 3.0F);
            RenderSystem.setShaderColor(plane[0], plane[1], plane[2], 1.0F);
            BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
            wellSurface(bb, well, cam, ClearWells.surface());
            sideDepth(true);
            BufferUploader.drawWithShader(bb.buildOrThrow());
            sideDepth(false);
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        }
        shader.safeGetUniform("LocalSurface").set(0.0F);
        RenderSystem.setShaderFogStart(start);
        RenderSystem.setShaderFogEnd(end);
        RenderSystem.setShaderFogColor(color[0], color[1], color[2], color[3]);
    }

    // One surface's uniforms at height y: seen from above or below, no columns (it is the air's own edge),
    // its kind, and the entity holes at its height. fade: fade start, end and depthValid.
    private static void begin(ShaderInstance shader, Minecraft mc, Vec3 cam, float[] fade, double y, float kind) {
        boolean under = cam.y < y;
        PlaneUniforms.setSurfaceUniforms(shader, mc, cam, fade[0], fade[1], fade[2], under ? 1.0F : 0.0F, under ? 0.0F : 1.0F);
        MurkColumns.unbind(shader);
        shader.safeGetUniform("LocalSurface").set(kind);
        int holes = RenderConfig.PLANE_SOFT_OCCLUSION.getAsBoolean() ? EntityHoles.gather(mc.level, cam, y) : 0;
        shader.safeGetUniform("EntityHoleCount").set(holes);
        shader.safeGetUniform("EntityHoles").set(EntityHoles.BUF);
    }

    // A ship's rooms: faces turned with the ship so each keeps to its grid; colour in ColorModulator, the
    // place in its block in the vertex colour (see the shader).
    private static void drawShip(ShaderInstance shader, Minecraft mc, Vec3 cam, float[] fade, ShipRooms.Ship ship,
            float[] plane, float partial) {
        org.joml.Matrix4d toWorld = ShipRooms.toWorld(mc.level, ship, partial, SHIP_TO_WORLD);
        if (toWorld == null) {
            return;
        }
        it.unimi.dsi.fastutil.ints.IntArrayList f = ShipRoomGeometry.submerged(ship.faces(), toWorld, MurkField.openSurface(mc.level), SHIP_FACES);
        it.unimi.dsi.fastutil.ints.IntArrayList sd = ShipRoomGeometry.submergedSides(ship.sides(), toWorld, MurkField.openSurface(mc.level), SHIP_SIDES);
        if (f.isEmpty() && sd.isEmpty()) {
            return;
        }
        double faceY = f.isEmpty() ? ShipRooms.world(toWorld, sd.getInt(0) + 0.5, sd.getInt(1), sd.getInt(2) + 0.5, SHIP_W).y
                : ShipRooms.world(toWorld, f.getInt(0) + 0.5, f.getInt(1), f.getInt(2) + 0.5, SHIP_W).y;
        begin(shader, mc, cam, fade, faceY, 2.0F);
        org.joml.Matrix4f local = shipLocal(toWorld, cam, f.isEmpty() ? sd : f);
        shader.safeGetUniform("ShipLocal").set(local);
        shader.safeGetUniform("ShipWorld").set(new org.joml.Matrix4f(local).invert());
        RenderSystem.setShaderColor(plane[0], plane[1], plane[2], 1.0F);
        BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        shipFaces(bb, f, toWorld, cam, false);
        if (AutoPilot.skip("redsides") && !sd.isEmpty()) {
            if (!f.isEmpty()) {
                BufferUploader.drawWithShader(bb.buildOrThrow());
            }
            RenderSystem.setShaderColor(1.0F, 0.0F, 0.0F, 1.0F);
            bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        }
        shipSides(bb, sd, toWorld, cam, false);
        sideDepth(true);
        BufferUploader.drawWithShader(bb.buildOrThrow());
        sideDepth(false);
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
    }

    // One height's faces (x, z, neighbour bits in threes) as camera-relative quads. The core path packs
    // the neighbour bits into the vertex alpha for the shader; the pack path, whose colour is a texture,
    // points every UV off the foam map's footprint instead, where it holds the bare plane colour.
    static void roomFaces(BufferBuilder bb, it.unimi.dsi.fastutil.ints.IntArrayList faces, Vec3 cam, double y,
            float r, float g, float b, boolean pack) {
        float ry = (float) (y + MurkSurfaces.LIFT - cam.y); // over its height, off any block face (MurkSurfaces)
        for (int i = 0; i < faces.size(); i += 3) {
            float x0 = (float) (faces.getInt(i) - cam.x);
            float z0 = (float) (faces.getInt(i + 1) - cam.z);
            float a = faces.getInt(i + 2) / 255.0F;
            float[][] corners = { {x0, z0}, {x0, z0 + 1.0F}, {x0 + 1.0F, z0 + 1.0F}, {x0 + 1.0F, z0} };
            for (float[] c : corners) {
                if (pack) {
                    bb.addVertex(c[0], ry, c[1]).setUv(-1.0F, -1.0F).setColor(1.0F, 1.0F, 1.0F, 1.0F);
                } else {
                    bb.addVertex(c[0], ry, c[1]).setColor(r, g, b, a);
                }
            }
        }
    }

    // One ship room's faces (x, y, z, neighbour bits in fours, plot coordinates), each corner carried
    // through the ship's pose to camera-relative world. The core path puts the corner's place in its
    // block in the vertex colour's red and green and the neighbour bits in its alpha; the pack path, as
    // roomFaces, points the UVs off the foam map.
    static void shipFaces(BufferBuilder bb, it.unimi.dsi.fastutil.ints.IntArrayList faces,
            org.joml.Matrix4d toWorld, Vec3 cam, boolean pack) {
        float[][] corners = { {0.0F, 0.0F}, {0.0F, 1.0F}, {1.0F, 1.0F}, {1.0F, 0.0F} };
        // Which blocks round each face, two out every way, are wall -- no face of its at the same height --
        // in 24 bits over red, green and alpha (blue 0: a face, not a side): the shader takes the true
        // distance to the nearest from them, so the foam rings the room's walls as the open surface rings
        // a block, two blocks in, and not only in the blocks along the wall.
        it.unimi.dsi.fastutil.longs.LongOpenHashSet at = new it.unimi.dsi.fastutil.longs.LongOpenHashSet();
        for (int i = 0; i < faces.size(); i += 4) {
            at.add(net.minecraft.core.BlockPos.asLong(faces.getInt(i), faces.getInt(i + 1), faces.getInt(i + 2)));
        }
        for (int i = 0; i < faces.size(); i += 4) {
            int x = faces.getInt(i), y = faces.getInt(i + 1), z = faces.getInt(i + 2);
            int walls = 0, bit = 0;
            for (int dz = -2; dz <= 2; dz++) {
                for (int dx = -2; dx <= 2; dx++) {
                    if (dx == 0 && dz == 0) {
                        continue;
                    }
                    if (!at.contains(net.minecraft.core.BlockPos.asLong(x + dx, y, z + dz))) {
                        walls |= 1 << bit;
                    }
                    bit++;
                }
            }
            float r = (walls & 255) / 255.0F, g = (walls >> 8 & 255) / 255.0F, a = (walls >> 16 & 255) / 255.0F;
            for (float[] c : corners) {
                // In doubles: the plot is tens of millions of blocks out, where a float cannot tell x
                // from x + 1, and the face came out with no area.
                org.joml.Vector3d w = ShipRooms.world(toWorld, x + (double) c[0], y + MurkSurfaces.LIFT, z + (double) c[1], CORNER_W);
                float px = (float) (w.x - cam.x), py = (float) (w.y - cam.y), pz = (float) (w.z - cam.z);
                if (pack) {
                    bb.addVertex(px, py, pz).setUv(-1.0F, -1.0F).setColor(1.0F, 1.0F, 1.0F, 1.0F);
                } else {
                    bb.addVertex(px, py, pz).setColor(r, g, 0.0F, a);
                }
            }
        }
    }

    // Camera-relative world to the ship's own grid, for the shader to lay a room's surface out on its blocks
    // (fog_plane.vsh): the plot's, less a whole number of 4096-block tiles near the room, so a float holds it
    // -- the same grid the mist over it is laid out on (FogVapor: plot mod 4096), so the two line up.
    static org.joml.Matrix4f shipLocal(org.joml.Matrix4d toWorld, Vec3 cam, it.unimi.dsi.fastutil.ints.IntArrayList cells) {
        double bx = Math.floor(cells.getInt(0) / 4096.0) * 4096.0, bz = Math.floor(cells.getInt(2) / 4096.0) * 4096.0;
        org.joml.Matrix4d m = new org.joml.Matrix4d().translation(-bx, 0.0, -bz)
                .mul(new org.joml.Matrix4d(toWorld).invert()).translate(cam.x, cam.y, cam.z);
        return new org.joml.Matrix4f(m);
    }

    // A ship room's or a well's surface stands its sides on the walls round it, in the plane of the blocks'
    // faces: drawn pulled a little toward the camera, they win the pixel from the wall they lie on instead
    // of fighting it. (Its faces lie LIFT over the blocks' tops and are clear of them either way.)
    static void sideDepth(boolean on) {
        if (on) {
            RenderSystem.enablePolygonOffset();
            RenderSystem.polygonOffset(-1.0F, -4.0F);
        } else {
            RenderSystem.polygonOffset(0.0F, 0.0F);
            RenderSystem.disablePolygonOffset();
        }
    }

    // One ship room's sides (x, y, z, side, bits in fives; ShipRoomGeometry.sides), as shipFaces draws its
    // faces: the corner's place across the side and down it in the vertex colour, so the foam rings the
    // ends it has no side next to.
    static void shipSides(BufferBuilder bb, it.unimi.dsi.fastutil.ints.IntArrayList sides,
            org.joml.Matrix4d toWorld, Vec3 cam, boolean pack) {
        float[][] corners = { {0.0F, 0.0F}, {0.0F, 1.0F}, {1.0F, 1.0F}, {1.0F, 0.0F} };
        org.joml.Vector3d w = new org.joml.Vector3d();
        for (int i = 0; i < sides.size(); i += 5) {
            int x = sides.getInt(i), y = sides.getInt(i + 1), z = sides.getInt(i + 2), d = sides.getInt(i + 3);
            float a = (sides.getInt(i + 4) & 255) / 255.0F;
            for (float[] c : corners) {
                // On the wall: drawn pulled toward the camera (sideDepth), so it never fights the block's face.
                ShipRoomGeometry.sideCorner(x, y, z, d, c[0], c[1], 0.0, w);
                w.y += MurkSurfaces.LIFT; // with the faces it joins (MurkSurfaces)
                toWorld.transformPosition(w);
                float px = (float) (w.x - cam.x), py = (float) (w.y - cam.y), pz = (float) (w.z - cam.z);
                if (pack) {
                    bb.addVertex(px, py, pz).setUv(-1.0F, -1.0F).setColor(1.0F, 1.0F, 1.0F, 1.0F);
                } else {
                    // b: standing (fog_plane.vsh), and over half its place on the ship's grid (ShipRoomGeometry.sideCode).
                    bb.addVertex(px, py, pz).setColor(c[0], 1.0F - c[1], (128 + ShipRoomGeometry.sideCode(x, y, z, d) + 0.5F) / 255.0F, a);
                }
            }
        }
    }

    // The runs (world heights, lo and hi in pairs) of a well's side left after cutting out the blocks of
    // column x, z whose face toward the well is closed, where pulled-forward sides showed as standing fog
    // over a sloped bank. Returns the new count.
    private static int openRuns(int x, int z, net.minecraft.core.Direction face, double[] runs, int count) {
        net.minecraft.client.multiplayer.ClientLevel level = Minecraft.getInstance().level;
        if (level == null || count == 0) {
            return count;
        }
        double[] out = OPEN_RUNS;
        int n = 0;
        net.minecraft.core.BlockPos.MutableBlockPos pos = new net.minecraft.core.BlockPos.MutableBlockPos();
        for (int r = 0; r < count; r++) {
            double lo = runs[2 * r], hi = runs[2 * r + 1];
            double from = lo;
            for (int y = net.minecraft.util.Mth.floor(lo); y < hi; y++) {
                pos.set(x, y, z);
                boolean wall = level.isLoaded(pos)
                        && com.fogged.air.AirFillFaces.closes(level, pos, level.getBlockState(pos), face);
                if (!wall) {
                    continue;
                }
                double top = Math.min(hi, y + 1.0);
                if (y > from && n + 2 <= out.length) {
                    out[n++] = from;
                    out[n++] = Math.min(y, hi);
                }
                from = Math.max(from, top);
            }
            if (from < hi && n + 2 <= out.length) {
                out[n++] = from;
                out[n++] = hi;
            }
        }
        System.arraycopy(out, 0, runs, 0, Math.min(n, runs.length));
        return Math.min(n, runs.length) / 2;
    }

    private static final double[] OPEN_RUNS = new double[64];

    // One well's surface, as a ship room's is drawn: its rim a block at a time with foam bits, its middle in
    // runs along X, and each side one quad up to the open surface so its flow runs the whole height.
    static void wellSurface(BufferBuilder bb, ClearWells.Well well, Vec3 cam, double surface) {
        assert bb != null && well != null && cam != null : "well surface without a buffer";
        assert Double.isFinite(surface) : "surface " + surface;
        float fy = (float) (well.floor() + MurkSurfaces.LIFT - cam.y); // off the block face (MurkSurfaces)
        if (well.floor() > cam.y - 4096.0) { // a well with no floor has none to draw
            it.unimi.dsi.fastutil.ints.IntArrayList rim = well.rim();
            float[][] corners = { {0.0F, 0.0F}, {0.0F, 1.0F}, {1.0F, 1.0F}, {1.0F, 0.0F} };
            for (int i = 0; i < rim.size(); i += 7) {
                float x0 = (float) (rim.getInt(i) - cam.x), z0 = (float) (rim.getInt(i + 1) - cam.z);
                float a = (rim.getInt(i + 6) & 255) / 255.0F;
                for (float[] c : corners) {
                    bb.addVertex(x0 + c[0], fy, z0 + c[1]).setColor(c[0], c[1], 0.0F, a);
                }
            }
            it.unimi.dsi.fastutil.ints.IntArrayList strips = well.strips();
            for (int i = 0; i < strips.size(); i += 3) {
                float x0 = (float) (strips.getInt(i) - cam.x), x1 = (float) (strips.getInt(i + 1) - cam.x);
                float z0 = (float) (strips.getInt(i + 2) - cam.z);
                bb.addVertex(x0, fy, z0).setColor(0.5F, 0.5F, 0.0F, 0.0F);
                bb.addVertex(x0, fy, z0 + 1.0F).setColor(0.5F, 0.5F, 0.0F, 0.0F);
                bb.addVertex(x1, fy, z0 + 1.0F).setColor(0.5F, 0.5F, 0.0F, 0.0F);
                bb.addVertex(x1, fy, z0).setColor(0.5F, 0.5F, 0.0F, 0.0F);
            }
        }
        float top = (float) (surface - cam.y);
        float[][] corners = { {0.0F, 0.0F}, {0.0F, 1.0F}, {1.0F, 1.0F}, {1.0F, 0.0F} };
        org.joml.Vector3d w = new org.joml.Vector3d();
        it.unimi.dsi.fastutil.ints.IntArrayList sides = well.sides();
        double[] runs = new double[64];
        for (int i = 0; i < sides.size(); i += 4) {
            int x = sides.getInt(i), z = sides.getInt(i + 1), d = sides.getInt(i + 2), to = sides.getInt(i + 3);
            // Up to the open surface, or to the shallower floor of a well it runs into.
            float up = to == ClearWells.OPEN ? top : (float) (to + MurkSurfaces.LIFT - cam.y);
            float bottom = Math.max(fy, up - 4096.0F);
            // Only where the murk stands behind it: a room's or a pocket's air there clears the wall, as
            // it cuts the surface (MurkSurfaces.murkRuns).
            net.minecraft.core.Direction n = ShipRooms.SIDES[d];
            int count = MurkSurfaces.murkRuns(x + n.getStepX(), z + n.getStepZ(), bottom + cam.y, up + cam.y, runs);
            count = openRuns(x + n.getStepX(), z + n.getStepZ(), n.getOpposite(), runs, count);
            for (int r = 0; r < count; r++) {
                float lo = (float) (runs[2 * r] - cam.y), hi = (float) (runs[2 * r + 1] - cam.y);
                for (float[] c : corners) {
                    ShipRoomGeometry.sideCorner(x, 0, z, d, c[0], 0.0, 0.0, w);
                    float py = c[1] == 0.0F ? lo : hi;
                    // g: how far down the whole wall, 0 at its top, so its flow runs on across a gap. a: 1,
                    // its top meeting the ring round the edge it falls from -- the open surface's round the
                    // hole, or the shallower floor's round its drop (fog_plane.fsh).
                    bb.addVertex((float) (w.x - cam.x), py, (float) (w.z - cam.z))
                            .setColor(c[0], (up - py) / Math.max(up - bottom, 1.0e-3F), 1.0F, 1.0F);
                }
            }
        }
    }
}
