package com.fogged;

import com.electronwill.nightconfig.core.CommentedConfig;
import com.electronwill.nightconfig.core.UnmodifiableConfig;
import com.electronwill.nightconfig.core.file.CommentedFileConfig;
import com.fogged.murk.RuleEntries;
import com.mojang.logging.LogUtils;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.ModConfigSpec;
import org.slf4j.Logger;

/**
 * Carries an older version's settings over before NeoForge reads the configs, which would drop unknown keys
 * and reset changed types: moved keys go where they live now, renamed or split ones become their new keys
 * (unless still at the old default), dropped ones are logged. The key table: {@code docs/config-migration.md}.
 */
public final class ConfigMigration {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static boolean done;

    private ConfigMigration() {}

    /** One old key, turned into new keys: {@code out} takes a new key's name and its value. */
    private interface Rename {
        void apply(Object old, Map<String, Object> strays, BiConsumer<String, Object> out);
    }

    private record Old(Object defaultValue, Rename rename) {}

    private static final Map<String, Old> RENAMED = new LinkedHashMap<>();
    private static final Map<String, String> DROPPED = new HashMap<>();

    private static void rename(String from, Object defaultValue, Rename rename) {
        RENAMED.put(from, new Old(defaultValue, rename));
    }

    private static void renamed(String from, Object defaultValue, String to) {
        rename(from, defaultValue, (v, s, out) -> out.accept(to, v));
    }

    private static void split(String from, Object defaultValue, String... to) {
        rename(from, defaultValue, (v, s, out) -> {
            if (v instanceof List<?> list) {
                for (int i = 0; i < to.length && i < list.size(); i++) {
                    out.accept(to[i], list.get(i));
                }
            }
        });
    }

    static {
        // The first versions: the plane's colour as four numbers, then one hex string, then one ARGB number.
        rename("planeRed", null, (v, s, out) -> out.accept("planeColor", rgba(s)));
        RENAMED.put("planeGreen", new Old(null, (v, s, out) -> {}));
        RENAMED.put("planeBlue", new Old(null, (v, s, out) -> {}));
        RENAMED.put("planeAlpha", new Old(null, (v, s, out) -> {}));
        // One fixed height, before the surface followed a schedule.
        rename("breathHeight", 100.0, (v, s, out) -> out.accept("planeHeightSchedule", List.of("0=" + number(v))));
        split("overdayOffset", List.of(0.0, 4.0), "overdayOffsetNoon", "overdayOffsetMidnight");
        split("depthScalingStep", List.of(10.0, 5.0), "depthScalingBlocks", "depthScalingPercent");
        rename("renderVapor", true, (v, s, out) -> out.accept("vaporStrength", 0.0));
        // The towers' tops either side of the high-water mark, one spread for both.
        rename("pillarTopVariance", 20, (v, s, out) -> {
            out.accept("pillarTopMin", -((Number) v).intValue());
            out.accept("pillarTopMax", ((Number) v).intValue());
        });
        renamed("mobSuffocationEnabled", true, "mobSuffocation");
        // The old master switch for every mob the mod had: off, it took mob suffocation with it.
        rename("mobsEnabled", true, (v, s, out) -> out.accept("mobSuffocation", false));
        renamed("murkDrag", 2.0, "sableMurkDrag");
        renamed("submergeWorld", true, "enableWorldChanges");
        renamed("submergeSkip", 5, "worldChangeSkip");
        // The four lists the transforms were once split across, as one.
        rename("blockTransforms", null, (v, s, out) -> transforms(s, out));
        for (String list : new String[] { "silentTransforms", "recipeTransforms", "itemTransforms" }) {
            rename(list, null, (v, s, out) -> transforms(s, out));
        }

        DROPPED.put("flipFog", "the murk's fog is always drawn under the surface now");
        for (String[] pack : new String[][] { { "deviceSnuffing", "device_snuffing" },
                { "plantScouring", "plant_scouring" }, { "mushroomSurvival", "mushroom_survival" } }) {
            DROPPED.put(pack[0], "it is the built-in datapack fogged:" + pack[1]
                    + " now; turn that off in the world's datapack list instead");
        }
    }

