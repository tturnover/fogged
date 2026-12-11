package com.fogged.debug;

import com.fogged.murk.MurkField;

import com.fogged.Config;
import com.fogged.Fogged;
import com.fogged.air.AirtightSync;
import com.fogged.compat.SableClientCompat;
import com.fogged.render.ShipPeel;
import com.fogged.render.ShipRooms;
import com.fogged.render.WaterlineMap;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Locale;

import org.joml.Matrix4d;
import org.joml.Vector3d;

import com.mojang.logging.LogUtils;

import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.core.BlockPos;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/**
 * A development aid: drives the client from a file, so the game can be looked at without anyone at the
 * keyboard. Off unless the {@code fogged.autopilot} system property names the file. Every second the file
 * is read again and the lines added since run, one at a time:
 * <ul>
 * <li>{@code cmd <command>} -- a chat command, without its slash, as the player;</li>
 * <li>{@code look <yaw> <pitch>} -- turn the player's head;</li>
 * <li>{@code wait <ticks>} -- do nothing for that long;</li>
 * <li>{@code use} -- one right-click; {@code sneak on|off} -- hold or let go of sneak;</li>
 * <li>{@code shot <name>} -- a screenshot, run/screenshots/{@code name}.png;</li>
 * <li>{@code gui on|off} -- the HUD and the debug text, shown or hidden;</li>
 * <li>{@code view <DebugView>} -- the debug view, as the config's debugView;</li>
 * <li>{@code set <FIELD> <value>} -- a setting, by its field in {@link Config}, such as {@code set VAPOR_STRENGTH 0};</li>
 * <li>{@code skip <part>...} -- leave those draws out (FogPlaneRenderer: main, rooms, ships); none: all back;</li>
 * <li>{@code ships} -- log every ship room's world position;</li>
 * <li>{@code state} -- log where the camera is;</li>
 * <li>{@code quit} -- close the game.</li>
 * </ul>
 * Each line is logged as it runs, with {@code [autopilot]} in front.
 */
@EventBusSubscriber(modid = Fogged.MODID, value = Dist.CLIENT)
public final class AutoPilot {

    private AutoPilot() {}

    private static final org.slf4j.Logger LOGGER = LogUtils.getLogger();
    private static final String FILE = System.getProperty("fogged.autopilot", "");
    private static final ArrayDeque<String> QUEUE = new ArrayDeque<>();
    private static int consumed;
    private static int waiting;
    private static int ticks;
    private static boolean cleared;
    private static final java.util.Set<String> SKIPPED = new java.util.HashSet<>();

    /** Whether a draw is left out for a look at what the others do. */
    public static boolean skip(String part) {
        return !SKIPPED.isEmpty() && SKIPPED.contains(part);
    }

