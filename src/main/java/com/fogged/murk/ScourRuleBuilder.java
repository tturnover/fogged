package com.fogged.murk;

import com.fogged.Fogged;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;
import static com.fogged.murk.ScourRules.*;

/** Builds the scour rules from config and datapack entries: blocks and items by id, tag and pattern. */
final class ScourRuleBuilder {
    private ScourRuleBuilder() {
    }

    static void rebuildScoured(List<? extends String> raw) {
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
    static final class Built {
        final Map<Block, Rule> blocks = new HashMap<>();
        final List<TagRule> blockTags = new ArrayList<>();
        final Map<Item, Rule> items = new HashMap<>();
        final List<ItemTagRule> itemTags = new ArrayList<>();
        final List<Shown> display = new ArrayList<>();
        final List<MurkSequenceRecipe> sequences = new ArrayList<>();
    }

    static void rebuildTransforms(List<? extends String> raw) {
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
    static void addTransform(Built b, String entry) {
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
    static void addTagSource(Built b, String tagId, Rule rule, boolean forPlaced, RuleEntries.Transform parsed,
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

    static List<Item> matchingItems(Pattern pattern) {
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

    static TagKey<Item> itemTag(String id) {
        ResourceLocation key = ResourceLocation.tryParse(RuleEntries.withNamespace(id));
        return key == null ? null : TagKey.create(Registries.ITEM, key);
    }

}
