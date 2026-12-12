package com.fogged;

import com.fogged.murk.RuleEntries;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.common.ModConfigSpec;

import static com.fogged.ConfigBuilders.*;
import static com.fogged.MurkConfig.*;
import static com.fogged.PackConfig.*;
import static com.fogged.CompatConfig.*;
import static com.fogged.AirConfig.*;
import static com.fogged.WorldgenConfig.*;
import static com.fogged.RenderConfig.*;

// Mod config in two specs: gameplay is COMMON, so a server decides it, and what the client draws is CLIENT, a
// local preference no server can dictate. Every option is a scalar, boolean, enum or string list (colours as
// ARGB ints), so config screens give each a real widget.
public class Config {


    // How far under the visible surface a player's eyes go before the murk works on them (breathing,
    // cold, thirst): the head skims the surface unharmed.
    public static final double EFFECTS_DIP = 0.2;

    // Constants mirrored in GLSL, kept in sync by hand: FogPlaneRenderer.NOISE_ANCHOR with
    // NOISE_PERIOD_BLOCKS in fog_plane.fsh, fog_vapor.fsh, noise_field.fsh and IrisShaderPatcher;
    // MAX_ENTITY_HOLES (32) with fog_plane's loop bound and EntityHoles[128] and fogged_iris.glsl's
    // fogged_Holes; DebugView ordinals with fog_plane.fsh's DebugView branches.

    /** What the plane shader draws instead of the plane, for diagnosing the render path. */
    public enum DebugView {
        /** Normal rendering. */
        OFF,
        /** Red = foam edge factor, blue = surface-spot shading. */
        FOAM,
        /** The scene-depth snapshot the soft edge samples: grey = depth, blue = nothing behind. */
        SCENE_DEPTH,
        /** The plane's own opacity: green where it is solid (writes depth), red where it is softened. */
        PLANE_OPACITY,
        /** The per-entity dissolve discs (green), as gated by which side the camera is on. */
        DISSOLVE_HOLES,
        /** The raw waterline map: red = distance to a crossing solid/entity, green = to a plant, blue = to something merely near the surface. */
        WATERLINE_MAP,
        /**
         * The ship rooms' depths (ShipPeel), over the whole screen: red where a line of sight goes into a
         * room's air, green where it comes out, blue where it runs through some.
         */
        SHIP_PEEL
    }

    // Sections are pushed and popped in static blocks, which run in declaration order with the field
    // initializers (JLS 12.4.2); the two builders are independent.


    // Options are defined in file order, then built; the section classes load here and nowhere first.
    static {
        MurkConfig.define();
        PackConfig.define();
        CompatConfig.define();
        AirConfig.define();
        WorldgenConfig.define();
        RenderConfig.define();
    }

    public static final ModConfigSpec COMMON_SPEC = COMMON.build();
    public static final ModConfigSpec CLIENT_SPEC = CLIENT.build();

    // --- the murk's height schedule: see murk/MurkSchedule ---

    static List<String> defaultSchedule() {
        return new ArrayList<>(List.of("0=-30", "10=40", "80=100"));
    }

    // Wool alone: cheap, dyeable, and it reads as a float rather than structure; Sable's own light tags are
    // there for a pack to add. #fogged:floats ships empty for other mods' hull materials, at strength 1, as a
    // tag carries no number.
    static List<String> defaultSableFloatBlocks() {
        return new ArrayList<>(List.of("#minecraft:wool=1", "#fogged:floats=1"));
    }

    // --- dimension set ---

    static List<String> defaultDimensions() {
        return new ArrayList<>(List.of("minecraft:overworld"));
    }

    private static List<? extends String> cachedDimensionList;
    private static Set<ResourceLocation> dimensionIds = Set.of();
    private static boolean everyDimension;

    private static void ensureDimensions() {
        assert DIMENSIONS != null : "no dimension option";
        List<? extends String> raw = synced(DIMENSIONS);
        if (raw == cachedDimensionList) {
            return;
        }
        cachedDimensionList = raw;
        boolean all = false;
        Set<ResourceLocation> ids = new HashSet<>();
        for (String s : raw) {
            if (s.trim().equals("*")) {
                all = true;
                continue;
            }
            ResourceLocation id = ResourceLocation.tryParse(RuleEntries.withNamespace(s));
            if (id != null) {
                ids.add(id);
            }
        }
        everyDimension = all;
        dimensionIds = ids;
    }