    /** Before the configs are registered: move what an older version left in them. */
    public static synchronized void run() {
        assert Fogged.MODID != null : "no mod id";
        if (done) {
            return;
        }
        done = true;
        try {
            Path dir = FMLPaths.CONFIGDIR.get();
            migrate(dir.resolve(Fogged.MODID + "-common.toml"), dir.resolve(Fogged.MODID + "-client.toml"));
        } catch (Exception e) {
            // A config this pass cannot read is left for NeoForge to report and repair.
            LOGGER.warn("Fogged: could not carry old config settings over", e);
        }
    }

    // The two config files being migrated, their current keys by last name, and which were changed.
    private static final class Migrating {
        final Map<String, List<String>> commonKeys = leaves(Config.COMMON_SPEC.getSpec());
        final Map<String, List<String>> clientKeys = leaves(Config.CLIENT_SPEC.getSpec());
        CommentedFileConfig common;
        CommentedFileConfig client;
        boolean commonChanged;
        boolean clientChanged;

        boolean known(String key) {
            return commonKeys.containsKey(key) || clientKeys.containsKey(key);
        }
    }

    private static void migrate(Path commonPath, Path clientPath) {
        boolean client = FMLEnvironment.dist.isClient();
        if (!Files.exists(commonPath) && !(client && Files.exists(clientPath))) {
            return; // a fresh install: nothing to carry over
        }
        Migrating f = new Migrating();
        f.common = open(commonPath);
        f.client = client ? open(clientPath) : null;
        try {
            // Every value no current key sits at, by its last name: old key names never repeat.
            Map<String, Object> strays = new LinkedHashMap<>();
            f.commonChanged = collect(f.common, Config.COMMON_SPEC, strays);
            f.clientChanged = f.client != null && collect(f.client, Config.CLIENT_SPEC, strays);
            if (strays.isEmpty()) {
                return;
            }
            for (Map.Entry<String, Object> e : moves(strays, f).entrySet()) {
                carry(f, e.getKey(), e.getValue());
            }
            if (f.commonChanged) {
                f.common.save();
            }
            if (f.clientChanged) {
                f.client.save();
            }
        } finally {
            f.common.close();
            if (f.client != null) {
                f.client.close();
            }
        }
    }

    // Where each stray value goes: renamed keys to their new names (unless never changed from the old
    // default), strays whose name is current as they are; the rest are logged as dropped.
    private static Map<String, Object> moves(Map<String, Object> strays, Migrating f) {
        Map<String, Object> moved = new LinkedHashMap<>();
        Set<String> renamedFrom = new HashSet<>();
        for (Map.Entry<String, Old> r : RENAMED.entrySet()) {
            Object v = strays.get(r.getKey());
            if (v == null) {
                continue;
            }
            renamedFrom.add(r.getKey());
            if (r.getValue().defaultValue() != null && same(v, r.getValue().defaultValue())) {
                continue; // never changed: the new key keeps its own default
            }
            r.getValue().rename().apply(v, strays, (key, value) -> {
                if (value != null) {
                    moved.putIfAbsent(key, value);
                }
            });
        }
        for (Map.Entry<String, Object> e : strays.entrySet()) {
            String key = e.getKey();
            if (renamedFrom.contains(key)) {
                continue;
            }
            if (f.known(key)) {
                moved.putIfAbsent(key, e.getValue());
            } else {
                String why = DROPPED.get(key);
                LOGGER.info("Fogged: dropped old config setting {}{}", key, why == null ? "" : ": " + why);
            }
        }
        return moved;
    }

