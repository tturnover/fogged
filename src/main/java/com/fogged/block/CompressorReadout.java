package com.fogged.block;

import java.util.List;
import java.util.Locale;

import net.minecraft.ChatFormatting;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;

/** What the goggles read about a compressor, mirrored to the client, and the goggle line format fogged uses. */
public final class CompressorReadout {
    private int shownState;
    private int shownVolume;     // the room's size, blocks
    private int shownHeld;       // blocks of it the air fills
    private double shownFlow;    // blocks/s the intakes supply
    private int shownNeed;       // blocks/s it could pump at full power
    private double shownPumped;  // blocks/s it is pumping
    private double shownLoss;    // blocks/s the room is losing
    private int shownIntakes;
    private int shownFilters;    // of them, how many have a filter
    private int shownPolluted;   // their filters' average pollution, percent
    private int shownClogged;    // and how many are clogged

    /** Read what AirCompressorCore#writeClient wrote. */
    void read(CompoundTag tag) {
        assert tag != null : "read from nothing";
        shownState = tag.getInt("CompressorState");
        shownVolume = tag.getInt("Volume");
        shownHeld = tag.getInt("Held");
        shownFlow = tag.getDouble("Flow");
        shownNeed = tag.getInt("Need");
        shownPumped = tag.getDouble("Pumped");
        shownLoss = tag.getDouble("Loss");
        shownIntakes = tag.getInt("Intakes");
        shownFilters = tag.getInt("Filters");
        shownPolluted = tag.getInt("Polluted");
        shownClogged = tag.getInt("Clogged");
        assert shownVolume >= 0 && shownHeld >= 0 : "negative room " + shownVolume + " held " + shownHeld;
    }

    /** The state the server last sent. */
    CompressorState state() {
        return CompressorState.of(shownState);
    }

    // The goggles' lines: what its air is doing, its room and how full it is, what comes in, the
    // filters, then what its drive spends (`spend`).
    void goggleLines(List<Component> tooltip, List<Component> spend) {
        assert tooltip != null && spend != null : "goggles without a tooltip";
        assert shownVolume >= 0 && shownHeld >= 0 : "negative room " + shownVolume + " held " + shownHeld;
        // First in the tooltip, the header sits beside the goggles' icon: leave room for it.
        tooltip.add(Component.literal(tooltip.isEmpty() ? "    " : "")
                .append(Component.translatable("fogged.goggles.compressor")).withStyle(ChatFormatting.WHITE));
        pair(tooltip, "fogged.goggles.status", status());
        if (shownVolume > 0) {
            // The room, and how much of it the air fills: squeezed by the murk, leaking, or filling up.
            pair(tooltip, "fogged.goggles.room", Component.translatable(
                    "fogged.goggles.room_size", amount(shownVolume)).withStyle(ChatFormatting.AQUA));
            pair(tooltip, "fogged.goggles.air", air());
        }
        pair(tooltip, "fogged.goggles.air_in", airIn());
        if (shownFilters > 0) {
            pair(tooltip, "fogged.goggles.filters", Component.translatable(
                    "fogged.goggles.filters_value", shownPolluted, shownClogged)
                    .withStyle(shownClogged > 0 ? ChatFormatting.RED
                            : shownPolluted >= 75 ? ChatFormatting.GOLD : ChatFormatting.AQUA));
        }
        for (Component line : spend) {
            tooltip.add(line(line));
        }
    }

    private MutableComponent status() {
        CompressorState shown = state();
        MutableComponent status = Component.literal(" ")
                .append(Component.translatable("fogged.goggles.state." + shown.name().toLowerCase(Locale.ROOT)))
                .withStyle(shown == CompressorState.SEALED ? ChatFormatting.GREEN
                        : shown == CompressorState.PRESSURIZING ? ChatFormatting.YELLOW : ChatFormatting.RED);
        if (shownLoss > 0.0 && shownHeld > 0) {
            status.append(Component.translatable("fogged.goggles.losing_rate", amount(shownLoss))
                    .withStyle(ChatFormatting.GOLD));
        }
        return status;
    }

    private MutableComponent air() {
        int percent = shownHeld >= shownVolume ? 100 : Math.min(99, shownHeld * 100 / shownVolume);
        MutableComponent air = Component.translatable("fogged.goggles.air_value", percent)
                .withStyle(percent >= 100 ? ChatFormatting.AQUA : ChatFormatting.GOLD);
        if (shownPumped >= 0.05) {
            air.append(Component.translatable("fogged.goggles.filling_rate", amount(shownPumped))
                    .withStyle(ChatFormatting.AQUA));
        }
        return air;
    }

    // Air coming in: just the rate, with what is missing only when the intakes fall short.
    private MutableComponent airIn() {
        boolean noIntake = shownIntakes == 0;
        boolean short_ = !noIntake && shownFlow + 0.5 < shownNeed;
        MutableComponent text = noIntake ? Component.translatable("fogged.goggles.air_in_none")
                : short_ ? Component.translatable("fogged.goggles.air_in_short", amount(shownFlow), amount(shownNeed))
                : Component.translatable("fogged.goggles.air_in_ok", amount(shownFlow));
        return text.withStyle(noIntake ? ChatFormatting.RED : short_ ? ChatFormatting.GOLD : ChatFormatting.AQUA);
    }

    /** An amount the way Create Crafts & Additions writes energy: 950, 1.2k, 3.4M, 5.6G. */
    public static String amount(double value) {
        if (value >= 1.0E9) {
            return Math.round(value / 1.0E8) / 10.0 + "G";
        }
        if (value >= 1.0E6) {
            return Math.round(value / 1.0E5) / 10.0 + "M";
        }
        if (value >= 1000) {
            return Math.round(value / 100.0) / 10.0 + "k";
        }
        return Integer.toString((int) Math.round(value));
    }

    // A grey label, and its value on the line below, both indented under the header.
    private static void pair(List<Component> tooltip, String label, Component value) {
        tooltip.add(line(Component.translatable(label).withStyle(ChatFormatting.GRAY)));
        tooltip.add(line(value));
    }

    /** A goggle line indented under the header, as Create's own are. */
    public static Component line(Component text) {
        return Component.literal("    ").append(text);
    }
}
