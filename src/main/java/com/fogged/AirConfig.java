package com.fogged;

import com.fogged.murk.RuleEntries;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.neoforged.neoforge.common.ModConfigSpec;

import static com.fogged.ConfigBuilders.*;
import static com.fogged.Config.*;

/** The [suffocation], [compressor] and [pockets] options: breathing in the murk, compressors and sealed rooms, trapped air. */
public final class AirConfig {
    private AirConfig() {
    }

    // Loads the class, which defines its options in the builders; Config calls it in file order.
    static void define() {
        assert COMMON != null && CLIENT != null : "builders before options";
    }

    // ==== common [suffocation] : what the murk does to the things breathing in it ====
    static {
        COMMON.comment("What the murk does to the things breathing in it -- players and mobs -- and how",
                "much worse that gets with depth.");
        COMMON.push("suffocation");
    }

    public static final ModConfigSpec.BooleanValue PLAYER_SUFFOCATION = COMMON
            .comment("Whether players drown under the surface: their air bar drains at",
                    "airLossPerTick and runs out into drowning damage. Off lets them breathe under the",
                    "fog freely, leaving only the fog itself. Mobs are unaffected either way.")
            .define("playerSuffocation", true);

    public static final ModConfigSpec.IntValue AIR_LOSS_PER_TICK = COMMON
            .comment("Air a player loses per tick (out of 300) while below the surface.",
                    "Higher = drown faster.")
            .defineInRange("airLossPerTick", 1, 1, 300);

    public static final ModConfigSpec.BooleanValue DEPTH_SCALING = COMMON
            .comment("Make the murk bite harder the deeper you go: air drains faster and nozzle-filter",
                    "breathing spheres shrink, by depthScalingPercent for every depthScalingBlocks below",
                    "the surface. Off = the same everywhere below it.")
            .define("depthScaling", true);

    public static final ModConfigSpec.DoubleValue DEPTH_SCALING_BLOCKS = COMMON
            .comment("How many blocks below the surface count as one step of depth. Each step makes the",
                    "murk bite harder by depthScalingPercent: air drains faster and nozzle-filter",
                    "breathing spheres shrink. Smaller = the depth tells on you sooner.",
                    "No effect with depthScaling off.")
            .defineInRange("depthScalingBlocks", 5.0, 0.0, 512.0);

    public static final ModConfigSpec.DoubleValue DEPTH_SCALING_PERCENT = COMMON
            .comment("Per depth step, the percent air loss goes up by and the nozzle-filter sphere radius",
                    "goes down by. The steps compound (default 5 blocks / 5%: -10 blocks = air x1.05^2,",
                    "radius x0.95^2), and partial steps count, so the change is gradual.")
            .defineInRange("depthScalingPercent", 5.0, 0.0, 100.0);

    public static final ModConfigSpec.BooleanValue MOB_SUFFOCATION = COMMON
            .comment("Whether the murk suffocates non-allowed mobs: they cannot spawn on the fogged side",
                    "and take damage once they have been under it past mobSuffocateDelaySeconds.",
                    "Off lets any mob live under the fog. Players are unaffected either way.")
            .define("mobSuffocation", true);

    public static final ModConfigSpec.BooleanValue MOB_SPAWNS_IN_SPHERES = COMMON
            .comment("Whether nozzle-filter breathing spheres are exempt from the spawn ban above: on,",
                    "a mob may spawn inside a sphere under the fog like anywhere above the surface, and",
                    "only starts suffocating once it leaves. Off keeps the ban over the whole fogged side.",
                    "No effect with mobSuffocation off.")
            .define("mobSpawnsInBreathingSpheres", true);

    public static final ModConfigSpec.BooleanValue MOB_ESCAPE = COMMON
            .comment("Whether a non-allowed mob caught under the fog runs for air: it heads for the nearest",
                    "nozzle-filter breathing sphere, or climbs towards the surface when none is near.",
                    "This is an ordinary AI goal driving the mob's own pathfinding, so modded mobs handle it",
                    "with their own movement. Off = mobs stay put and drown where they stand.",
                    "No effect with mobSuffocation off.")
            .define("mobEscape", true);

