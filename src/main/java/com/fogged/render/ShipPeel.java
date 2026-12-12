package com.fogged.render;

import net.minecraft.world.level.Level;
import com.fogged.compat.SableCompatibility;
import com.fogged.compat.SableFrames;
import com.fogged.air.AirFill;
import com.fogged.Fogged;
import com.fogged.air.AirtightSync;
import com.fogged.compat.IrisCompatibility;
import com.fogged.compat.SableClientCompat;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Vector3d;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.lwjgl.opengl.GL32;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexFormat;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;

import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

/**
 * Where the sealed rooms on Sable ships hold air as the camera sees it: per pixel, the depth where the line
 * of sight goes into a room's air and comes out, drawn from each room's face mesh through the ship's pose
 * (as Sable's water occlusion does), so the murk's plane and volume skip what lies between. Each mesh takes
 * in the block over its top air, where the surface runs; not under a shader pack.
 */
@net.neoforged.fml.common.EventBusSubscriber(modid = Fogged.MODID, value = net.neoforged.api.distmarker.Dist.CLIENT)
public final class ShipPeel {

    private ShipPeel() {}

    // A frame the plane is not drawn in leaves last frame's depths behind: nothing reads them then.
    @net.neoforged.bus.api.SubscribeEvent
    static void onRenderFrame(net.neoforged.neoforge.client.event.RenderFrameEvent.Pre event) {
        active = false;
    }

    /** A room's mesh: its faces in blocks from {@code origin}, a corner of its plot. */
    private record Mesh(VertexBuffer buffer, BlockPos origin, LongOpenHashSet volume) {}

    // Per room's cells (the set as the server last sent it, so a new one means new air), its mesh.
    private static final Map<LongOpenHashSet, Mesh> MESHES = new IdentityHashMap<>();
    private static final int MAX_MESHES = 1024; // prune's walk; a room's mesh is one entry
    // Render thread scratch, reused every frame.
    private static final List<AirtightSync.ClientRoom> ROOMS = new ArrayList<>();
    private static final List<Mesh> DRAWN = new ArrayList<>();
    private static final List<Matrix4f> POSES = new ArrayList<>();
    private static final Map<LongOpenHashSet, Boolean> LIVE = new IdentityHashMap<>();
    private static final Matrix4d TO_WORLD = new Matrix4d();
    private static final Matrix4d MESH_TO_CAMERA = new Matrix4d();
    private static final Matrix4f POSE_F = new Matrix4f();
    private static final Vector3d CAM = new Vector3d();
    private static TextureTarget close;
    private static TextureTarget far;
    private static boolean active;
    // For the debug HUD: rooms drawn last frame, whether the camera was in one, and why none if none.
    private static int lastRooms;
    private static boolean lastInside;
    private static String lastState = "no ship rooms";

    /** Whether the buffers hold this frame's rooms, for the shaders to read. */
    static boolean active() {
        return active;
    }

    /**
     * Draw the rooms' depth for this frame: {@code view} and {@code projection} as the world is drawn with
     * them, the camera at {@code cam}. Leaves the framebuffer that was bound in place.
     */
    static void render(ClientLevel level, Vec3 cam, Matrix4f view, Matrix4f projection, float partial) {
        active = false;
        lastRooms = 0;
        lastInside = false;
        List<AirtightSync.ClientRoom> rooms = rooms();
        prune(rooms);
        if (rooms.isEmpty() || IrisCompatibility.shaderPackActive()) {
            lastState = rooms.isEmpty() ? "no ship rooms" : "off under a shader pack";
            return;
        }
        List<Matrix4f> poses = POSES;
        List<Mesh> meshes = DRAWN;
        meshes.clear();
        boolean cameraInside = false;
        for (AirtightSync.ClientRoom room : rooms) {
            Matrix4d toWorld = SableClientCompat.plotToWorld(level, room.anchor(), partial, TO_WORLD);
            Mesh mesh = toWorld == null ? null : mesh(level, room.cells());
            if (mesh == null) {
                continue;
            }
            // Mesh blocks -> plot -> world -> camera-relative, in doubles: the plot is tens of millions
            // of blocks out. What is left for the float is a few blocks and a turn.
            Matrix4d m = MESH_TO_CAMERA.translation(-cam.x, -cam.y, -cam.z).mul(toWorld)
                    .translate(mesh.origin().getX(), mesh.origin().getY(), mesh.origin().getZ());
            if (poses.size() <= meshes.size()) {
                poses.add(new Matrix4f()); // grows to the most rooms ever drawn at once, then reused
            }
            poses.get(meshes.size()).set(view).mul(POSE_F.set(m));
            meshes.add(mesh);
            if (!cameraInside) {
                Vector3d p = toWorld.invert().transformPosition(CAM.set(cam.x, cam.y, cam.z));
                cameraInside = mesh.volume().contains(BlockPos.asLong((int) Math.floor(p.x), (int) Math.floor(p.y),
                        (int) Math.floor(p.z)));
            }
        }
        if (meshes.isEmpty()) {
            lastState = rooms.size() + " ship rooms, none of their ships found";
            return;
        }
        lastRooms = meshes.size();
        lastInside = cameraInside;
        lastState = "drawn";
        drawDepths(meshes, poses, projection, cameraInside);
        active = true;
    }

