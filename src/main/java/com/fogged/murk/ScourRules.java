package com.fogged.murk;

import com.fogged.Config;
import com.fogged.MurkConfig;
import com.fogged.Fogged;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.BambooSaplingBlock;
import net.minecraft.world.level.block.BambooStalkBlock;
import net.minecraft.world.level.block.BigDripleafBlock;
import net.minecraft.world.level.block.BigDripleafStemBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.block.CactusBlock;
import net.minecraft.world.level.block.CocoaBlock;
import net.minecraft.world.level.block.GrowingPlantBlock;
import net.minecraft.world.level.block.HangingRootsBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.SporeBlossomBlock;
import net.minecraft.world.level.block.SugarCaneBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.material.Fluids;

import com.fogged.registry.ModTags;

/**
 * The configurable scour: blocks the murk takes ({@link Config#SCOURED_BLOCKS}) and transforms, one list
 * driving placed blocks ({@link FogScour}) and dropped items ({@link ItemScour}) alike, ahead of FogScour's
 * built-in rules. Ids are matched once per config change, tags per state, as datapacks can change them.
 */
public final class ScourRules {
    private ScourRules() {}

    private static List<? extends String> cachedScoured;
    private static List<? extends String> cachedTransforms;

    // The same lines, from the datapacks in force rather than from the config (see
    // MurkTransformRecipe). Replaced wholesale on a reload, which is also what makes the rules stale.
    private static List<String> dataTransforms = List.of();
    private static List<MurkSequenceRecipe> dataSequences = List.of();
    private static boolean dataChanged;
    // Bumped whenever the datapacks hand over new lines, so a cache of what the rules touch (see
    // FogScour) knows to forget itself. The config's lists need no counter: they are replaced wholesale.
    private static int dataVersion;

    private static Set<Block> scouredBlocks = Set.of();
    private static List<TagKey<Block>> scouredTags = List.of();

    private static Map<Block, Rule> blockRules = Map.of();
    private static List<TagRule> blockTagRules = List.of();
    private static Map<Item, Rule> itemRules = Map.of();
    private static List<ItemTagRule> itemTagRules = List.of();
    private static List<Shown> shown = List.of();

    // What something turns into: a placed block becomes toBlock, or breaks and drops toCount of toItem.
    // The counts are about stacks only.
    private record Rule(int fromCount, Block toBlock, Item toItem, int toCount, int minDepth) {}

    private record TagRule(TagKey<Block> tag, Rule rule) {}

    private record ItemTagRule(TagKey<Item> tag, Rule rule) {}

    /**
     * A transform to show in JEI: what may go in, what comes out, and the depth it needs. Exactly one
     * of {@code from} and {@code fromTag} is set -- an id entry resolves to the items it matched, a tag
     * entry stays a tag so whoever displays it can expand it against the datapack in force.
     */
    public record Shown(List<Item> from, TagKey<Item> fromTag, int fromCount,
                        Item to, int toCount, int minDepth) {}

    /**
     * The transforms to display, in config order. Never null; empty when every entry is !silent -- or
     * when the whole list is switched off, since a recipe for something that does not happen is worse
     * than no recipe at all.
     */
    public static List<Shown> shownTransforms() {
        if (!MurkConfig.ENABLE_TRANSFORMS.get()) {
            return List.of();
        }
        ensureRules();
        return shown;
    }

    /**
     * The multi-block conversions to display (see {@link MurkSequenceRecipe}), in priority order. Never
     * null; empty under the same switch as {@link #shownTransforms()}.
     */
    public static List<SequenceRules.Shown> shownSequences() {
        if (!MurkConfig.ENABLE_TRANSFORMS.get()) {
            return List.of();
        }
        ensureRules();
        return SequenceRules.shown();
    }