    public static final ModConfigSpec.ConfigValue<List<? extends String>> ALLOWED_MOBS = COMMON
            .comment("What is allowed to live under the fog (on the murk side of the surface). Anything",
                    "NOT listed cannot spawn there and starts taking damage after mobSuffocateDelaySeconds",
                    "submerged. Each entry is an entity-type id or, with a leading '#', an entity-type tag,",
                    "and the 'minecraft:' namespace may be omitted.",
                    "The default is the warden, named here so it can be argued with, plus the mod's own",
                    "#fogged:breathes_murk, which ships empty for a mod whose creature belongs down there",
                    "to add itself to. A pack that wants the sea to live can add #minecraft:aquatic in one",
                    "line rather than naming every fish.",
                    "Example: allowedMobs = [\"#fogged:breathes_murk\", \"#minecraft:aquatic\", \"axolotl\"]")
            .defineListAllowEmpty("allowedMobs", Config::defaultAllowedMobs, () -> "minecraft:cod",
                    o -> o instanceof String s && !s.isBlank()
                            && ResourceLocation.tryParse(RuleEntries.withNamespace(s.startsWith("#") ? s.substring(1) : s)) != null);

    public static final ModConfigSpec.IntValue MOB_SUFFOCATE_DELAY = COMMON
            .comment("Seconds a non-allowed mob can stay under the fog before it starts taking damage.")
            .defineInRange("mobSuffocateDelaySeconds", 5, 0, 600);

    public static final ModConfigSpec.DoubleValue MOB_SUFFOCATE_DAMAGE = COMMON
            .comment("Damage dealt to a non-allowed mob each second once it has been under the fog past",
                    "the delay. 2.0 = one heart per second.")
            .defineInRange("mobSuffocateDamage", 2.0, 0.0, 1000.0);

    public static final ModConfigSpec.ConfigValue<List<? extends String>> FOG_WALKER_FILTER_BLACKLIST = COMMON
            .comment("Intake filters (intakeFilters) that will not fit into a fog walker: each entry an item",
                    "id or, with a leading '#', an item tag. A fitted filter catches one block of murk per",
                    "second its wearer breathes the murk through it -- faster deeper down, as the air loss",
                    "goes (depthScaling) -- so its capacity is how many seconds it lasts at the surface.",
                    "Clogged, it lets no air through anywhere until it is changed.",
                    "Example: fogWalkerFilterBlacklist = [\"minecraft:sponge\", \"#minecraft:wool\"]")
            .defineListAllowEmpty("fogWalkerFilterBlacklist", () -> List.of(), () -> "minecraft:sponge",
                    o -> o instanceof String str && ResourceLocation.tryParse(
                            RuleEntries.withNamespace(str.trim().startsWith("#") ? str.trim().substring(1) : str.trim())) != null);

    /** True when {@code stack} is an intake filter the blacklist lets into a fog walker. */
    public static boolean fitsFogWalker(net.minecraft.world.item.ItemStack stack) {
        if (filterCapacity(stack) < 0) {
            return false;
        }
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        for (String raw : synced(FOG_WALKER_FILTER_BLACKLIST)) {
            String s = raw.trim();
            boolean tag = s.startsWith("#");
            ResourceLocation entry = ResourceLocation.tryParse(RuleEntries.withNamespace(tag ? s.substring(1) : s));
            if (entry != null && (tag ? stack.is(TagKey.create(Registries.ITEM, entry)) : entry.equals(id))) {
                return false;
            }
        }
        return true;
    }

    static { COMMON.pop(); }   // [suffocation]

    // ==== common [compressor] : air compressors and the sealed rooms they hold ====
    static {
        COMMON.comment("Air compressors: set one into the wall of a room, outlet in, with an air intake on its",
                "back (or ducted to it) drawing from outside the murk or through a wool filter, and it pumps",
                "air in. A room keeps the air it has, powered or not; only a hole lets it out, a little at a",
                "time, down to the hole. A wall seals where a block's collision shape covers the whole face",
                "between two cells. The biggest room that holds air is pocketMaxVolume.");
        COMMON.push("compressor");
    }