    // One moved value into its file, unless its key is gone, already set, or the value no longer fits.
    private static void carry(Migrating f, String key, Object old) {
        if (!f.known(key)) {
            LOGGER.info("Fogged: dropped old config setting {}: it is fixed now", key);
            return; // renamed once, then cut: nothing left to carry it to
        }
        boolean toCommon = f.commonKeys.containsKey(key);
        if (!toCommon && f.client == null) {
            return; // a client setting on a server: there is no client file to put it in
        }
        List<String> path = toCommon ? f.commonKeys.get(key) : f.clientKeys.get(key);
        ModConfigSpec spec = toCommon ? Config.COMMON_SPEC : Config.CLIENT_SPEC;
        CommentedFileConfig into = toCommon ? f.common : f.client;
        ModConfigSpec.ValueSpec valueSpec = spec.getSpec().get(path);
        Object value = coerce(convert(key, old), valueSpec.getDefault());
        if (into.contains(path) && valueSpec.test(into.get(path))) {
            return; // the new key is already set: it wins over the old one
        }
        if (!valueSpec.test(value)) {
            LOGGER.info("Fogged: dropped old config setting {} = {}: not a value it takes now", key, value);
            return;
        }
        into.set(path, value);
        LOGGER.info("Fogged: carried old config setting over to {} = {}", String.join(".", path), value);
        if (toCommon) {
            f.commonChanged = true;
        } else {
            f.clientChanged = true;
        }
    }

    private static CommentedFileConfig open(Path path) {
        CommentedFileConfig file = CommentedFileConfig.builder(path).preserveInsertionOrder().build();
        if (Files.exists(path)) {
            file.load();
        }
        return file;
    }

    /**
     * Take every value out of {@code file} that is at no key of {@code spec}, or that a key holds in a
     * type it no longer takes but can be converted from, into {@code strays}. True when it took any.
     */
    private static boolean collect(CommentedConfig file, ModConfigSpec spec, Map<String, Object> strays) {
        assert file != null && spec != null && strays != null : "collect without a file or spec";
        assert spec.getSpec() != null : "spec has no entries";
        List<List<String>> out = new ArrayList<>();
        walk(file, new ArrayList<>(), (path, value) -> {
            Object at = spec.getSpec().get(path);
            String key = path.get(path.size() - 1);
            if (!(at instanceof ModConfigSpec.ValueSpec vs)
                    || (!vs.test(value) && CONVERTED.contains(key))) {
                strays.putIfAbsent(key, value);
                out.add(path);
            }
        });
        for (List<String> path : out) {
            file.remove(path);
        }
        prune(file);
        return !out.isEmpty();
    }

    // Past any config fogged writes: the walks below stop here rather than run on through a broken file.
    private static final int MAX_NODES = 65_536;

    // Every value under `config`, depth first in file order, with its path from `at`.
    private static void walk(UnmodifiableConfig config, List<String> at, BiConsumer<List<String>, Object> leaf) {
        assert config != null && at != null && leaf != null : "walk without a config";
        assert MAX_NODES > 0 : "walk cap";
        java.util.ArrayDeque<java.util.Iterator<? extends UnmodifiableConfig.Entry>> entries = new java.util.ArrayDeque<>();
        java.util.ArrayDeque<List<String>> paths = new java.util.ArrayDeque<>();
        entries.push(config.entrySet().iterator());
        paths.push(at);
        for (int step = 0; step < MAX_NODES && !entries.isEmpty(); step++) {
            java.util.Iterator<? extends UnmodifiableConfig.Entry> it = entries.peek();
            if (!it.hasNext()) {
                entries.pop();
                paths.pop();
                continue;
            }
            UnmodifiableConfig.Entry e = it.next();
            List<String> path = new ArrayList<>(paths.peek());
            path.add(e.getKey());
            Object v = e.getValue();
            if (v instanceof UnmodifiableConfig sub) {
                entries.push(sub.entrySet().iterator());
                paths.push(path);
            } else {
                leaf.accept(path, v);
            }
        }
    }