    @SubscribeEvent
    static void onTick(ClientTickEvent.Post event) {
        if (FILE.isEmpty()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        mc.options.pauseOnLostFocus = false;
        if (++ticks % 20 == 0) {
            read();
        }
        if (mc.player == null || mc.level == null) {
            return;
        }
        if (waiting > 0) {
            waiting--;
            return;
        }
        String line = QUEUE.peek();
        if (line != null && line.startsWith("shot") && !cleared) {
            // Chat clears a frame before the shot, so the picture is not under the commands' replies.
            mc.gui.getChat().clearMessages(false);
            cleared = true;
            return;
        }
        cleared = false;
        line = QUEUE.poll();
        if (line == null) {
            return;
        }
        LOGGER.info("[autopilot] {}", line);
        try {
            run(mc, line.trim());
        } catch (RuntimeException e) {
            LOGGER.warn("[autopilot] failed: {}", line, e);
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void set(String[] a) {
        try {
            var value = (net.neoforged.neoforge.common.ModConfigSpec.ConfigValue) Config.class.getField(a[0]).get(null);
            Object now = value.get();
            Object next = now instanceof Boolean ? Boolean.valueOf(a[1])
                    : now instanceof Integer ? Integer.valueOf(a[1])
                    : now instanceof Double ? Double.valueOf(a[1])
                    : now instanceof Enum<?> e ? Enum.valueOf(e.getDeclaringClass(), a[1].toUpperCase(Locale.ROOT))
                    : a[1];
            value.set(next);
            LOGGER.info("[autopilot] {} = {} (was {})", a[0], next, now);
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOGGER.warn("[autopilot] cannot set {}", String.join(" ", a), e);
        }
    }

    private static void read() {
        try {
            List<String> lines = Files.readAllLines(Path.of(FILE), StandardCharsets.UTF_8);
            for (int i = consumed; i < lines.size(); i++) {
                String l = lines.get(i).trim();
                if (!l.isEmpty() && !l.startsWith("#")) {
                    QUEUE.add(l);
                }
            }
            consumed = Math.max(consumed, lines.size());
        } catch (IOException e) {
            // Not written yet.
        }
    }

    private static void run(Minecraft mc, String line) {
        String[] w = line.split("\\s+", 2);
        String arg = w.length > 1 ? w[1] : "";
        switch (w[0].toLowerCase(Locale.ROOT)) {
            case "cmd" -> mc.player.connection.sendCommand(arg.startsWith("/") ? arg.substring(1) : arg);
            case "look" -> {
                String[] a = arg.split("\\s+");
                mc.player.setYRot(Float.parseFloat(a[0]));
                mc.player.setXRot(Float.parseFloat(a[1]));
                mc.player.yRotO = mc.player.getYRot();
                mc.player.xRotO = mc.player.getXRot();
            }
            case "wait" -> waiting = Integer.parseInt(arg.trim());
            case "set" -> set(arg.trim().split("\\s+"));
            case "skip" -> {
                SKIPPED.clear();
                SKIPPED.addAll(java.util.Arrays.asList(arg.trim().split("\\s+")));
            }
            case "gui" -> mc.options.hideGui = arg.trim().equalsIgnoreCase("off");
            case "shot" -> Screenshot.grab(mc.gameDirectory, arg.trim() + ".png", mc.getMainRenderTarget(),
                    c -> LOGGER.info("[autopilot] {}", c.getString()));
            case "view" -> Config.DEBUG_VIEW.set(Config.DebugView.valueOf(arg.trim().toUpperCase(Locale.ROOT)));
            case "ships" -> {
                for (AirtightSync.ClientRoom r : AirtightSync.nearbyShips) {
                    Matrix4d m = SableClientCompat.plotToWorld(mc.level, r.anchor(), 1.0F);
                    int x0 = Integer.MAX_VALUE, y0 = x0, z0 = x0, x1 = Integer.MIN_VALUE, y1 = x1, z1 = x1;
                    for (long c : r.cells()) {
                        x0 = Math.min(x0, BlockPos.getX(c)); x1 = Math.max(x1, BlockPos.getX(c));
                        y0 = Math.min(y0, BlockPos.getY(c)); y1 = Math.max(y1, BlockPos.getY(c));
                        z0 = Math.min(z0, BlockPos.getZ(c)); z1 = Math.max(z1, BlockPos.getZ(c));
                    }
                    String where = "no pose";
                    if (m != null) {
                        Vector3d lo = m.transformPosition(new Vector3d(x0, y0, z0));
                        Vector3d mid = m.transformPosition(new Vector3d((x0 + x1 + 1) / 2.0, (y0 + y1 + 1) / 2.0, (z0 + z1 + 1) / 2.0));
                        where = String.format(Locale.ROOT, "air from plot %d..%d,%d..%d,%d..%d; world centre %.2f %.2f %.2f, lowest corner %.2f %.2f %.2f",
                                x0, x1, y0, y1, z0, z1, mid.x, mid.y, mid.z, lo.x, lo.y, lo.z);
                    }
                    LOGGER.info("[autopilot] ship room {} cells: {}", r.cells().size(), where);
                }
                for (ShipRooms.Ship sh : ShipRooms.ships()) {
                    StringBuilder fb = new StringBuilder();
                    for (int i = 0; i < sh.faces().size(); i += 4) {
                        fb.append(' ').append(sh.faces().getInt(i) - sh.ox()).append(',').append(sh.faces().getInt(i + 1) - sh.oy())
                                .append(',').append(sh.faces().getInt(i + 2) - sh.oz());
                    }
                    StringBuilder cb = new StringBuilder();
                    for (long c : sh.cells()) {
                        cb.append(' ').append(BlockPos.getX(c) - sh.ox()).append(',').append(BlockPos.getY(c) - sh.oy())
                                .append(',').append(BlockPos.getZ(c) - sh.oz());
                    }
                    LOGGER.info("[autopilot] ship faces (x,y,z from {} {} {}):{}", sh.ox(), sh.oy(), sh.oz(), fb);
                    LOGGER.info("[autopilot] ship cells:{}", cb);
                    var lv = mc.level;
                    StringBuilder below = new StringBuilder();
                    for (int i = 0; i < sh.faces().size(); i += 4) {
                        BlockPos u = new BlockPos(sh.faces().getInt(i), sh.faces().getInt(i + 1) - 1, sh.faces().getInt(i + 2));
                        below.append(' ').append(lv.getBlockState(u).getBlock().getDescriptionId().replace("block.minecraft.", ""));
                    }
                    LOGGER.info("[autopilot] under faces:{}", below);
                }
                AirtightSync.ClientRoom own = AirtightSync.clientRoom;
                LOGGER.info("[autopilot] own room: plot {} cells {}", own.plot(), own.cells().size());
            }
            case "state" -> {
                var cam = mc.gameRenderer.getMainCamera().getPosition();
                LOGGER.info(String.format(Locale.ROOT, "[autopilot] camera %.2f %.2f %.2f yaw %.1f pitch %.1f; surface %.2f; peel rooms %d inside %s",
                        cam.x, cam.y, cam.z, mc.player.getYRot(), mc.player.getXRot(), MurkField.openSurface(mc.level),
                        ShipPeel.lastRooms, ShipPeel.lastInside));
                for (AirtightSync.ClientRoom r : AirtightSync.nearbyShips) {
                    Matrix4d m = SableClientCompat.plotToWorld(mc.level, r.anchor(), 1.0F);
                    if (m == null) {
                        continue;
                    }
                    Vector3d p = new Matrix4d(m).invert().transformPosition(new Vector3d(cam.x, cam.y, cam.z));
                    BlockPos c = BlockPos.containing(p.x, p.y, p.z);
                    Vector3d back = m.transformPosition(new Vector3d(p));
                    LOGGER.info("[autopilot] pose {} ; camera back to world {}", m, back);
                    StringBuilder layer = new StringBuilder();
                    for (long l : r.cells()) {
                        if (BlockPos.getY(l) == c.getY()) {
                            layer.append(' ').append(BlockPos.getX(l) - c.getX()).append(',').append(BlockPos.getZ(l) - c.getZ());
                        }
                    }
                    LOGGER.info(String.format(Locale.ROOT, "[autopilot] camera in plot %.2f %.2f %.2f, cell held %s; cells in its layer (dx,dz):%s",
                            p.x, p.y, p.z, r.cells().contains(c.asLong()), layer));
                }
            }
            case "floats" -> {
                var server = mc.getSingleplayerServer();
                if (server != null) {
                    var dimKey = mc.level.dimension();
                    server.execute(() -> {
                        for (String fl : com.fogged.compat.SableBuoyancy.describeFloats(server.getLevel(dimKey))) {
                            LOGGER.info("[autopilot] " + fl);
                        }
                    });
                }
            }
            case "hulls" -> {
                var container = dev.ryanhcode.sable.api.sublevel.SubLevelContainer.getContainer(mc.level);
                if (container != null) {
                    for (var sub : container.getAllSubLevels()) {
                        var bb = sub.boundingBox();
                        LOGGER.info(String.format(Locale.ROOT, "[autopilot] sub-level %.2f..%.2f, %.2f..%.2f, %.2f..%.2f pose %s",
                                bb.minX(), bb.maxX(), bb.minY(), bb.maxY(), bb.minZ(), bb.maxZ(), sub.logicalPose()));
                    }
                }
            }
            case "foamdump" -> {
                String[] fa = arg.trim().split("\\s+");
                for (String fl : WaterlineMap.dump(mc.level, Double.parseDouble(fa[0]), Double.parseDouble(fa[1]), Integer.parseInt(fa[2]))) {
                    LOGGER.info("[autopilot] foam {}", fl);
                }
            }
            case "use" -> net.minecraft.client.KeyMapping.click(mc.options.keyUse.getKey()); // one right-click, next tick
            case "sneak" -> mc.options.keyShift.setDown(arg.trim().equalsIgnoreCase("on"));
            case "quit" -> mc.stop();
            default -> LOGGER.warn("[autopilot] unknown: {}", line);
        }
    }
}
