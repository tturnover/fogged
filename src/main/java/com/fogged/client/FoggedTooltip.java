package com.fogged.client;

import java.util.ArrayList;
import java.util.List;

import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import net.minecraft.resources.ResourceLocation;

/**
 * Create-style Shift-expandable tooltips, so every fogged item and section reads the same. The section goes
 * above the advanced-tooltip trailer; client only, called from FoggedTooltips.
 */
public final class FoggedTooltip {

    /** Themed colour of the expanded description body (a soft fog blue). */
    private static final Style BODY = Style.EMPTY.withColor(TextColor.fromRgb(0x9CC4E4));
    /** Colour of words wrapped in {@code _underscores_}, brighter than the body (Create's convention). */
    private static final Style HIGHLIGHT = Style.EMPTY.withColor(TextColor.fromRgb(0xEAF3FC));

    /**
     * Insert a Shift-expandable Fogged section into {@code tooltip}, above the advanced-info trailer.
     *
     * @param tooltip         the item's tooltip lines, edited in place
     * @param itemId          the item's registry id, used to find where the advanced trailer begins
     * @param hasExternalHint {@code true} when the item already shows its own "Hold Shift" prompt (e.g. a
     *                        Create item) -- then we add no duplicate prompt, only the body under Shift
     * @param lineKeys        translation keys for the description lines shown while Shift is held
     */
    public static void appendShiftSection(List<Component> tooltip, ResourceLocation itemId,
            boolean hasExternalHint, String... lineKeys) {
        List<Component> section = new ArrayList<>();
        // Our own items keep the "Hold [Shift] for Summary" prompt visible whether collapsed or expanded
        // (as Create does). Create items already show their own prompt, so we add none.
        if (!hasExternalHint) {
            section.add(holdShiftHint());
        }
        // Expanded: a blank separator line, then the description one line lower (Create's layout).
        if (Screen.hasShiftDown()) {
            section.add(Component.empty());
            for (String key : lineKeys) {
                section.addAll(wrapped(Component.translatable(key).getString()));
            }
        }
        if (!section.isEmpty()) {
            tooltip.addAll(insertIndex(tooltip, itemId), section);
        }
    }

    /** Whether {@code tooltip} already holds a "Hold [Shift]" prompt, as Create's items carry their own. */
    public static boolean hasShiftHint(List<Component> tooltip) {
        assert tooltip != null : "no tooltip to search";
        String hint = holdShiftHint().getString();
        for (Component line : tooltip) {
            if (hint.equals(line.getString())) {
                return true;
            }
        }
        return false;
    }

    /**
     * As {@link #appendShiftSection}, laid out the way Create lays out its tools: the summary, a blank line,
     * then each condition ("When worn") in grey with what happens then under it, indented a space.
     *
     * @param summaryKey  translation key of the summary paragraph, or null to add only sections under the
     *                    item's own summary (a Create item's, say)
     * @param sectionKeys translation keys in pairs: a condition, then its behaviour
     */
    public static void appendShiftSections(List<Component> tooltip, ResourceLocation itemId,
            boolean hasExternalHint, String summaryKey, String... sectionKeys) {
        List<Component> section = new ArrayList<>();
        if (!hasExternalHint) {
            section.add(holdShiftHint());
        }
        if (Screen.hasShiftDown()) {
            if (summaryKey != null) {
                section.add(Component.empty());
                section.addAll(wrapped(Component.translatable(summaryKey).getString(), ""));
            }
            if (sectionKeys.length > 0) { // set apart from the summary above it, ours or the item's own
                section.add(Component.empty());
            }
            for (int i = 0; i + 1 < sectionKeys.length; i += 2) {
                section.add(Component.translatable(sectionKeys[i]).withStyle(ChatFormatting.GRAY));
                section.addAll(wrapped(Component.translatable(sectionKeys[i + 1]).getString(), " "));
            }
        }
        if (!section.isEmpty()) {
            // Our own item: under its name and its own lines, above the attributes, as Create puts its
            // prompt; on a Create item, under Create's own.
            tooltip.addAll(hasExternalHint ? insertIndex(tooltip, itemId) : ownIndex(tooltip, itemId), section);
        }
    }

    // Under the name and whatever lines the item itself adds: before the blank line that opens the
    // attributes ("When on Body:"), else before the advanced registry-id line, else at the end.
    private static int ownIndex(List<Component> tooltip, ResourceLocation itemId) {
        String id = itemId.toString();
        for (int i = 1; i < tooltip.size(); i++) {
            String line = tooltip.get(i).getString();
            if (line.isEmpty() || line.equals(id)) {
                return i;
            }
        }
        return tooltip.size();
    }

    /** Widest a description line runs, in pixels: Create's own (TooltipHelper's per-line width). */
    private static final int MAX_WIDTH = 200;

