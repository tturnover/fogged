package com.fogged;

import net.neoforged.neoforge.common.ModConfigSpec;

import static com.fogged.ConfigBuilders.*;
import static com.fogged.Config.*;

/** The client [plane] and [debug] options: how the surface and its vapour are drawn, and render diagnostics. */
public final class RenderConfig {
    private RenderConfig() {
    }

    // Loads the class, which defines its options in the builders; Config calls it in file order.
    static void define() {
        assert COMMON != null && CLIENT != null : "builders before options";
    }

    // ==== client [plane] : separation plane (and its cold-vapour layer) ====
    static {
        CLIENT.comment("The murk's visible surface: its colour, the foam along its waterline, and how it",
                "meets the blocks that cross it. Client-side, so a server cannot dictate any of it.");
        CLIENT.push("plane");
    }

    public static final ModConfigSpec.BooleanValue RENDER_PLANE = CLIENT
            .comment("Whether to render the semi-transparent separation plane at the surface.")
            .define("renderPlane", true);

    public static final ModConfigSpec.IntValue PLANE_COLOR = CLIENT
            .comment("Separation plane colour, as a packed ARGB integer (a colour picker edits this",
                    "directly). The alpha channel is ignored: the plane is always drawn opaque so it",
                    "reads as the same dense fog you see beneath it. Default is hex FF406440.")
            .defineInRange("planeColor", 0xFF406440, Integer.MIN_VALUE, Integer.MAX_VALUE);

    public static final ModConfigSpec.IntValue FOAM_COLOR = CLIENT
            .comment("Foam colour, as a packed ARGB integer. Alpha scales how strongly the foam shows.",
                    "Default is hex FF70947A.")
            .defineInRange("foamColor", 0xFF70947A, Integer.MIN_VALUE, Integer.MAX_VALUE);

    public static final ModConfigSpec.DoubleValue FOAM_WIDTH = CLIENT
            .comment("How far (in blocks) the white foam reaches from where the plane meets blocks and",
                    "entities. 0 disables the foam; larger = wider foam band around every edge.")
            .defineInRange("foamWidth", 2.25, 0.0, 8.0);

    public static final ModConfigSpec.BooleanValue PLANE_SOFT_OCCLUSION = CLIENT
            .comment("Soft-fade the plane and vapour against the silhouettes of blocks, mobs and machines",
                    "instead of a hard depth cut (uses a per-frame scene-depth snapshot -- see SceneDepth),",
                    "and open a soft disc around everything crossing the surface -- entities, and Sable's",
                    "ships and contraptions -- so it is not sliced by the surface. Water counts like a block",
                    "here: a fall or a current crossing the surface dissolves the surface around it too.",
                    "Off skips the snapshot and the per-frame crossing scan both (a small perf win) and cuts",
                    "every edge hard.",
                    "This reads the depth buffer of whatever framebuffer the pipeline is drawing into, which",
                    "other rendering mods and shader packs are free to move or replace: where that fails the",
                    "fade is wrong, or the whole plane is. Turn it off first when the murk looks wrong under",
                    "another rendering mod.")
            .define("planeSoftOcclusion", true);

    public static final ModConfigSpec.DoubleValue MURK_DARKNESS = CLIENT
            .comment("The surface's shadow, 0 to 1: how much darker the world under the surface is drawn,",
                    "by how deep under it each thing lies (full a few blocks down), seen from either side,",
                    "so sunlit ground and a shader pack's sunlight do not stay bright under the murk.",
                    "0 leaves the lighting alone. Scaled by vanilla's Darkness Effect accessibility slider.")
            .defineInRange("murkDarkness", 0.35, 0.0, 1.0);

    public static final ModConfigSpec.BooleanValue VOLUMETRIC_MURK = CLIENT
            .comment("Draw the murk under the surface as a volume the line of sight is marched through, rather",
                    "than as plain distance fog: the air in sealed rooms (on Sable ships too) and in nozzle",
                    "filters' spheres is left clear, and the murk's darkness is in the murk itself, deepening",
                    "with depth, instead of dimming everything under the surface. Without a shader pack only;",
                    "off is the plain distance fog.")
            .define("volumetricMurk", true);