    /**
     * Applies the configured rules to one placed block, sequences first (a block and what stands round it
     * is most specific); true when the built-in scour should leave it alone.
     */
    public static boolean apply(Level level, BlockPos pos, BlockState state) {
        ensureRules();
        if (MurkConfig.ENABLE_TRANSFORMS.get()) {
            SequenceRules.Match match = SequenceRules.find(level, pos, state);
            if (match != null) {
                SequenceRules.apply(level, match);
                return true;
            }
        }
        Rule rule = MurkConfig.ENABLE_TRANSFORMS.get() ? ruleFor(state) : null;
        if (rule != null) {
            if (!deepEnough(level, rule.minDepth(), pos)) {
                return false; // not far enough down yet: leave it to the rules below
            }
            if (rule.toBlock() != null) {
                if (!state.is(rule.toBlock())) {
                    level.setBlock(pos, carryOver(state, rule.toBlock().defaultBlockState()),
                            Block.UPDATE_ALL);
                }
            } else {
                // The target is an item, so there is nothing to put in the block's place: it breaks,
                // and what the rule names drops where it stood.
                level.destroyBlock(pos, false);
                Block.popResource(level, pos, new ItemStack(rule.toItem(), rule.toCount()));
            }
            return true; // handled either way: a no-op swap is still the config's answer for this block
        }
        if (MurkConfig.ENABLE_SCOUR.get() && isScoured(state)) {
            level.destroyBlock(pos, false); // no drops: the murk takes it, it is not being mined
            return true;
        }
        return false;
    }

    /**
     * Whether {@link #apply} would change this block where it stands: a transform whose target it is
     * not already, or a scoured block. The sweep asks this before it commits to a block, so nothing is
     * announced (see FogScour's steaming) that then turns out to be a no-op.
     */
    public static boolean wants(Level level, BlockPos pos, BlockState state) {
        ensureRules();
        if (MurkConfig.ENABLE_TRANSFORMS.get() && SequenceRules.find(level, pos, state) != null) {
            return true;
        }
        Rule rule = MurkConfig.ENABLE_TRANSFORMS.get() ? ruleFor(state) : null;
        if (rule != null) {
            return deepEnough(level, rule.minDepth(), pos) && (rule.toBlock() == null || !state.is(rule.toBlock()));
        }
        return MurkConfig.ENABLE_SCOUR.get() && isScoured(state);
    }

    /** Whether any rule names this block at all, at any depth -- the palette-level test of a section. */
    public static boolean mayTouch(BlockState state) {
        ensureRules();
        return ruleFor(state) != null || isScoured(state) || SequenceRules.mayTouch(state);
    }

    /**
     * What a dropped {@code stack} becomes at world point {@code at}: the stack it turns into and how
     * many of the original that took, or null when no rule applies. The caller does the arithmetic, so
     * it can decide what to do with a remainder.
     */
    public static Conversion convert(Level level, ItemStack stack, net.minecraft.world.phys.Vec3 at) {
        if (!MurkConfig.ENABLE_TRANSFORMS.get()) {
            return null;
        }
        ensureRules();
        Rule rule = ruleFor(stack);
        if (rule == null || !deepEnough(level, rule.minDepth(), at.x, at.y, at.z)) {
            return null;
        }
        Item to = rule.toItem() != null ? rule.toItem() : rule.toBlock().asItem();
        if (to == Item.byId(0) || to == stack.getItem()) {
            return null; // nothing to become, or already it
        }
        if (stack.getCount() < rule.fromCount()) {
            return null; // not enough in the stack to make one
        }
        return new Conversion(rule.fromCount(), to, rule.toCount());
    }

    /** What one application of a rule takes out of a stack, and what it puts back. */
    public record Conversion(int takes, Item to, int gives) {}

    // A depth is measured from the murk's top over that column down -- a zone's floor where one holds
    // it down -- so it moves with the surface rather than sitting at some fixed Y: fifty blocks under
    // the murk stays fifty blocks under it as the plane rises and falls.
    static boolean deepEnough(Level level, int minDepth, double x, double y, double z) {
        return minDepth <= 0 || MurkField.surface(level, x, z) - y >= minDepth;
    }

    // A block by its bottom, where it floats: a ship's is judged in the world, not at its plot's height.
    static boolean deepEnough(Level level, int minDepth, BlockPos pos) {
        if (minDepth <= 0) {
            return true;
        }
        net.minecraft.world.phys.Vec3 c = PlaneSensor.worldCenter(level, pos);
        return deepEnough(level, minDepth, c.x, c.y - 0.5, c.z);
    }