    /**
     * True when the murk exists in this level's dimension at all; everything that reads the surface is behind
     * it. Not memoized, being one set lookup.
     */
    public static boolean dimensionEnabled(Level level) {
        if (level == null) {
            return false;
        }
        ensureDimensions();
        return everyDimension || dimensionIds.contains(level.dimension().location());
    }

    // --- allowed-mob set ---

    // The warden by name, so that whoever disagrees can take it out here rather than having to write a
    // datapack, and the mod's own tag alongside it for a mod whose creature belongs down there to join.
    // The tag ships empty: it is an opening for other people, not a hiding place for this mod's
    // choices. (The mod's own mobs are auto-allowed by namespace in mobAllowedUnderFog.)
    static List<String> defaultAllowedMobs() {
        return new ArrayList<>(List.of("minecraft:warden", "#fogged:breathes_murk"));
    }

    // The burners the murk knows about are in #fogged:snuffed_devices, which FogSnuff asks whether or
    // not this list names it, so nothing here has to. What is left is the glob: a tag names blocks one
    // by one and cannot match a family that may not be installed to be enumerated.
    static List<String> defaultSnuffedDevices() {
        return new ArrayList<>(List.of("simulated:*_portable_engine"));
    }

    // Empty on purpose: what the murk wilts is #fogged:scoured (the Plant Scouring datapack fills it); this
    // list is one world's additions.
    static List<String> defaultScouredBlocks() {
        return new ArrayList<>();
    }

    // Empty on purpose: every shipped conversion is a datapack now (FoggedDatapacks), one switch each; this
    // list is a world's own.
    static List<String> defaultTransforms() {
        return new ArrayList<>();
    }

    private static List<? extends String> cachedMobsList;
    private static Set<ResourceLocation> allowedMobIds = new HashSet<>();
    // Kept as keys rather than resolved: what a tag holds comes from datapacks and changes on a reload
    // without this list changing.
    private static List<TagKey<EntityType<?>>> allowedMobTags = List.of();

    private static void ensureAllowedMobs() {
        List<? extends String> raw = ALLOWED_MOBS.get();
        if (raw == cachedMobsList) {
            return;
        }
        cachedMobsList = raw;
        Set<ResourceLocation> ids = new HashSet<>();
        List<TagKey<EntityType<?>>> tags = new ArrayList<>();
        for (String entry : raw) {
            String s = entry.trim();
            if (s.isEmpty()) {
                continue;
            }
            boolean isTag = s.startsWith("#");
            ResourceLocation id = ResourceLocation.tryParse(RuleEntries.withNamespace(isTag ? s.substring(1) : s));
            if (id == null) {
                continue;
            }
            if (isTag) {
                tags.add(TagKey.create(Registries.ENTITY_TYPE, id));
            } else {
                ids.add(id);
            }
        }
        allowedMobIds = ids;
        allowedMobTags = List.copyOf(tags);
    }

    // True if the entity type may live under the fog: the mod's own mobs always, others only on allowedMobs;
    // unregistered types never.
    public static boolean mobAllowedUnderFog(EntityType<?> type) {
        ensureAllowedMobs();
        ResourceLocation id = BuiltInRegistries.ENTITY_TYPE.getKey(type);
        if (id == null) {
            return false;
        }
        if (id.getNamespace().equals(Fogged.MODID) || allowedMobIds.contains(id)) {
            return true;
        }
        for (TagKey<EntityType<?>> tag : allowedMobTags) {
            if (type.is(tag)) {
                return true;
            }
        }
        return false;
    }

    // --- colour helpers ---

    // These are read every frame by the renderers, so the unpacked result is cached and only rebuilt
    // when the packed config value actually changes -- avoids per-frame float[] garbage. The returned
    // arrays are shared and treated as read-only by every caller.
    private static int planeColorRaw = 0;
    private static float[] planeColorCache;

    public static float[] planeColor() {
        int packed = PLANE_COLOR.getAsInt();
        if (planeColorCache == null || packed != planeColorRaw) {
            planeColorRaw = packed;
            planeColorCache = unpackArgb(packed);
        }
        return planeColorCache;
    }

    private static int foamColorRaw = 0;
    private static float[] foamColorCache;

    // Also read server-side (FogScour/ItemScour steam, nozzle filter puffs), where the CLIENT config is
    // never loaded on a dedicated server -- reading it there throws, so fall back to the default colour.
    public static float[] foamColor() {
        int packed = CLIENT_SPEC.isLoaded() ? FOAM_COLOR.getAsInt() : FOAM_COLOR.getDefault();
        if (foamColorCache == null || packed != foamColorRaw) {
            foamColorRaw = packed;
            foamColorCache = unpackArgb(packed);
        }
        return foamColorCache;
    }