    // Where each line of sight goes into the rooms (faces toward the camera, from the eye on when inside
    // one) and comes out (faces away), into close and far; puts back the framebuffer that was bound.
    private static void drawDepths(List<Mesh> meshes, List<Matrix4f> poses, Matrix4f projection, boolean cameraInside) {
        assert meshes.size() == poses.size() : "a pose per mesh";
        assert projection != null : "no projection";
        int bound = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        var main = Minecraft.getInstance().getMainRenderTarget();
        ensureTargets(main.width, main.height);
        RenderSystem.colorMask(false, false, false, false);
        RenderSystem.depthMask(true);
        RenderSystem.enableDepthTest();
        RenderSystem.depthFunc(GL11.GL_LESS);
        RenderSystem.enableCull();
        // Faces nearer than the near plane still count: from just outside a wall, or inside the room.
        GL11.glEnable(GL32.GL_DEPTH_CLAMP);
        ShaderInstance shader = GameRenderer.getPositionShader();
        draw(close, cameraInside ? 0.0 : 1.0, GL11.GL_BACK, meshes, poses, projection, shader);
        draw(far, 1.0, GL11.GL_FRONT, meshes, poses, projection, shader);
        GL11.glDisable(GL32.GL_DEPTH_CLAMP);
        GL11.glCullFace(GL11.GL_BACK);
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        RenderSystem.colorMask(true, true, true, true);
        GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, bound);
        GlStateManager._viewport(0, 0, main.width, main.height);
    }

    private static void draw(TextureTarget target, double clear, int cull, List<Mesh> meshes, List<Matrix4f> poses,
            Matrix4f projection, ShaderInstance shader) {
        target.bindWrite(true);
        RenderSystem.clearDepth(clear);
        RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
        GL11.glCullFace(cull);
        for (int i = 0; i < meshes.size(); i++) {
            VertexBuffer vb = meshes.get(i).buffer();
            vb.bind();
            vb.drawWithShader(poses.get(i), projection, shader);
        }
        VertexBuffer.unbind();
        RenderSystem.clearDepth(1.0);
    }

    /**
     * Bind the depth where each line of sight goes into a ship room's air to Sampler8 and where it comes
     * out to Sampler9, with ShipPeel 1 when they hold this frame's rooms. Then the shader takes no rooms
     * from the per-block lookup (ShipCount 0): the two would cut the same air twice, one of them in
     * stairs.
     */
    static void apply(ShaderInstance shader) {
        shader.safeGetUniform("ShipPeel").set(active ? 1.0F : 0.0F);
        if (active) {
            RenderSystem.setShaderTexture(8, close.getDepthTextureId());
            RenderSystem.setShaderTexture(9, far.getDepthTextureId());
            shader.safeGetUniform("ShipCount").set(0);
        } else {
            RenderSystem.setShaderTexture(8, 0);
            RenderSystem.setShaderTexture(9, 0);
        }
    }

    // The ship rooms near the local player: every one the server has told of, and the one they stand in.
    private static List<AirtightSync.ClientRoom> rooms() {
        assert ROOMS.size() <= MAX_MESHES : "room list overflowed";
        assert AirtightSync.nearbyShips() != null : "no nearby rooms list";
        List<AirtightSync.ClientRoom> out = ROOMS;
        out.clear();
        AirtightSync.ClientRoom own = AirtightSync.clientRoom();
        boolean ownListed = false;
        for (AirtightSync.ClientRoom r : AirtightSync.nearbyShips()) {
            if (!r.cells().isEmpty()) {
                out.add(r);
                ownListed |= r.anchor().equals(own.anchor());
            }
        }
        if (own.plot() && !own.cells().isEmpty() && !ownListed) {
            out.add(own);
        }
        return out;
    }

    // The room's mesh, built the first time it is asked for (null when it has none).
    private static Mesh mesh(ClientLevel level, LongOpenHashSet cells) {
        Mesh mesh = MESHES.get(cells);
        if (mesh == null) {
            mesh = build(level, cells); // a room with no mesh yet is tried again next frame
            if (mesh != null) {
                MESHES.put(cells, mesh);
            }
        }
        return mesh;
    }

    // Free the meshes of rooms no longer about.
    private static void prune(List<AirtightSync.ClientRoom> rooms) {
        if (MESHES.isEmpty()) {
            return;
        }
        Map<LongOpenHashSet, Boolean> live = LIVE;
        live.clear();
        for (AirtightSync.ClientRoom r : rooms) {
            live.put(r.cells(), Boolean.TRUE);
        }
        Iterator<Map.Entry<LongOpenHashSet, Mesh>> it = MESHES.entrySet().iterator();
        for (int n = 0; n < MAX_MESHES && it.hasNext(); n++) {
            Map.Entry<LongOpenHashSet, Mesh> e = it.next();
            if (live.containsKey(e.getKey())) {
                continue;
            }
            if (e.getValue() != null) {
                e.getValue().buffer().close();
            }
            it.remove();
        }
    }

    // The outer faces of a room's air and the block over each top block of it, wound to face out. Not
    // over a top block that is another ship's (a roof set on the room's walls, AirFillWalk.holdForeign):
    // the room ends at that roof, and the block over it is outside, where the surface is the murk's own.
    private static Mesh build(Level level, LongOpenHashSet cells) {
        LongOpenHashSet volume = new LongOpenHashSet(cells);
        AirFill.Others others = cells.isEmpty() ? null : SableFrames.frames(level,
                List.of(new AirFill.Seed(BlockPos.of(cells.iterator().nextLong()), Direction.UP)), cells.size() + 8);
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (it.unimi.dsi.fastutil.longs.LongIterator cIt = cells.iterator(); cIt.hasNext();) {
            long c = cIt.nextLong();
            long up = BlockPos.offset(c, Direction.UP);
            if (!cells.contains(up) && (others == null || !others.occupied(at.set(c)))) {
                volume.add(up);
            }
        }
        int ox = Integer.MAX_VALUE, oy = Integer.MAX_VALUE, oz = Integer.MAX_VALUE;
        for (it.unimi.dsi.fastutil.longs.LongIterator cIt = volume.iterator(); cIt.hasNext();) {
            long c = cIt.nextLong();
            ox = Math.min(ox, BlockPos.getX(c));
            oy = Math.min(oy, BlockPos.getY(c));
            oz = Math.min(oz, BlockPos.getZ(c));
        }
        BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION);
        for (it.unimi.dsi.fastutil.longs.LongIterator cIt = volume.iterator(); cIt.hasNext();) {
            long c = cIt.nextLong();
            int x = BlockPos.getX(c) - ox, y = BlockPos.getY(c) - oy, z = BlockPos.getZ(c) - oz;
            for (Direction d : Direction.values()) {
                if (volume.contains(BlockPos.offset(c, d))) {
                    continue;
                }
                for (float[] v : FACES[d.ordinal()]) {
                    bb.addVertex(x + v[0], y + v[1], z + v[2]);
                }
            }
        }
        MeshData data = bb.build();
        if (data == null) {
            return null;
        }
        VertexBuffer vb = new VertexBuffer(VertexBuffer.Usage.STATIC);
        vb.bind();
        vb.upload(data);
        VertexBuffer.unbind();
        return new Mesh(vb, new BlockPos(ox, oy, oz), volume);
    }

    // Each face of a unit block, by Direction ordinal, its corners counter-clockwise seen from outside.
    private static final float[][][] FACES = {
            { {0, 0, 0}, {1, 0, 0}, {1, 0, 1}, {0, 0, 1} }, // DOWN
            { {0, 1, 0}, {0, 1, 1}, {1, 1, 1}, {1, 1, 0} }, // UP
            { {0, 0, 0}, {0, 1, 0}, {1, 1, 0}, {1, 0, 0} }, // NORTH
            { {0, 0, 1}, {1, 0, 1}, {1, 1, 1}, {0, 1, 1} }, // SOUTH
            { {0, 0, 0}, {0, 0, 1}, {0, 1, 1}, {0, 1, 0} }, // WEST
            { {1, 0, 0}, {1, 1, 0}, {1, 1, 1}, {1, 0, 1} }, // EAST
    };

    private static void ensureTargets(int w, int h) {
        if (close != null && close.width == w && close.height == h) {
            return;
        }
        if (close != null) {
            close.destroyBuffers();
            far.destroyBuffers();
        }
        close = new TextureTarget(w, h, true, Minecraft.ON_OSX);
        far = new TextureTarget(w, h, true, Minecraft.ON_OSX);
    }

    /** Last frame's lastRooms, for the debug HUD. */
    public static int lastRooms() {
        return lastRooms;
    }

    /** Last frame's lastInside, for the debug HUD. */
    public static boolean lastInside() {
        return lastInside;
    }

    /** Last frame's lastState, for the debug HUD. */
    public static String lastState() {
        return lastState;
    }
}