    /**
     * The new state wearing every property it shares with the old, so a weathered stair or door keeps its
     * facing and hinge. Waterlogged comes from where it stands when the old block had none, or a crop
     * turned to dead coral would stand in water.
     */
    static BlockState carryOver(BlockState from, BlockState to) {
        assert from != null && to != null : "carry over between nothing";
        assert to.getBlock() != null : "a state of no block";
        BlockState out = to;
        for (Property<?> property : from.getProperties()) {
            if (out.hasProperty(property)) {
                out = copy(from, out, property);
            }
        }
        if (out.hasProperty(BlockStateProperties.WATERLOGGED)
                && !from.hasProperty(BlockStateProperties.WATERLOGGED)) {
            out = out.setValue(BlockStateProperties.WATERLOGGED,
                    from.getFluidState().isSourceOfType(Fluids.WATER));
        }
        return out;
    }

    private static <T extends Comparable<T>> BlockState copy(BlockState from, BlockState to, Property<T> property) {
        return to.setValue(property, from.getValue(property));
    }

    private static Rule ruleFor(BlockState state) {
        Rule direct = blockRules.get(state.getBlock());
        if (direct != null) {
            return direct;
        }
        for (TagRule t : blockTagRules) {
            if (state.is(t.tag())) {
                return t.rule();
            }
        }
        return null;
    }

    private static Rule ruleFor(ItemStack stack) {
        Rule direct = itemRules.get(stack.getItem());
        if (direct != null) {
            return direct;
        }
        for (ItemTagRule t : itemTagRules) {
            if (stack.is(t.tag())) {
                return t.rule();
            }
        }
        return null;
    }

    // Never scoured, whatever else says so: #fogged:scour_immune beats the scoured list and scourAllPlants.
    // Transforms name their target outright, so they ignore it.
    public static boolean immune(BlockState state) {
        return state.is(ModTags.SCOUR_IMMUNE);
    }

    private static boolean isScoured(BlockState state) {
        if (immune(state)) {
            return false;
        }
        // The mod's own tag is asked whatever the config says. It is where the murk's own idea of what
        // it wilts lives (shipped in the Plant Scouring datapack, and open to any mod that wants its
        // plant taken), so it cannot depend on a line surviving in someone's config file; the list is
        // for what one world adds on top.
        if (state.is(ModTags.SCOURED)) {
            return true;
        }
        if (scouredBlocks.contains(state.getBlock())) {
            return true;
        }
        for (TagKey<Block> tag : scouredTags) {
            if (state.is(tag)) {
                return true;
            }
        }
        return MurkConfig.SCOUR_ALL_PLANTS.getAsBoolean() && isPlant(state);
    }

    // Anything that grows, by what it is: the classes every plant of every mod ends up extending,
    // and the vanilla tags for the few that do not.
    private static boolean isPlant(BlockState state) {
        assert state != null : "plant test of no state";
        assert state.getBlock() != null : "a state of no block";
        Block block = state.getBlock();
        return block instanceof BushBlock            // flowers, saplings, grasses, crops, mushrooms, fungi, lily pads, sea grass
                || block instanceof LeavesBlock
                || block instanceof VineBlock
                || block instanceof GrowingPlantBlock // kelp, weeping and twisting vines, cave vines
                || block instanceof SugarCaneBlock
                || block instanceof BambooStalkBlock
                || block instanceof BambooSaplingBlock
                || block instanceof CactusBlock
                || block instanceof CocoaBlock
                || block instanceof SporeBlossomBlock
                || block instanceof HangingRootsBlock
                || block instanceof BigDripleafBlock
                || block instanceof BigDripleafStemBlock
                || state.is(BlockTags.SAPLINGS)
                || state.is(BlockTags.FLOWERS)
                || state.is(BlockTags.LEAVES);
    }

    /**
     * The conversions the datapacks in force define, as config lines (see
     * {@link MurkTransformRecipe#toEntry()}). Called on a datapack reload and on the recipe sync that
     * follows it, by {@link MurkTransformLoader}; the rules are rebuilt the next time anything asks.
     */
    public static void setDataTransforms(List<String> entries) {
        dataTransforms = List.copyOf(entries);
        dataChanged = true;
        dataVersion++;
    }

    /** Changes whenever the datapacks' transforms or sequences are replaced. */
    static int dataVersion() {
        return dataVersion;
    }

    /** The datapacks' {@link MurkSequenceRecipe}s, handed over the same way and at the same times. */
    public static void setDataSequences(List<MurkSequenceRecipe> sequences) {
        dataSequences = List.copyOf(sequences);
        dataChanged = true;
        dataVersion++;
    }

