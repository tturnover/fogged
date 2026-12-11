package com.fogged.render;

import com.fogged.murk.MurkField;
import com.fogged.Config;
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
 * The murk's surface where it is not the open plane: under a sealed room's or a pocket's air
 * (RoomSurfaces), a ship room's line and its sides (ShipRooms), and a zone's well floor (ClearWells).
 * Each is drawn with the plane's own shader as a LocalSurface kind, its foam from its own edges.
 * Called by {@link FogPlaneRenderer}, which also lends its uniforms to the shader-pack path here.
 */
final class LocalSurfaces {

    private LocalSurfaces() {}

    // The murk's surface where it meets sealed rooms' air from below (RoomSurfaces): the plane's own
    // draw at each height the faces stand at, its foam from the faces' edges (LocalSurface), and fogged
    // as the camera's surroundings are -- the fog this frame was set up with -- rather than with the
    // tighter fog the plane takes from inside the murk.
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
        boolean softEdges = Config.PLANE_SOFT_OCCLUSION.getAsBoolean();
        for (RoomSurfaces.Surface surface : AutoPilot.skip("rooms") ? java.util.List.<RoomSurfaces.Surface>of() : surfaces) {
            double y = surface.y();
            boolean under = cam.y < y;
            FogPlaneRenderer.setSurfaceUniforms(shader, mc, cam, fadeStart, fadeEnd, depthValid, under ? 1.0F : 0.0F, under ? 0.0F : 1.0F);
            MurkColumns.unbind(shader); // these are the air's own edge
            shader.safeGetUniform("LocalSurface").set(1.0F);
            int holes = softEdges ? EntityHoles.gather(mc.level, cam, y) : 0;
            shader.safeGetUniform("EntityHoleCount").set(holes);
            shader.safeGetUniform("EntityHoles").set(EntityHoles.BUF);
            BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
            roomFaces(bb, surface.faces(), cam, y, plane[0], plane[1], plane[2], false);
            BufferUploader.drawWithShader(bb.buildOrThrow());
        }
        // Rooms on ships: their faces turned with the ship, so each keeps to the ship's grid. Their colour
        // rides in ColorModulator, their place in their block in the vertex colour (see the shader).
        for (ShipRooms.Ship ship : ShipRooms.ships()) {
            if (ship.faces().isEmpty() && ship.sides().isEmpty() || AutoPilot.skip("ships")) {
                continue;
            }
            org.joml.Matrix4d toWorld = ShipRooms.toWorld(mc.level, ship, partial);
            if (toWorld == null) {
                continue;
            }
            it.unimi.dsi.fastutil.ints.IntArrayList f = ShipRooms.submerged(ship.faces(), toWorld, MurkField.openSurface(mc.level));
            it.unimi.dsi.fastutil.ints.IntArrayList sd = ShipRooms.submergedSides(ship.sides(), toWorld, MurkField.openSurface(mc.level));
            if (f.isEmpty() && sd.isEmpty()) {
                continue;
            }
            double level = ShipRooms.levelLine(f, sd, toWorld);
            double faceY = !Double.isNaN(level) ? level
                    : f.isEmpty() ? ShipRooms.world(toWorld, sd.getInt(0) + 0.5, sd.getInt(1), sd.getInt(2) + 0.5).y
                    : ShipRooms.world(toWorld, f.getInt(0) + 0.5, f.getInt(1), f.getInt(2) + 0.5).y;
            boolean under = cam.y < faceY;
            FogPlaneRenderer.setSurfaceUniforms(shader, mc, cam, fadeStart, fadeEnd, depthValid, under ? 1.0F : 0.0F, under ? 0.0F : 1.0F);
            MurkColumns.unbind(shader);
            shader.safeGetUniform("LocalSurface").set(2.0F);
            org.joml.Matrix4f local = shipLocal(toWorld, cam, f.isEmpty() ? sd : f);
            shader.safeGetUniform("ShipLocal").set(local);
            shader.safeGetUniform("ShipWorld").set(new org.joml.Matrix4f(local).invert());
            int holes = softEdges ? EntityHoles.gather(mc.level, cam, faceY) : 0;
            shader.safeGetUniform("EntityHoleCount").set(holes);
            shader.safeGetUniform("EntityHoles").set(EntityHoles.BUF);
            RenderSystem.setShaderColor(plane[0], plane[1], plane[2], 1.0F);
            if (!Double.isNaN(level)) {
                // Tilted: one level sheet over the room at its line, which the shader keeps to the room's
                // blocks (ShipLevel, fogged_shipCellOrUnder: its air and what is under it) -- not its faces and sides laid flat, which
                // left seams along every step and gaps against the walls.
                BufferBuilder sheet = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
                levelSheet(sheet, ship.cells(), toWorld, cam, level);
                // The per-block lookup, which the peel turns off for the rest (ShipPeel.apply): this
                // sheet is cut by it, and is a ship room's own surface, which the peel leaves alone.
                ShipRooms.applyCells(shader);
                shader.safeGetUniform("ShipLevel").set(1.0F);
                BufferUploader.drawWithShader(sheet.buildOrThrow());
                shader.safeGetUniform("ShipLevel").set(0.0F);
                RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
                continue;
            }
            BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
            shipFaces(bb, f, toWorld, cam, false, level);
            if (AutoPilot.skip("redsides") && !sd.isEmpty()) {
                if (!f.isEmpty()) {
                    BufferUploader.drawWithShader(bb.buildOrThrow());
                }
                RenderSystem.setShaderColor(1.0F, 0.0F, 0.0F, 1.0F);
                bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
            }
            shipSides(bb, sd, toWorld, cam, false, level);
            sideDepth(true);
            BufferUploader.drawWithShader(bb.buildOrThrow());
            sideDepth(false);
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        }
        // The wells fog_clearing blocks hold open: the surface stepping down into each, drawn as a ship
        // room's is, a piece per floor height of each group of wells run together (ClearWells), its sides
        // up to the open surface or the shallower floor next to it.
        for (ClearWells.Well well : AutoPilot.skip("rooms") ? java.util.List.<ClearWells.Well>of() : ClearWells.wells()) {
            boolean under = cam.y < well.floor();
            FogPlaneRenderer.setSurfaceUniforms(shader, mc, cam, fadeStart, fadeEnd, depthValid, under ? 1.0F : 0.0F, under ? 0.0F : 1.0F);
            MurkColumns.unbind(shader);
            // 3: a ship room's kind of surface, but on the world's grid, so it takes the foam map too.
            shader.safeGetUniform("LocalSurface").set(3.0F);
            int holes = softEdges ? EntityHoles.gather(mc.level, cam, well.floor()) : 0;
            shader.safeGetUniform("EntityHoleCount").set(holes);
            shader.safeGetUniform("EntityHoles").set(EntityHoles.BUF);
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

    // A quad at world height `level` over everything a ship room's cells take up in the world, a block
    // spare all round: the shader cuts it to the room's blocks. Colour 0: no walls round it for the foam.
    static void levelSheet(BufferBuilder bb, it.unimi.dsi.fastutil.longs.LongOpenHashSet cells,
            org.joml.Matrix4d toWorld, Vec3 cam, double level) {
        double x0 = Double.POSITIVE_INFINITY, z0 = x0, x1 = Double.NEGATIVE_INFINITY, z1 = x1;
        org.joml.Vector3d w = new org.joml.Vector3d();
        for (long c : cells) {
            toWorld.transformPosition(BlockPos.getX(c) + 0.5, BlockPos.getY(c) + 0.5, BlockPos.getZ(c) + 0.5, w);
            x0 = Math.min(x0, w.x); x1 = Math.max(x1, w.x);
            z0 = Math.min(z0, w.z); z1 = Math.max(z1, w.z);
        }
        float ax = (float) (x0 - 2.0 - cam.x), bx = (float) (x1 + 2.0 - cam.x);
        float az = (float) (z0 - 2.0 - cam.z), bz = (float) (z1 + 2.0 - cam.z);
        float y = (float) (level + MurkSurfaces.LIFT - cam.y);
        bb.addVertex(ax, y, az).setColor(0.0F, 0.0F, 0.0F, 0.0F);
        bb.addVertex(ax, y, bz).setColor(0.0F, 0.0F, 0.0F, 0.0F);
        bb.addVertex(bx, y, bz).setColor(0.0F, 0.0F, 0.0F, 0.0F);
        bb.addVertex(bx, y, az).setColor(0.0F, 0.0F, 0.0F, 0.0F);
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
            org.joml.Matrix4d toWorld, Vec3 cam, boolean pack, double level) {
        float[][] corners = { {0.0F, 0.0F}, {0.0F, 1.0F}, {1.0F, 1.0F}, {1.0F, 0.0F} };
        // `level`: a tilted ship's room has every face at its level line (ShipRooms.levelLine), not on
        // its block; NaN for one near enough level.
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
                org.joml.Vector3d w = ShipRooms.world(toWorld, x + (double) c[0], y + MurkSurfaces.LIFT, z + (double) c[1]);
                if (!Double.isNaN(level)) {
                    w.y = level + MurkSurfaces.LIFT;
                }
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

    // One ship room's sides (x, y, z, side, bits in fives; ShipRooms.sides), as shipFaces draws its
    // faces: the corner's place across the side and down it in the vertex colour, so the foam rings the
    // ends it has no side next to.
    static void shipSides(BufferBuilder bb, it.unimi.dsi.fastutil.ints.IntArrayList sides,
            org.joml.Matrix4d toWorld, Vec3 cam, boolean pack, double level) {
        float[][] corners = { {0.0F, 0.0F}, {0.0F, 1.0F}, {1.0F, 1.0F}, {1.0F, 0.0F} };
        org.joml.Vector3d w = new org.joml.Vector3d();
        // A tilted ship's room: its sides are only the steps of its faces' staircase, the line being
        // level (ShipRooms.levelLine). Each is laid flat at the line instead -- where it fills the
        // strip the step's slant leaves between two levelled faces -- and drawn as a face, with no
        // walls round it, rather than standing.
        for (int i = 0; i < sides.size(); i += 5) {
            int x = sides.getInt(i), y = sides.getInt(i + 1), z = sides.getInt(i + 2), d = sides.getInt(i + 3);
            float a = (sides.getInt(i + 4) & 255) / 255.0F;
            if (!Double.isNaN(level)) {
                for (float[] c : corners) {
                    ShipRooms.sideCorner(x, y, z, d, c[0], c[1], 0.0, w);
                    toWorld.transformPosition(w);
                    float px = (float) (w.x - cam.x), py = (float) (level + MurkSurfaces.LIFT - cam.y), pz = (float) (w.z - cam.z);
                    if (pack) {
                        bb.addVertex(px, py, pz).setUv(-1.0F, -1.0F).setColor(1.0F, 1.0F, 1.0F, 1.0F);
                    } else {
                        bb.addVertex(px, py, pz).setColor(0.0F, 0.0F, 0.0F, 0.0F);
                    }
                }
                continue;
            }
            for (float[] c : corners) {
                // On the wall: drawn pulled toward the camera (sideDepth), so it never fights the block's face.
                ShipRooms.sideCorner(x, y, z, d, c[0], c[1], 0.0, w);
                w.y += MurkSurfaces.LIFT; // with the faces it joins (MurkSurfaces)
                toWorld.transformPosition(w);
                float px = (float) (w.x - cam.x), py = (float) (w.y - cam.y), pz = (float) (w.z - cam.z);
                if (pack) {
                    bb.addVertex(px, py, pz).setUv(-1.0F, -1.0F).setColor(1.0F, 1.0F, 1.0F, 1.0F);
                } else {
                    // b: standing (fog_plane.vsh), and over half its place on the ship's grid (ShipRooms.sideCode).
                    bb.addVertex(px, py, pz).setColor(c[0], 1.0F - c[1], (128 + ShipRooms.sideCode(x, y, z, d) + 0.5F) / 255.0F, a);
                }
            }
        }
    }

    // One well's surface (ClearWells), as shipFaces and shipSides draw a ship room's: its floor's rim a
    // block at a time with its foam bits, the rest of its floor in runs along X with none, and its sides
    // each one quad from the floor up to the open surface, so its flow runs down the whole of it.
    // Cut the runs (world heights, lo, hi in pairs) of a well's side out of the blocks of column x, z
    // whose face toward the well (`face`) is closed: there the side stands on a wall, not on the murk.
    // Drawn pulled toward the camera (sideDepth), it won over the block it lay on, so a sloped bank at
    // the well's edge showed as a sheet of fog standing straight up instead of as its blocks. Returns the
    // new count; grows `runs` as it must.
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
                        && com.fogged.air.AirFill.closes(level, pos, level.getBlockState(pos), face);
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

    static void wellSurface(BufferBuilder bb, ClearWells.Well well, Vec3 cam, double surface) {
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
                    ShipRooms.sideCorner(x, 0, z, d, c[0], 0.0, 0.0, w);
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
