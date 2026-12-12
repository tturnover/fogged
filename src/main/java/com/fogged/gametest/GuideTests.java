package com.fogged.gametest;

import com.fogged.Fogged;
import com.fogged.guide.MetTrigger.Mechanic;
import com.fogged.registry.ModTriggers;

import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.GameType;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** Meeting the murk grants its guiding advancement: the trigger, its data and their link. */
@GameTestHolder(Fogged.MODID)
@PrefixGameTestTemplate(false)
public final class GuideTests {

    private GuideTests() {}

    // makeMockServerPlayerInLevel is marked for removal, but is 1.21.1's only way to a server player
    // with advancements in a game test.
    @SuppressWarnings("removal")
    @GameTest(template = "empty")
    public static void breathingMurkGrantsTheRoot(GameTestHelper helper) {
        ServerPlayer player = helper.makeMockServerPlayerInLevel();
        player.setGameMode(GameType.SURVIVAL);
        var advancements = helper.getLevel().getServer().getAdvancements();
        AdvancementHolder root = advancements.get(ResourceLocation.fromNamespaceAndPath(Fogged.MODID, "guide/root"));
        if (root == null) {
            helper.fail("no fogged:guide/root advancement loaded");
            return;
        }
        var progress = player.getAdvancements();
        if (progress.getOrStartProgress(root).isDone()) {
            helper.fail("the root was done before the murk was met");
            return;
        }
        ModTriggers.MET.get().fire(player, Mechanic.BREATHE_MURK);
        if (!progress.getOrStartProgress(root).isDone()) {
            helper.fail("breathing the murk did not grant the root");
            return;
        }
        helper.succeed();
    }
}