    // Rebuilt only when the lists themselves change: the config's (replaced wholesale on a reload) or
    // the datapacks' (replaced wholesale on theirs).
    private static void ensureRules() {
        assert MurkConfig.SCOURED_BLOCKS.get() != null : "no scoured list";
        assert MurkConfig.SCOURED_BLOCKS != null : "no scoured option";
        List<? extends String> scoured = MurkConfig.SCOURED_BLOCKS.get();
        if (scoured != cachedScoured) {
            cachedScoured = scoured;
            rebuildScoured(scoured);
        }
        List<? extends String> transforms = MurkConfig.TRANSFORMS.get();
        if (transforms != cachedTransforms || dataChanged) {
            cachedTransforms = transforms;
            dataChanged = false;
            // Config first: an entry a player wrote beats a datapack's for the same block, since the
            // rules are taken first-come (see rebuildTransforms) and the config is the one place
            // someone can argue with what a mod ships.
            List<String> all = new ArrayList<>(transforms);
            all.addAll(dataTransforms);
            rebuildTransforms(all);
        }
    }

    private static void rebuildScoured(List<? extends String> raw) {
        assert raw != null : "rebuild of no list";
        List<Pattern> patterns = new ArrayList<>();
        List<TagKey<Block>> tags = new ArrayList<>();
        for (String entry : raw) {
            String s = entry.trim();
            if (s.isEmpty()) {
                continue;
            }
            if (s.startsWith("#")) {
                TagKey<Block> tag = blockTag(s.substring(1));
                if (tag != null) {
                    tags.add(tag);
                }
            } else {
                patterns.add(RuleEntries.idGlob(RuleEntries.withNamespace(s)));
            }
        }
        scouredTags = List.copyOf(tags);
        scouredBlocks = matchingBlocks(patterns);
    }

    // The maps one rebuild fills, swapped in whole when it is done.
    private static final class Built {
        final Map<Block, Rule> blocks = new HashMap<>();
        final List<TagRule> blockTags = new ArrayList<>();
        final Map<Item, Rule> items = new HashMap<>();
        final List<ItemTagRule> itemTags = new ArrayList<>();
        final List<Shown> display = new ArrayList<>();
        final List<MurkSequenceRecipe> sequences = new ArrayList<>();
    }

    private static void rebuildTransforms(List<? extends String> raw) {
        assert raw != null : "rebuild of no list";
        assert raw.size() < 1 << 16 : "transform count " + raw.size();
        Built b = new Built();
        for (String entry : raw) {
            if (!RuleEntries.isSequence(entry)) {
                addTransform(b, entry);
                continue;
            }
            // A '+' line is a column of blocks: it goes to the sequences, in this list's config-first order.
            MurkSequenceRecipe sequence = RuleEntries.parseSequence(entry);
            if (sequence == null) {
                Fogged.LOGGER.warn("Fogged: ignoring malformed transforms entry \"{}\" -- expected "
                        + "\"a+b[+...]=x+y[+...] [@depth] [!silent]\", one target per block.", entry);
            } else {
                b.sequences.add(sequence);
            }
        }
        blockRules = Map.copyOf(b.blocks);
        blockTagRules = List.copyOf(b.blockTags);
        itemRules = Map.copyOf(b.items);
        itemTagRules = List.copyOf(b.itemTags);
        shown = List.copyOf(b.display);
        b.sequences.addAll(dataSequences);
        SequenceRules.rebuild(b.sequences);
    }