    public static final ModConfigSpec.IntValue COMPRESSOR_FILL_RATE = COMMON
            .comment("Blocks of air one compressor pumps into its room per second, at full power. Bigger",
                    "rooms take longer to fill, deeper ones longer still: the murk's weight squeezes the air",
                    "a room needs to push it out. Several compressors in one room add up. One intake supplies",
                    "just this much air: one intake to a compressor fills at full speed (less for ducts",
                    "between, intakeDuctLossPercent, and through a filter for depth, depthScalingPercent).")
            .defineInRange("compressorFillRate", 80, 1, 100_000);

    public static final ModConfigSpec.DoubleValue AIR_LEAK_RATE = COMMON
            .comment("Blocks of air per second that go out of a room or pocket through each open block face",
                    "of a hole below its air line, so a bigger hole lets the air out faster: a one-block hole",
                    "in a wall at this rate, a hole four faces wide four times as fast. It goes until the line",
                    "is up at the hole -- or, with a hole in its roof or open to the air, until all of it has",
                    "gone. A compressor cannot hold air below a hole.")
            .defineInRange("airLeakRate", 4.0, 0.01, 100_000.0);

    public static final ModConfigSpec.DoubleValue INTAKE_DUCT_LOSS = COMMON
            .comment("Percent of an intake's flow lost for every air duct between it and its compressor.",
                    "Compounds: 20 ducts at 2 percent leave two thirds of it.")
            .defineInRange("intakeDuctLossPercent", 2.0, 0.0, 100.0);

    public static final ModConfigSpec.ConfigValue<List<? extends String>> INTAKE_FILTERS = COMMON
            .comment("What an air intake takes as a filter, and how much it holds: each entry an item id or,",
                    "with a leading '#', an item tag, then '=' and its capacity -- the blocks of murk it cleans",
                    "out of the air before it is clogged and must be changed. 0 = never clogs. Any item with a",
                    "texture of its own counts (no chests, beds or shields). The first entry that matches wins. The",
                    "air a compressor draws is shared among its intakes by their flow; an intake drawing",
                    "clean air out of the murk pollutes no filter.",
                    "An entry for a mod that is not installed is skipped.",
                    "Example: intakeFilters = [\"#minecraft:wool=2000\", \"minecraft:sponge=8000\"]")
            .defineListAllowEmpty("intakeFilters", () -> List.of("#minecraft:wool=2000", "create:filter=4000"), () -> "minecraft:white_wool=2000",
                    o -> o instanceof String s && parseFilter(s) != null);

    public static final ModConfigSpec.DoubleValue FILTER_CLEAN_RATE = COMMON
            .comment("Blocks of murk a filter sheds per second soaking in water: dropped in it, or set down",
                    "as a block with water against a side. A Create fan washing through water cleans one at once",
                    "(wool comes out white, as Create washes wool). 0 = only the fan cleans filters.")
            .defineInRange("intakeFilterCleanRate", 5.0, 0.0, 100_000.0);

    /**
     * The colour a filter darkens toward as it fills with murk, 0xRRGGBB: the murk's own -- the fog plane's
     * colour ({@link #PLANE_COLOR}) -- so a polluted filter shows the murk caught in it. Client side.
     */
    public static int filterPollutionColor() {
        float[] c = planeColor();
        return ((int) (c[0] * 255) << 16) | ((int) (c[1] * 255) << 8) | (int) (c[2] * 255);
    }

    private record FilterEntry(ResourceLocation id, TagKey<net.minecraft.world.item.Item> tag, int capacity) {}

    // "id=capacity" or "#tag=capacity"; null when it does not read.
    private static FilterEntry parseFilter(String raw) {
        assert raw != null : "parse of no filter entry";
        String s = raw.trim();
        int eq = s.lastIndexOf('=');
        if (eq <= 0) {
            return null;
        }
        boolean tag = s.startsWith("#");
        ResourceLocation id = ResourceLocation.tryParse(RuleEntries.withNamespace(s.substring(tag ? 1 : 0, eq).trim()));
        int capacity;
        try {
            capacity = Integer.parseInt(s.substring(eq + 1).trim());
        } catch (NumberFormatException e) {
            return null;
        }
        return id == null || capacity < 0 ? null : new FilterEntry(id, tag ? TagKey.create(Registries.ITEM, id) : null, capacity);
    }