    // ---- client [plane.dither] : the screen-door dither ----
    static {
        CLIENT.comment("The pixel dither: how the plane thins out around the camera, and the grain of every",
                "dithered edge. Under an Iris shader pack this is also how the whole murk is drawn.");
        CLIENT.push("dither");
    }

    public static final ModConfigSpec.BooleanValue PLANE_NEAR_DITHER = CLIENT
            .comment("Dissolve the plane into a pixel dither as the camera comes close to it, so the",
                    "surface opens up around the eye instead of snapping in as a hard sheet the moment",
                    "the head crosses it. The same near-camera dither Block Dithering gives blocks.")
            .define("planeNearDither", true);

    static { CLIENT.pop(); }   // [plane.dither]

    // ---- client [plane.vapor] : cold-vapour ("liquid nitrogen") layer ----
    static {
        CLIENT.comment("The cold-vapour layer: stacked mist sheets over the surface, terraced by a noise",
                "field so the plane never reads as dead flat.");
        CLIENT.push("vapor");
    }

    public static final ModConfigSpec.DoubleValue VAPOR_STRENGTH = CLIENT
            .comment("Overall vapour strength (alpha). Lower for a fainter mist, 0 to hide it entirely.")
            .defineInRange("vaporStrength", 0.95, 0.0, 1.0);

    static { CLIENT.pop(); }   // [plane.vapor]

    // ---- client [plane.motes] : specks adrift inside the murk ----
    static {
        CLIENT.comment("The specks drifting inside the murk -- the same puff the nozzle filter breathes out,",
                "hanging in the air around the camera so the murk reads as something you are inside of",
                "rather than a colour over the lens.");
        CLIENT.push("motes");
    }

    public static final ModConfigSpec.IntValue MOTES_PER_TICK = CLIENT
            .comment("How many specks are cast into the murk each tick while the camera is inside it. Each",
                    "one lives about half a second, so this is roughly a tenth of how many hang in the air",
                    "at once. 0 leaves the murk empty.")
            .defineInRange("motesPerTick", 6, 0, 64);

    static { CLIENT.pop(); }   // [plane.motes]

    static { CLIENT.pop(); }   // [plane]

    // ==== client [debug] : diagnostics for the render path ====
    static {
        CLIENT.comment("Ways of seeing what the renderer is doing: raw views of the buffers behind the",
                "murk, a readout of its state, and whether compatibility trouble is logged.");
        CLIENT.push("debug");
    }

    public static final ModConfigSpec.EnumValue<DebugView> DEBUG_VIEW = CLIENT
            .comment("Replace the separation plane with a raw view of one of the buffers that feed it.",
                    "OFF renders normally. FOAM shows the foam edge (red) and surface spots (blue).",
                    "SCENE_DEPTH shows the depth snapshot the soft edge samples -- flat blue means",
                    "nothing is being read. PLANE_OPACITY shows where the plane is solid (green, writes",
                    "depth) versus softened (red). DISSOLVE_HOLES shows the per-entity discs (green).",
                    "WATERLINE_MAP shows the raw foam distance field. SHIP_PEEL tints the whole screen by",
                    "where lines of sight go into (red) and come out of (green) Sable ship rooms' air, blue",
                    "where they run through some.")
            .defineEnum("debugView", DebugView.OFF);

    public static final ModConfigSpec.BooleanValue DEBUG_HUD = CLIENT
            .comment("Draw a text readout of the render state in the corner of the screen: surface height,",
                    "which side the camera is on, the plane's fade range, whether the scene-depth snapshot",
                    "was captured, how many entity dissolve holes are active, and the foam map's size.")
            .define("debugHud", false);

    static { CLIENT.pop(); }   // [debug]
}