    // One transforms entry, its sources sharing one rule and one JEI recipe. A block target replaces a
    // placed block, an item target breaks and drops it; a name that is both is a block, as "stone" means.
    private static void addTransform(Built b, String entry) {
        assert b != null && entry != null : "add without a builder or entry";
        assert !entry.isBlank() : "blank transform entry";
        RuleEntries.Transform parsed = RuleEntries.parseTransform(entry);
        if (parsed == null) {
            Fogged.LOGGER.warn("Fogged: ignoring malformed transforms entry \"{}\" -- expected "
                    + "\"[count] from=[count] to [@depth] [!silent]\".", entry);
            return;
        }
        Block toBlock = block(parsed.to());
        Item toItem = item(parsed.to());
        if (toBlock == null && toItem == null) {
            Fogged.LOGGER.warn("Fogged: transforms entry \"{}\" names an unknown target \"{}\" -- "
                    + "skipped. (A mod that owns it may simply not be installed.)", entry, parsed.to());
            return;
        }
        Rule rule = new Rule(parsed.fromCount(), toBlock, toBlock == null ? toItem : null,
                parsed.toCount(), parsed.depth());
        Item shownTo = toItem != null ? toItem : toBlock.asItem();
        // Counts are about stacks (no taking four of a standing block), so such entries leave placed blocks
        // to the rules below; a count on an item target says how many drop, and breaking is what it asks.
        boolean forPlaced = parsed.fromCount() == 1 && (toBlock == null || parsed.toCount() == 1);
        List<Item> fromItems = new ArrayList<>();
        for (String from : parsed.from()) {
            if (from.startsWith("#")) {
                addTagSource(b, from.substring(1), rule, forPlaced, parsed, shownTo);
                continue;
            }
            Pattern glob = RuleEntries.idGlob(from);
            if (forPlaced) {
                for (Block block : matchingBlocks(List.of(glob))) {
                    b.blocks.putIfAbsent(block, rule);
                }
            }
            for (Item item : matchingItems(glob)) {
                if (b.items.putIfAbsent(item, rule) == null) {
                    fromItems.add(item);
                }
            }
        }
        if (!parsed.silent() && !fromItems.isEmpty()) {
            b.display.add(new Shown(List.copyOf(fromItems), null, parsed.fromCount(),
                    shownTo, parsed.toCount(), parsed.depth()));
        }
    }

    // A '#' source names a tag in both registries and cannot say which, so it is both; a tag is its own
    // JEI recipe, as its contents are known only once a world is up.
    private static void addTagSource(Built b, String tagId, Rule rule, boolean forPlaced, RuleEntries.Transform parsed,
            Item shownTo) {
        TagKey<Block> blockTag = forPlaced ? blockTag(tagId) : null;
        if (blockTag != null) {
            b.blockTags.add(new TagRule(blockTag, rule));
        }
        TagKey<Item> itemTag = itemTag(tagId);
        if (itemTag == null) {
            return;
        }
        b.itemTags.add(new ItemTagRule(itemTag, rule));
        if (!parsed.silent()) {
            b.display.add(new Shown(List.of(), itemTag, parsed.fromCount(), shownTo, parsed.toCount(), parsed.depth()));
        }
    }

    // Every registered block whose id matches one of these patterns. One walk of the registry per
    // config change, so the per-block test above is a map lookup.
    static Set<Block> matchingBlocks(List<Pattern> patterns) {
        assert patterns != null : "match of no patterns";
        if (patterns.isEmpty()) {
            return Set.of();
        }
        Set<Block> found = new HashSet<>();
        for (Block block : BuiltInRegistries.BLOCK) {
            String id = BuiltInRegistries.BLOCK.getKey(block).toString();
            for (Pattern p : patterns) {
                if (p.matcher(id).matches()) {
                    found.add(block);
                    break;
                }
            }
        }
        return Set.copyOf(found);
    }

    private static List<Item> matchingItems(Pattern pattern) {
        List<Item> found = new ArrayList<>();
        for (Item item : BuiltInRegistries.ITEM) {
            if (pattern.matcher(BuiltInRegistries.ITEM.getKey(item).toString()).matches()) {
                found.add(item);
            }
        }
        return List.copyOf(found);
    }

    static Block block(String id) {
        ResourceLocation key = ResourceLocation.tryParse(id);
        if (key == null) {
            return null;
        }
        return BuiltInRegistries.BLOCK.getOptional(key).orElse(null);
    }

    static Item item(String id) {
        ResourceLocation key = ResourceLocation.tryParse(id);
        if (key == null) {
            return null;
        }
        return BuiltInRegistries.ITEM.getOptional(key).orElse(null);
    }

    // A tag is never resolved against a registry here: it may be empty, or not exist at all, until a
    // datapack says otherwise, and that can change on a reload without the config changing.
    static TagKey<Block> blockTag(String id) {
        ResourceLocation key = ResourceLocation.tryParse(RuleEntries.withNamespace(id));
        if (key == null) {
            Fogged.LOGGER.warn("Fogged: ignoring \"#{}\" -- not a valid tag id.", id);
            return null;
        }
        return TagKey.create(Registries.BLOCK, key);
    }

    private static TagKey<Item> itemTag(String id) {
        ResourceLocation key = ResourceLocation.tryParse(RuleEntries.withNamespace(id));
        return key == null ? null : TagKey.create(Registries.ITEM, key);
    }
}
