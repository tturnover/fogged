package com.fogged;

import net.neoforged.neoforge.common.ModConfigSpec;

/** The two config builders, apart from Config so a section class can load first without building early. */
final class ConfigBuilders {
    static final ModConfigSpec.Builder COMMON = new ModConfigSpec.Builder();
    static final ModConfigSpec.Builder CLIENT = new ModConfigSpec.Builder();

    private ConfigBuilders() {
    }
}