    private static List<? extends String> cachedFilterList;
    private static List<FilterEntry> filterEntries = List.of();

    /**
     * The capacity of {@code stack} as an intake filter, in blocks of murk ({@link #INTAKE_FILTERS}): 0
     * for one that never clogs, -1 when it is no filter at all.
     */
    public static int filterCapacity(net.minecraft.world.item.ItemStack stack) {
        return stack.isEmpty() ? -1 : filterCapacity(stack.getItem());
    }

    /** {@link #filterCapacity(net.minecraft.world.item.ItemStack)} for an item, without making a stack. */
    @SuppressWarnings("deprecation") // builtInRegistryHolder is the allocation-free tag test for an item
    public static int filterCapacity(net.minecraft.world.item.Item item) {
        if (item == null || item == net.minecraft.world.item.Items.AIR) {
            return -1;
        }
        if (item instanceof net.minecraft.world.item.BlockItem block && block.getBlock().defaultBlockState()
                .getRenderShape() != net.minecraft.world.level.block.RenderShape.MODEL) {
            return -1; // drawn by a renderer of its own (a chest, a bed, a banner): no texture to show
        }
        List<? extends String> raw = INTAKE_FILTERS.get();
        if (raw != cachedFilterList) {
            List<FilterEntry> entries = new ArrayList<>();
            for (String s : raw) {
                FilterEntry e = parseFilter(s);
                if (e != null) {
                    entries.add(e);
                }
            }
            filterEntries = List.copyOf(entries);
            cachedFilterList = raw;
        }
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
        for (FilterEntry e : filterEntries) {
            if (e.tag() != null ? item.builtInRegistryHolder().is(e.tag()) : e.id().equals(id)) {
                return e.capacity();
            }
        }
        return -1;
    }

    public static final ModConfigSpec.DoubleValue COMPRESSOR_FILTER_FE = COMMON
            .comment("FE an FE compressor spends for every block of air it pumps in. Holding the air costs",
                    "nothing: a full room draws no power. Pumping stops while it cannot pay.")
            .defineInRange("compressorFilterFePerBlock", 2.0, 0.0, 100000.0);

    public static final ModConfigSpec.DoubleValue KINETIC_STRESS = COMMON
            .comment("Stress (SU) a kinetic air compressor puts on its network while it pumps -- the same at",
                    "any speed -- and none once its room is full. It runs at Create's medium speed or faster,",
                    "and not at all below. Only with Create installed.")
            .defineInRange("kineticStress", 256.0, 0.0, 1_000_000.0);

    static { COMMON.pop(); }   // [compressor]

    // ==== common [pockets] : air the rising murk traps on its own ====
    static {
        COMMON.comment("Air pockets: the murk is heavier than air, so when its surface rises over a space that",
                "holds air -- a house, a diving bell, a cave -- the air stays in it, as it does in a diving",
                "bell, without any compressor. It keeps above the top of the space's lowest opening; a space",
                "with no opening at all keeps all of it. The deeper the pocket's air lies, the more the murk",
                "squeezes it, down to a floor; an air compressor in it pushes the murk back out.");
        COMMON.push("pockets");
    }

    public static final ModConfigSpec.BooleanValue ENABLE_AIR_POCKETS = COMMON
            .comment("Trap air in the spaces the rising murk closes off. Off, only a compressor's room holds air",
                    "under the surface, as before.")
            .define("enableAirPockets", true);

    public static final ModConfigSpec.IntValue POCKET_MAX_VOLUME = COMMON
            .comment("Blocks of room in the biggest space that traps air. A bigger one -- a cave system, a",
                    "whole mountain hollowed out -- floods as before.")
            .defineInRange("pocketMaxVolume", 4096, 1, 262_144);

    static { COMMON.pop(); }   // [pockets]

}