    // Sections the strays left empty: each section's, inner ones first, so a section emptied by
    // that goes too.
    private static void prune(CommentedConfig config) {
        assert config != null : "prune of no config";
        assert config.entrySet() != null : "config with no entries";
        List<CommentedConfig> sections = new ArrayList<>();
        sections.add(config);
        for (int i = 0; i < sections.size() && i < MAX_NODES; i++) {
            for (CommentedConfig.Entry e : sections.get(i).entrySet()) {
                if (e.getValue() instanceof CommentedConfig sub) {
                    sections.add(sub);
                }
            }
        }
        for (int i = sections.size() - 1; i >= 0; i--) {
            CommentedConfig section = sections.get(i);
            List<String> empty = new ArrayList<>();
            for (CommentedConfig.Entry e : section.entrySet()) {
                if (e.getValue() instanceof CommentedConfig sub && sub.isEmpty()) {
                    empty.add(e.getKey());
                }
            }
            for (String key : empty) {
                section.remove(List.of(key));
            }
        }
    }

    private static Map<String, List<String>> leaves(UnmodifiableConfig spec) {
        Map<String, List<String>> out = new HashMap<>();
        walk(spec, new ArrayList<>(), (path, v) -> out.put(path.get(path.size() - 1), path));
        return out;
    }

    // ---- values -------------------------------------------------------------------------------------

    // Keys whose name stayed but whose type changed: an old value under them is converted, not reset.
    private static final Set<String> CONVERTED = Set.of("planeColor", "foamColor");

    private static Object convert(String key, Object value) {
        if (CONVERTED.contains(key) && value instanceof String hex) {
            return hexRgba(hex); // "RRGGBBAA", before the colours were ARGB numbers
        }
        return value;
    }

