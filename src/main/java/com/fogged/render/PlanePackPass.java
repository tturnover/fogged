package com.fogged.render;

import com.fogged.murk.MurkField;
import com.fogged.RenderConfig;
import com.fogged.compat.IrisCompatibility;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.world.phys.Vec3;
import static com.fogged.render.FogPlaneRenderer.*;
import static com.fogged.render.PlaneUniforms.*;

/** The surface plane drawn through a shader pack's program: the plane, sealed rooms and ships, with Iris uniforms. */
final class PlanePackPass {
    private PlanePackPass() {
    }

    // The plane under a shader pack: drawn through the pack's own program with our code spliced in, the
    // foam baked into its texture and every soft edge one Bayer discard, so it is lit and fogged like a block.
    static void drawThroughPack(Minecraft mc, Matrix4f view, Vec3 cam, float relY, boolean below,
            float s, float fadeStart, float fadeEnd, int holes, float depthValid, float r, float g, float b, float partial) {
        // Bail before any render state is touched: the plane IS its colour map, and painting a
        // render-distance-wide quad with texture 0 would black out the world.
        int foamColorTex = WaterlineMap.foamColorTextureId();
        if (foamColorTex == 0) {
            return;
        }
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        RenderSystem.disableCull();
        RenderSystem.setShaderTexture(0, foamColorTex);
        RenderSystem.setShader(GameRenderer::getPositionTexColorShader);

        // The murk fog on the fogged side, as the core path sets it; whether the pack's fog uniforms
        // follow is the pack's business, but a pack that reads vanilla's fog gets the same answer.
        float savedFogStart = RenderSystem.getShaderFogStart();
        float savedFogEnd = RenderSystem.getShaderFogEnd();
        float[] savedFogColor = RenderSystem.getShaderFogColor();
        if (below) {
            RenderSystem.setShaderFogStart(0.0F);
            RenderSystem.setShaderFogEnd(MurkFog.surfaceEnd());
            RenderSystem.setShaderFogColor(r, g, b, 1.0F);
        }
        Matrix4fStack mvStack = RenderSystem.getModelViewStack();
        mvStack.pushMatrix();
        mvStack.set(view);
        RenderSystem.applyModelViewMatrix();

        PackPass pass = PACK_PASS;
        pass.cam = cam;
        // World anchoring as the core path does it (see NOISE_ANCHOR there), for the waterline lookup.
        pass.ax = Math.rint(cam.x / NOISE_ANCHOR) * NOISE_ANCHOR;
        pass.az = Math.rint(cam.z / NOISE_ANCHOR) * NOISE_ANCHOR;
        pass.fadeStart = fadeStart;
        pass.fadeEnd = fadeEnd;
        pass.nearDither = nearDither();
        pass.depthValid = depthValid;
        IrisCompatibility.draw(packPlane(cam, relY, s), RenderSystem.getShader(), true,
                pass.surface(below, holes, true));
        drawPackRooms(mc, pass);
        drawPackShips(mc, pass, partial);

        mvStack.popMatrix();
        RenderSystem.applyModelViewMatrix();
        RenderSystem.setShaderFogStart(savedFogStart);
        RenderSystem.setShaderFogEnd(savedFogEnd);
        RenderSystem.setShaderFogColor(savedFogColor[0], savedFogColor[1], savedFogColor[2], savedFogColor[3]);
        RenderSystem.enableCull();
        RenderSystem.disableBlend();
    }

    // What every surface drawn through the pack this frame shares (packUniforms). One instance, refilled
    // each frame on the render thread.
    static final class PackPass implements IrisCompatibility.Uniforms {
        Vec3 cam;
        double ax;
        double az;
        float fadeStart;
        float fadeEnd;
        float[] nearDither;
        float depthValid;
        // The one surface about to be drawn, set before each draw.
        private boolean below;
        private int holes;
        private boolean columns;

        PackPass surface(boolean below, int holes, boolean columns) {
            this.below = below;
            this.holes = holes;
            this.columns = columns;
            return this;
        }

        @Override
        public void set(int program) {
            packUniforms(program, this, below, holes, columns);
        }
    }

    /**
     * One quad with UVs running past the foam map's footprint, its clamped edge being bare plane colour.
     * One quad, not a 3x3 patch: packs that derive normals from UV derivatives drew the patch's seams.
     */
    static com.mojang.blaze3d.vertex.MeshData packPlane(Vec3 cam, float relY, float s) {
        assert cam != null : "plane without a camera";
        assert s > 0.0F : "plane half-size " + s;
        float mapSize = Math.max(1.0F, (float) WaterlineMap.size());
        float mx0 = (float) (WaterlineMap.originX() - cam.x);
        float mz0 = (float) (WaterlineMap.originZ() - cam.z);
        float u0 = (-s - mx0) / mapSize;
        float u1 = (s - mx0) / mapSize;
        float v0 = (-s - mz0) / mapSize;
        float v1 = (s - mz0) / mapSize;
        BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
        bb.addVertex(-s, relY, -s).setUv(u0, v0).setColor(1.0F, 1.0F, 1.0F, 1.0F);
        bb.addVertex(-s, relY, s).setUv(u0, v1).setColor(1.0F, 1.0F, 1.0F, 1.0F);
        bb.addVertex(s, relY, s).setUv(u1, v1).setColor(1.0F, 1.0F, 1.0F, 1.0F);
        bb.addVertex(s, relY, -s).setUv(u1, v0).setColor(1.0F, 1.0F, 1.0F, 1.0F);
        return bb.buildOrThrow();
    }

