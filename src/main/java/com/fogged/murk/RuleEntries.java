package com.fogged.murk;

import com.fogged.murk.MurkSequenceRecipe;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.resources.ResourceLocation;

/**
 * The config's rule lines, read: transforms and sequences ({@code transforms}), float blocks
 * ({@code sableFloatBlocks}), and the id and glob helpers every list of ids and tags shares. Parsing
 * only -- what a rule does is {@link ScourRules}', {@link SequenceRules}' and the buoyancy's business.
 */
public final class RuleEntries {

    private RuleEntries() {}

    /** Deepest a transform may ask to be, in blocks below the surface. Past the world's own height. */
    static final int MAX_TRANSFORM_DEPTH = 512;
    /** Most a transform may take from a stack, or leave in its place. A stack is 64 at the widest. */
    static final int MAX_TRANSFORM_COUNT = 64;

    private static final String FLAG_SILENT = "!silent";

    /**
     * One parsed line of {@code transforms}: "[N ]from=[M ]to [@depth] [!silent]".
     *
     * <p>{@code from} keeps its '#' (a tag) or its '*' wildcards; both ids have had a namespace filled
     * in. Counts are 1 unless the line says otherwise, and are about stacks -- a placed block is one
     * block and ignores them.
     */
    public record Transform(int fromCount, List<String> from, int toCount, String to, int depth, boolean silent) {}

    /**
     * Parse one transform line, or return null if it is not usable -- which is what the config
     * validator tests, so a malformed line is rejected at load rather than ignored later.
     *
     * <p>Neither '@', '!' nor a space can appear in a resource location, so none of the three markers
     * can ever be part of an id.
     */
    public static Transform parseTransform(String rawEntry) {
        String entry = rawEntry.trim();
        boolean silent = false;
        int flag = entry.toLowerCase(java.util.Locale.ROOT).indexOf(FLAG_SILENT);
        if (flag >= 0) {
            silent = true;
            entry = (entry.substring(0, flag) + entry.substring(flag + FLAG_SILENT.length())).trim();
        }
        if (entry.indexOf('!') >= 0) {
            return null; // some other flag: a typo, not something to quietly drop
        }

        int depth = 0;
        int at = entry.lastIndexOf('@');
        if (at >= 0) {
            Integer parsed = number(entry.substring(at + 1), MAX_TRANSFORM_DEPTH);
            if (parsed == null) {
                return null;
            }
            depth = parsed;
            entry = entry.substring(0, at).trim();
        }

        int eq = entry.indexOf('=');
        if (eq <= 0 || eq == entry.length() - 1) {
            return null;
        }
        String[] left = side(entry.substring(0, eq), true);
        String[] right = side(entry.substring(eq + 1), false);
        if (left == null || right == null) {
            return null;
        }
        // The left may name several things at once, comma-separated: one line for a whole family,
        // where the alternative is the same target written out a dozen times.
        List<String> from = new ArrayList<>();
        for (String part : left[1].split(",", -1)) {
            String id = idOrTag(part.trim(), true);
            if (id == null) {
                return null;
            }
            from.add(id);
        }
        return new Transform(Integer.parseInt(left[0]), List.copyOf(from),
                Integer.parseInt(right[0]), right[1], depth, silent);
    }

    /** Whether a {@code transforms} line is a column of blocks rather than one: it has a '+'. */
    public static boolean isSequence(String entry) {
        return entry.indexOf('+') >= 0;
    }

    /** What a sequence line writes for a block it leaves as it is. */
    private static final String KEEP = "~";

    /**
     * Parse one '+' line of {@code transforms} -- "a+b[+...]=x+y[+...] [@depth] [!silent]", the bottom
     * block first -- into the same {@link MurkSequenceRecipe} a datapack would write for that column, or
     * null if it is not usable. Neither '+' nor '~' can appear in a resource location, so neither can be
     * mistaken for part of an id.
     */
    public static MurkSequenceRecipe parseSequence(String rawEntry) {
        String entry = rawEntry.trim();
        boolean silent = false;
        int flag = entry.toLowerCase(java.util.Locale.ROOT).indexOf(FLAG_SILENT);
        if (flag >= 0) {
            silent = true;
            entry = (entry.substring(0, flag) + entry.substring(flag + FLAG_SILENT.length())).trim();
        }
        if (entry.indexOf('!') >= 0) {
            return null;
        }
        int depth = 0;
        int at = entry.lastIndexOf('@');
        if (at >= 0) {
            Integer parsed = number(entry.substring(at + 1), MAX_TRANSFORM_DEPTH);
            if (parsed == null) {
                return null;
            }
            depth = parsed;
            entry = entry.substring(0, at).trim();
        }
        int eq = entry.indexOf('=');
        if (eq <= 0 || eq == entry.length() - 1 || entry.indexOf('=', eq + 1) >= 0) {
            return null;
        }
        String[] left = entry.substring(0, eq).split("\\+", -1);
        String[] right = entry.substring(eq + 1).split("\\+", -1);
        if (left.length != right.length || left.length < 2 || left.length > MurkSequenceRecipe.MAX_PARTS) {
            return null; // one target per block, and a column of one is an ordinary line
        }
        List<MurkSequenceRecipe.Part> parts = new ArrayList<>();
        boolean changes = false;
        for (int i = 0; i < left.length; i++) {
            List<String> from = new ArrayList<>();
            for (String part : left[i].split(",", -1)) {
                String id = idOrTag(part.trim(), true);
                if (id == null) {
                    return null; // a count, a stray space or an empty slot: none is a block
                }
                from.add(id);
            }
            String target = right[i].trim();
            java.util.Optional<String> to;
            if (target.equals(KEEP)) {
                to = java.util.Optional.empty();
            } else {
                String id = idOrTag(target, false);
                if (id == null) {
                    return null;
                }
                to = java.util.Optional.of(id);
                changes = true;
            }
            parts.add(new MurkSequenceRecipe.Part(java.util.Optional.empty(), List.copyOf(from), to));
        }
        return changes ? new MurkSequenceRecipe(List.copyOf(parts), depth, false, silent) : null;
    }