    private static Object hexRgba(String hex) {
        assert hex != null : "hex of nothing";
        assert hex.length() < 64 : "hex value too long";
        String h = hex.trim().replace("#", "");
        if (h.length() == 6) {
            h = h + "FF";
        }
        try {
            long rgba = Long.parseLong(h, 16);
            return (int) (((rgba & 0xFF) << 24) | (rgba >>> 8));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    // The four colour numbers of the first versions, missing ones at their old defaults.
    private static Object rgba(Map<String, Object> strays) {
        int r = channel(strays.get("planeRed"), 64);
        int g = channel(strays.get("planeGreen"), 128);
        int b = channel(strays.get("planeBlue"), 64);
        int a = channel(strays.get("planeAlpha"), 255);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static int channel(Object v, int fallback) {
        return v instanceof Number n ? Math.max(0, Math.min(255, n.intValue())) : fallback;
    }

    // The old lists as one: a block rule without "|jei" was never shown, and the silent list never was.
    private static void transforms(Map<String, Object> strays, BiConsumer<String, Object> out) {
        assert strays != null && out != null : "transforms without strays";
        List<String> merged = new ArrayList<>();
        add(merged, strays.get("blockTransforms"), null);
        add(merged, strays.get("silentTransforms"), true);
        add(merged, strays.get("recipeTransforms"), false);
        add(merged, strays.get("itemTransforms"), false);
        java.util.Iterator<String> lines = merged.iterator();
        while (lines.hasNext()) {
            String line = lines.next();
            if (RuleEntries.parseTransform(line) == null || oldDefault(line)) {
                lines.remove();
            }
        }
        if (merged.isEmpty()) {
            return; // only the old defaults, which the built-in datapacks make now
        }
        out.accept("transforms", merged);
    }

    // silent: whether the list's rules are silent, or null for the block list, where "|jei" said so.
    private static void add(List<String> into, Object list, Boolean silentList) {
        if (!(list instanceof List<?> lines)) {
            return;
        }
        for (Object o : lines) {
            if (!(o instanceof String line)) {
                continue;
            }
            String rule = line.trim();
            boolean silent = silentList != null && silentList;
            if (silentList == null) {
                int bar = rule.indexOf('|');
                silent = bar < 0 || !rule.substring(bar + 1).toLowerCase(java.util.Locale.ROOT).contains("jei");
                rule = bar < 0 ? rule : rule.substring(0, bar).trim();
            }
            into.add(silent ? rule + " !silent" : rule);
        }
    }

    // The rules the old lists shipped with. They are the built-in datapacks now (coal_remover,
    // moss_scourch, copper_oxidation), so carried into the config they would happen twice.
    private static final Set<String> OLD_DEFAULTS = new HashSet<>();

    static {
        OLD_DEFAULTS.add("minecraft:coal_ore=minecraft:stone@0");
        OLD_DEFAULTS.add("minecraft:deepslate_coal_ore=minecraft:deepslate@0");
        OLD_DEFAULTS.add("minecraft:moss_block=minecraft:coarse_dirt@50");
        String[][] copper = {
                { "copper_block", "exposed_copper", "weathered_copper", "oxidized_copper" },
                { "cut_copper", "exposed_cut_copper", "weathered_cut_copper", "oxidized_cut_copper" },
                { "cut_copper_stairs", "exposed_cut_copper_stairs", "weathered_cut_copper_stairs",
                        "oxidized_cut_copper_stairs" },
                { "cut_copper_slab", "exposed_cut_copper_slab", "weathered_cut_copper_slab",
                        "oxidized_cut_copper_slab" },
                { "chiseled_copper", "exposed_chiseled_copper", "weathered_chiseled_copper",
                        "oxidized_chiseled_copper" },
                { "copper_grate", "exposed_copper_grate", "weathered_copper_grate", "oxidized_copper_grate" },
                { "copper_door", "exposed_copper_door", "weathered_copper_door", "oxidized_copper_door" },
                { "copper_trapdoor", "exposed_copper_trapdoor", "weathered_copper_trapdoor",
                        "oxidized_copper_trapdoor" },
                { "copper_bulb", "exposed_copper_bulb", "weathered_copper_bulb", "oxidized_copper_bulb" },
        };
        for (String[] family : copper) {
            for (int i = 0; i < family.length - 1; i++) {
                OLD_DEFAULTS.add("minecraft:" + family[i] + "=minecraft:" + family[family.length - 1] + "@0");
            }
        }
    }

    private static boolean oldDefault(String line) {
        RuleEntries.Transform t = RuleEntries.parseTransform(line);
        for (String from : t.from()) {
            if (!OLD_DEFAULTS.contains(from + "=" + t.to() + "@" + t.depth())) {
                return false;
            }
        }
        return true;
    }

    // Equal values, numbers by value (TOML reads 5 and 5.0 apart), lists item by item at any depth.
    private static boolean same(Object a, Object b) {
        java.util.ArrayDeque<Object[]> todo = new java.util.ArrayDeque<>();
        todo.push(new Object[] {a, b});
        for (int step = 0; step < MAX_NODES && !todo.isEmpty(); step++) {
            Object[] pair = todo.pop();
            Object x = pair[0];
            Object y = pair[1];
            if (x instanceof Number nx && y instanceof Number ny) {
                if (nx.doubleValue() != ny.doubleValue()) {
                    return false;
                }
            } else if (x instanceof List<?> lx && y instanceof List<?> ly) {
                if (lx.size() != ly.size()) {
                    return false;
                }
                for (int i = 0; i < lx.size(); i++) {
                    todo.push(new Object[] {lx.get(i), ly.get(i)});
                }
            } else if (x == null ? y != null : !x.equals(y)) {
                return false;
            }
        }
        return todo.isEmpty(); // a value too deep to finish comparing is not taken for the default
    }

    // TOML reads 5 and 5.0 apart; the spec wants the type of its default.
    private static Object coerce(Object value, Object like) {
        if (value instanceof Number n) {
            if (like instanceof Double) {
                return n.doubleValue();
            }
            if (like instanceof Integer && n.doubleValue() == Math.rint(n.doubleValue())) {
                return n.intValue();
            }
            if (like instanceof Long && n.doubleValue() == Math.rint(n.doubleValue())) {
                return n.longValue();
            }
        }
        return value;
    }

    private static String number(Object v) {
        double d = ((Number) v).doubleValue();
        return d == Math.rint(d) ? Long.toString((long) d) : Double.toString(d);
    }
}