    // The murk's surface at sealed rooms' air lines (see RoomSurfaces): bare plane colour here, without
    // the foam the core path rings them with.
    static void drawPackRooms(Minecraft mc, PackPass pass) {
        assert mc != null && pass != null : "rooms without a pass";
        assert pass.cam != null : "pass without a camera";
        boolean softEdges = RenderConfig.PLANE_SOFT_OCCLUSION.getAsBoolean();
        Vec3 cam = pass.cam;
        for (RoomSurfaces.Surface surface : RoomSurfaces.surfaces(mc.level)) {
            double y = surface.y();
            boolean under = cam.y < y;
            int roomHoles = softEdges ? EntityHoles.gather(mc.level, cam, y) : 0;
            BufferBuilder rb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
            LocalSurfaces.roomFaces(rb, surface.faces(), cam, y, 1.0F, 1.0F, 1.0F, true);
            IrisCompatibility.draw(rb.buildOrThrow(), RenderSystem.getShader(), true,
                    pass.surface(under, roomHoles, false));
        }
    }

    // Ship rooms' surfaces, faces and sides on the ship's grid, likewise bare.
    static void drawPackShips(Minecraft mc, PackPass pass, float partial) {
        boolean softEdges = RenderConfig.PLANE_SOFT_OCCLUSION.getAsBoolean();
        Vec3 cam = pass.cam;
        double surface = MurkField.openSurface(mc.level);
        for (ShipRooms.Ship ship : ShipRooms.ships()) {
            org.joml.Matrix4d toWorld = ship.faces().isEmpty() && ship.sides().isEmpty() ? null
                    : ShipRooms.toWorld(mc.level, ship, partial, SHIP_TO_WORLD);
            if (toWorld == null) {
                continue;
            }
            it.unimi.dsi.fastutil.ints.IntArrayList f = ShipRoomGeometry.submerged(ship.faces(), toWorld, surface, SHIP_FACES);
            it.unimi.dsi.fastutil.ints.IntArrayList sd = ShipRoomGeometry.submergedSides(ship.sides(), toWorld, surface, SHIP_SIDES);
            if (f.isEmpty() && sd.isEmpty()) {
                continue;
            }
            double faceY = f.isEmpty() ? ShipRooms.world(toWorld, sd.getInt(0) + 0.5, sd.getInt(1), sd.getInt(2) + 0.5, SHIP_W).y
                    : ShipRooms.world(toWorld, f.getInt(0) + 0.5, f.getInt(1), f.getInt(2) + 0.5, SHIP_W).y;
            boolean under = cam.y < faceY;
            int shipHoles = softEdges ? EntityHoles.gather(mc.level, cam, faceY) : 0;
            BufferBuilder rb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR);
            LocalSurfaces.shipFaces(rb, f, toWorld, cam, true);
            LocalSurfaces.shipSides(rb, sd, toWorld, cam, true);
            IrisCompatibility.draw(rb.buildOrThrow(), RenderSystem.getShader(), true,
                    pass.surface(under, shipHoles, false));
        }
    }

    // The uniforms this mod's code spliced into the pack's program reads for the surface. `columns`
    // leaves out where sealed rooms' air runs up through the surface (MurkColumns); a room's own air
    // line is drawn without it.
    static void packUniforms(int program, PackPass pass, boolean below, int holes, boolean columns) {
        assert pass != null && pass.cam != null : "uniforms without a pass";
        assert holes >= 0 : "negative hole count";
        Vec3 cam = pass.cam;
        double ax = pass.ax;
        double az = pass.az;
        float fadeStart = pass.fadeStart;
        float fadeEnd = pass.fadeEnd;
        float[] nd = pass.nearDither;
        float pixelSize = DITHER_PIXEL_SIZE;
        float depthValid = pass.depthValid;
        IrisCompatibility.uniform1f(program, "fogged_PixelSize", pixelSize);
        IrisCompatibility.uniform1i(program, "fogged_DebugView", RenderConfig.DEBUG_VIEW.get().ordinal());
        IrisCompatibility.uniform3f(program, "fogged_WorldOffset", (float) (cam.x - ax), (float) cam.y, (float) (cam.z - az));
        IrisCompatibility.sampler(program, "fogged_Waterline", WaterlineMap.textureId(), 1);
        IrisCompatibility.uniform4f(program, "fogged_WaterlineInfo", (float) (WaterlineMap.originX() - ax),
                (float) (WaterlineMap.originZ() - az), (float) WaterlineMap.size(), WaterlineMap.MAX_DIST);
        IrisCompatibility.uniform2f(program, "fogged_Fade", fadeStart, fadeEnd);
        IrisCompatibility.uniform4f(program, "fogged_NearDither", nd[0], nd[1], nd[2], nd[3]);
        IrisCompatibility.uniform1f(program, "fogged_HolesActive", below ? 1.0F : 0.0F);
        IrisCompatibility.uniform1i(program, "fogged_HoleCount", holes);
        IrisCompatibility.uniform4fv(program, "fogged_Holes", EntityHoles.BUF);
        IrisCompatibility.uniform1f(program, "fogged_DepthValid", depthValid);
        IrisCompatibility.sampler(program, "fogged_SceneDepth", SceneDepth.SCENE.depthTextureId(), 0);
        MurkFrame.bindToPack(program, ax, az, columns);
    }

}