    // One side of the '=': an optional count, then an id. Returns {count, id} or null.
    private static String[] side(String raw, boolean isFrom) {
        String text = raw.trim();
        int count = 1;
        int space = text.indexOf(' ');
        if (space > 0) {
            Integer parsed = number(text.substring(0, space), MAX_TRANSFORM_COUNT);
            if (parsed != null && parsed >= 1) {
                count = parsed;
                text = text.substring(space + 1).trim();
            }
            // A leading token that is not a count is left where it is: the only other thing a space can
            // separate is the ids of a comma-separated list, written out with room to breathe.
        }
        // Whitespace inside the list is fine -- "a, b, c" reads better than "a,b,c" -- but nowhere else.
        text = text.replace(" ", "");
        if (text.isEmpty()) {
            return null;
        }
        if (isFrom) {
            return new String[] { Integer.toString(count), text }; // ids are checked one by one above
        }
        if (text.indexOf(',') >= 0) {
            return null; // the target has to be one concrete thing
        }
        String id = idOrTag(text, false);
        return id == null ? null : new String[] { Integer.toString(count), id };
    }

    /** What "float as hard as you weigh" is written as in {@link #SABLE_FLOAT_BLOCKS}. */
    private static final String FLOAT_WEIGHT = "weight";
    private static final String FLOAT_MASS = "mass"; // Sable's own name for it, taken as a synonym

    /**
     * One parsed line of {@link #SABLE_FLOAT_BLOCKS}: "block[=strength]", where block keeps its '#' (a
     * tag) or its '*' wildcards and has had a namespace filled in.
     *
     * <p>Strength is how hard that block floats, as a multiple of the murk's own density; it is 1 when
     * the line does not say. Zero is allowed -- it names a block the murk explicitly does not lift,
     * which is how one entry is taken back out of a tag that covers it.
     *
     * <p>With {@code byWeight} the strength is instead that multiple of the block's OWN mass, as Sable
     * weighs it, worked out per block when the hull is measured. A block then carries its own weight in
     * the murk: one written "=weight" neither sinks nor lifts whatever it is made of, and the multiple
     * says how much more than itself it holds up.
     */
    public record FloatBlock(String id, double strength, boolean byWeight) {}

    /**
     * Parse one float-block line, or null if it is not usable -- what the config validator tests, so a
     * malformed line is refused at load rather than silently ignored later.
     *
     * <p>'=' cannot appear in a resource location, so it can only ever be the strength's separator, and
     * '*' cannot appear to the right of one, so there it can only be the weight's multiplier.
     */
    public static FloatBlock parseFloatBlock(String rawEntry) {
        String entry = rawEntry.trim();
        double strength = 1.0;
        boolean byWeight = false;
        int eq = entry.indexOf('=');
        if (eq >= 0) {
            String[] factors = entry.substring(eq + 1).split("\\*", -1);
            for (String raw : factors) {
                String factor = raw.trim().toLowerCase(java.util.Locale.ROOT);
                if (factor.equals(FLOAT_WEIGHT) || factor.equals(FLOAT_MASS)) {
                    if (byWeight) {
                        return null; // "weight*weight" is not a thing
                    }
                    byWeight = true;
                    continue;
                }
                try {
                    strength *= Double.parseDouble(factor);
                } catch (NumberFormatException e) {
                    return null;
                }
            }
            if (!Double.isFinite(strength) || strength < 0.0) {
                return null;
            }
            entry = entry.substring(0, eq).trim();
        }
        String id = idOrTag(entry, true);
        return id == null ? null : new FloatBlock(id, strength, byWeight);
    }

    // One id, with its namespace filled in: a '#' tag or a '*' glob on the left, one plain id on the
    // right. Null if it is not usable there.
    private static String idOrTag(String raw, boolean isFrom) {
        if (raw.isEmpty()) {
            return null;
        }
        if (raw.startsWith("#")) {
            if (!isFrom) {
                return null; // a tag names many things; there is nothing to turn INTO
            }
            String id = withNamespace(raw.substring(1));
            return ResourceLocation.tryParse(id) == null ? null : "#" + id;
        }
        String id = withNamespace(raw);
        if (!isFrom && id.indexOf('*') >= 0) {
            return null;
        }
        if (id.indexOf('*') < 0 && ResourceLocation.tryParse(id) == null) {
            return null;
        }
        return id;
    }

    private static Integer number(String raw, int max) {
        try {
            int value = Integer.parseInt(raw.trim());
            return value < 0 || value > max ? null : value;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * Turn an id with '*' wildcards into a regex for that id shape; everything but '*' is literal.
     * Shared by every config list that matches block ids ({@link FogSnuff}, {@link ScourRules}).
     */
    public static java.util.regex.Pattern idGlob(String s) {
        StringBuilder sb = new StringBuilder();
        for (String part : s.split("\\*", -1)) {
            if (sb.length() > 0) {
                sb.append(".*");
            }
            sb.append(java.util.regex.Pattern.quote(part));
        }
        return java.util.regex.Pattern.compile(sb.toString());
    }

    // A bare "cod" is treated as "minecraft:cod" so the config stays terse.
    public static String withNamespace(String s) {
        s = s.trim();
        return s.indexOf(':') >= 0 ? s : "minecraft:" + s;
    }
}