    // Vapour colour = plane colour + per-channel offset (clamped), with the configured strength as alpha.
    private static float[] vaporColorCache;
    private static float[] planeColorForVapor;
    private static double vaporStrengthRaw = Double.NaN;

    // The vapour is the plane's colour lightened toward an icy white-blue, so it tracks the plane but
    // reads apart from it.
    private static final float[] VAPOR_OFFSET = { 0.45F, 0.50F, 0.55F };

    public static float[] vaporColor() {
        assert planeColor().length >= 4 : "plane colour has no rgba";
        assert VAPOR_STRENGTH != null : "no vapour option";
        float[] plane = planeColor();
        double strength = VAPOR_STRENGTH.get();
        if (vaporColorCache == null || plane != planeColorForVapor || strength != vaporStrengthRaw) {
            planeColorForVapor = plane;
            vaporStrengthRaw = strength;
            vaporColorCache = new float[] {
                    clamp01(plane[0] + VAPOR_OFFSET[0]),
                    clamp01(plane[1] + VAPOR_OFFSET[1]),
                    clamp01(plane[2] + VAPOR_OFFSET[2]),
                    (float) strength };
        }
        return vaporColorCache;
    }

    private static float clamp01(float v) {
        return v < 0.0F ? 0.0F : Math.min(v, 1.0F);
    }

    /** Unpacks a packed ARGB int into {@code float[]{r, g, b, a}} in 0..1. */
    static float[] unpackArgb(int packed) {
        return new float[] {
                ((packed >> 16) & 0xFF) / 255.0F,
                ((packed >> 8) & 0xFF) / 255.0F,
                (packed & 0xFF) / 255.0F,
                ((packed >>> 24) & 0xFF) / 255.0F };
    }

    // The server's gameplay values on a remote client: NeoForge syncs only SERVER configs, so ConfigSync
    // sends these and every client read goes through synced(), or players would see the surface in one place
    // and suffocate at another. Never set on a server or an integrated server's client.

    /** The gameplay options a client reads, and so the ones a server sends it. */
    static final List<ModConfigSpec.ConfigValue<?>> SYNCED = List.of(
            DIMENSIONS, PLANE_HEIGHT_SCHEDULE, PLANE_HEIGHT_CYCLE,
            OVERDAY_OFFSET_NOON, OVERDAY_OFFSET_MIDNIGHT,
            FOG_DISTANCE,
            PLAYER_SUFFOCATION, AIR_LOSS_PER_TICK, FOG_WALKER_FILTER_BLACKLIST,
            DEPTH_SCALING, DEPTH_SCALING_BLOCKS, DEPTH_SCALING_PERCENT,
            CLEARINGS, CLEARING_SPACING, CLEARING_CHANCE, CLEARING_MIN_RADIUS, CLEARING_MAX_RADIUS,
            CLEARING_GORGE_CHANCE, CLEARING_OPEN_CHANCE, CLEARING_FLOOR);

    private static volatile Map<ModConfigSpec.ConfigValue<?>, Object> serverValues;

    /** {@code value}'s setting: the server's while one is held (see above), this side's own otherwise. */
    @SuppressWarnings("unchecked")
    public static <T> T synced(ModConfigSpec.ConfigValue<T> value) {
        Map<ModConfigSpec.ConfigValue<?>, Object> server = serverValues;
        if (server != null) {
            Object v = server.get(value);
            if (v != null) {
                return (T) v;
            }
        }
        return value.get();
    }

    /**
     * Takes the server's values (keyed by dotted config path), or drops them with {@code null}. A value
     * that fails its option's own validation -- a newer server's option, say -- is skipped, so that
     * option falls back to this side's file rather than trusting it.
     */
    static void acceptServerValues(Map<String, Object> byPath) {
        assert byPath == null || byPath.size() < 1 << 16 : "synced value count " + byPath.size();
        assert SYNCED != null && !SYNCED.isEmpty() : "no synced values";
        if (byPath == null) {
            serverValues = null;
        } else {
            Map<ModConfigSpec.ConfigValue<?>, Object> accepted = new IdentityHashMap<>();
            for (ModConfigSpec.ConfigValue<?> value : SYNCED) {
                Object v = byPath.get(String.join(".", value.getPath()));
                if (v != null && value.getSpec().test(v)) {
                    accepted.put(value, v);
                }
            }
            serverValues = accepted;
        }
        com.fogged.murk.MurkSchedule.forget(); // the surface is memoized per day time; the schedule may differ
    }
}