    /**
     * A description from a translated string, broken into lines no wider than {@link #MAX_WIDTH} at word
     * boundaries, as Create breaks its summaries -- each word keeping its body or highlight colour.
     */
    private static List<Component> wrapped(String raw) {
        return wrapped(raw, "");
    }

    // The same, every line led by {@code indent} (a behaviour under its condition).
    private static List<Component> wrapped(String raw, String indent) {
        net.minecraft.client.gui.Font font = Minecraft.getInstance().font;
        List<Component> lines = new ArrayList<>();
        MutableComponent line = Component.empty();
        int width = 0;
        String[] parts = raw.split("_", -1);
        for (int i = 0; i < parts.length; i++) {
            Style style = i % 2 == 1 ? HIGHLIGHT : BODY;
            // Words with the space after them, so a line ends where a space was.
            for (String word : parts[i].split("(?<= )")) {
                if (word.isEmpty()) {
                    continue;
                }
                int w = font.width(word.stripTrailing());
                if (width > 0 && width + w > MAX_WIDTH) {
                    lines.add(line);
                    line = Component.empty();
                    width = 0;
                }
                if (width == 0 && !indent.isEmpty()) {
                    line.append(Component.literal(indent));
                }
                String shown = width == 0 ? word.stripLeading() : word;
                if (shown.isEmpty()) {
                    continue;
                }
                line.append(Component.literal(shown).withStyle(style));
                width += font.width(shown);
            }
        }
        if (width > 0) {
            lines.add(line);
        }
        return lines;
    }

    /**
     * The exact "Hold [Shift] for Summary" prompt Create uses -- built from Create's own lang keys
     * ({@code create.tooltip.holdForDescription} / {@code create.tooltip.keyShift}) so it reads
     * identically to Create's when Create is present, with English fallbacks when it isn't. Matches
     * Create's styling too: the whole line dark grey, the key light grey.
     */
    public static Component holdShiftHint() {
        Component key = Component.translatableWithFallback("create.tooltip.keyShift", "Shift")
                .withStyle(Screen.hasShiftDown() ? ChatFormatting.WHITE : ChatFormatting.GRAY); // lit while held, as Create's
        return Component.translatableWithFallback("create.tooltip.holdForDescription", "Hold [%1$s] for Summary", key)
                .withStyle(ChatFormatting.DARK_GRAY);
    }

    // Our section goes above the control hints that close the tooltip (Create's Ponder line), else above
    // the advanced registry-id line, else at the end; a prompt further up (Create's Shift line) is not one.
    private static int insertIndex(List<Component> tooltip, ResourceLocation itemId) {
        assert tooltip != null && itemId != null : "insert without a tooltip";
        String id = itemId.toString();
        int end = tooltip.size();
        for (int i = 1; i < tooltip.size(); i++) {
            if (tooltip.get(i).getString().equals(id)) {
                end = i;
                break;
            }
        }
        int at = end;
        for (int i = end - 1; i > 0 && isControlHint(tooltip.get(i).getString()); i--) {
            at = i;
        }
        return at;
    }

    // Matched by their own translated text: keying off the English word "hold" dropped our section below
    // the Ponder line in every other language ("Утримуйте [W], щоб обдумати" in Ukrainian).
    private static final String[] HINT_KEYS = {
            "create.tooltip.holdForDescription",
            "create.tooltip.holdForControls",
            "ponder.ui.hold_to_ponder" };

    private static String language = "";
    private static List<String> prefixes = List.of();

    // A "Hold [Key] to/for ..." control-hint line (Create's Summary/Controls prompts, Ponder's own).
    private static boolean isControlHint(String line) {
        for (String prefix : hintPrefixes()) {
            if (line.startsWith(prefix)) {
                return true;
            }
        }
        // The English shape, which is also how our own prompt reads with Create absent.
        return line.contains("[") && line.toLowerCase().contains("hold");
    }

    /**
     * The leading run of each prompt, up to the key placeholder -- what the finished line starts with
     * whatever key it names. Cached per language: tooltips re-render every frame while hovered.
     */
    private static List<String> hintPrefixes() {
        assert Minecraft.getInstance() != null : "no client";
        net.minecraft.client.resources.language.LanguageManager languages = Minecraft.getInstance().getLanguageManager();
        String selected = languages.getSelected();
        if (selected.equals(language)) {
            return prefixes;
        }
        List<String> found = new ArrayList<>();
        for (String key : HINT_KEYS) {
            String pattern = Component.translatable(key).getString();
            int placeholder = pattern.indexOf("%1$s");
            if (placeholder > 0) { // a missing translation resolves to the bare key: no placeholder
                found.add(pattern.substring(0, placeholder));
            }
        }
        language = selected;
        prefixes = found;
        return prefixes;
    }

    private FoggedTooltip() {}
}
