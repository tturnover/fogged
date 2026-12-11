package com.fogged.render;

import net.minecraft.world.level.Level;
import com.fogged.compat.SableCompatibility;
import com.fogged.air.AirFill;
import com.fogged.Fogged;
import com.fogged.air.AirtightSync;
import com.fogged.compat.IrisCompatibility;
import com.fogged.compat.SableClientCompat;

import java.util.ArrayList;
import java.util.IdentityHashMap;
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
 * Where the sealed rooms on Sable ships hold air, as the camera sees it this frame: per pixel, the depth
 * where its line of sight first goes into a room's air and where it first comes out again. The murk's
 * plane and volume leave out what lies between (fog_plane.fsh, murk_composite.fsh).
 *
 * <p>Sable keeps water out of its ships' hulls the same way (its water occlusion): each room's air is a
 * mesh of its outer faces, built once in the ship's own blocks and drawn every frame through the pose
 * Sable drew the ship with, its front faces into one depth buffer and its back faces into another. The
 * cut follows the hull exactly, whatever the ship's turn, with no grid of the world's to step along and
 * no limit on how many rooms there are -- where the per-block lookup it stands in for (ShipRooms'
 * textures) is a matrix of floats into a 64-block square, for four rooms at most, and stairs at every
 * tilted edge.
 *
 * <p>A room's air stops under the surface, while the surface runs through the block over it: each mesh
 * takes in the block over every top block of air too, so the plane is cut where it crosses that block.
 * Over the surface that block is clean air anyway; a roof there hides the plane itself.
 *
 * <p>Not under a shader pack, whose world is drawn by its own programs: there the lookup stays.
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
    private static TextureTarget close;
    private static TextureTarget far;
    private static boolean active;
    // For the debug HUD: rooms drawn last frame, whether the camera was in one, and why none if none.
    public static int lastRooms;
    public static boolean lastInside;
    public static String lastState = "no ship rooms";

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
        List<Matrix4f> poses = new ArrayList<>(rooms.size());
        List<Mesh> meshes = new ArrayList<>(rooms.size());
        boolean cameraInside = false;
        for (AirtightSync.ClientRoom room : rooms) {
            Matrix4d toWorld = SableClientCompat.plotToWorld(level, room.anchor(), partial);
            if (toWorld == null) {
                continue;
            }
            Mesh mesh = MESHES.computeIfAbsent(room.cells(), cells -> build(level, cells));
            if (mesh == null) {
                continue;
            }
            // Mesh blocks -> plot -> world -> camera-relative, in doubles: the plot is tens of millions
            // of blocks out. What is left for the float is a few blocks and a turn.
            Matrix4d m = new Matrix4d().translation(-cam.x, -cam.y, -cam.z).mul(toWorld)
                    .translate(mesh.origin().getX(), mesh.origin().getY(), mesh.origin().getZ());
            poses.add(new Matrix4f(view).mul(new Matrix4f(m)));
            meshes.add(mesh);
            if (!cameraInside) {
                Vector3d p = new Matrix4d(toWorld).invert().transformPosition(new Vector3d(cam.x, cam.y, cam.z));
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

        // Where each line of sight goes in: the faces toward the camera. From inside a room it is in
        // already, from the eye on.
        draw(close, cameraInside ? 0.0 : 1.0, GL11.GL_BACK, meshes, poses, projection, shader);
        // Where it comes out: the faces away from it.
        draw(far, 1.0, GL11.GL_FRONT, meshes, poses, projection, shader);

        GL11.glDisable(GL32.GL_DEPTH_CLAMP);
        GL11.glCullFace(GL11.GL_BACK);
        RenderSystem.depthFunc(GL11.GL_LEQUAL);
        RenderSystem.colorMask(true, true, true, true);
        GlStateManager._glBindFramebuffer(GL30.GL_FRAMEBUFFER, bound);
        GlStateManager._viewport(0, 0, main.width, main.height);
        active = true;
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
        List<AirtightSync.ClientRoom> out = new ArrayList<>();
        for (AirtightSync.ClientRoom r : AirtightSync.nearbyShips) {
            if (!r.cells().isEmpty()) {
                out.add(r);
            }
        }
        AirtightSync.ClientRoom own = AirtightSync.clientRoom;
        if (own.plot() && !own.cells().isEmpty() && out.stream().noneMatch(r -> r.anchor().equals(own.anchor()))) {
            out.add(own);
        }
        return out;
    }

    // Free the meshes of rooms no longer about.
    private static void prune(List<AirtightSync.ClientRoom> rooms) {
        if (MESHES.isEmpty()) {
            return;
        }
        Map<LongOpenHashSet, Boolean> live = new IdentityHashMap<>();
        for (AirtightSync.ClientRoom r : rooms) {
            live.put(r.cells(), Boolean.TRUE);
        }
        MESHES.entrySet().removeIf(e -> {
            if (live.containsKey(e.getKey())) {
                return false;
            }
            if (e.getValue() != null) {
                e.getValue().buffer().close();
            }
            return true;
        });
    }

    // The outer faces of a room's air and the block over each top block of it, wound to face out. Not
    // over a top block that is another ship's (a roof set on the room's walls, AirFill.holdForeign):
    // the room ends at that roof, and the block over it is outside, where the surface is the murk's own.
    private static Mesh build(Level level, LongOpenHashSet cells) {
        LongOpenHashSet volume = new LongOpenHashSet(cells);
        AirFill.Others others = cells.isEmpty() ? null : SableCompatibility.frames(level,
                List.of(new AirFill.Seed(BlockPos.of(cells.iterator().nextLong()), Direction.UP)), cells.size() + 8);
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (long c : cells) {
            long up = BlockPos.offset(c, Direction.UP);
            if (!cells.contains(up) && (others == null || !others.occupied(at.set(c)))) {
                volume.add(up);
            }
        }
        int ox = Integer.MAX_VALUE, oy = Integer.MAX_VALUE, oz = Integer.MAX_VALUE;
        for (long c : volume) {
            ox = Math.min(ox, BlockPos.getX(c));
            oy = Math.min(oy, BlockPos.getY(c));
            oz = Math.min(oz, BlockPos.getZ(c));
        }
        BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION);
        for (long c : volume) {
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
}
