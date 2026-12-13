package com.fogged.gametest;

import com.fogged.Fogged;
import com.fogged.murk.FilterCarry;
import com.fogged.registry.ModDataComponents;

import java.util.List;

import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.RecipeType;
import net.neoforged.neoforge.gametest.GameTestHolder;
import net.neoforged.neoforge.gametest.PrefixGameTestTemplate;

/** Crafting is no wash: a filter made from polluted ones keeps their murk, shared out; other results take none. */
@GameTestHolder(Fogged.MODID)
@PrefixGameTestTemplate(false)
public final class FilterRecipeTests {

    private FilterRecipeTests() {}

    @GameTest(template = "empty")
    public static void dyedWoolKeepsItsMurk(GameTestHelper helper) {
        ItemStack dirty = new ItemStack(Items.WHITE_WOOL);
        dirty.set(ModDataComponents.POLLUTION.get(), 5);
        ItemStack fromClean = dye(helper, new ItemStack(Items.WHITE_WOOL));
        ItemStack fromDirty = dye(helper, dirty);
        if (!fromClean.is(Items.RED_WOOL) || !fromDirty.is(Items.RED_WOOL)) {
            helper.fail("red dye did not make red wool: " + fromClean + ", " + fromDirty);
        } else if (fromClean.has(ModDataComponents.POLLUTION.get())) {
            helper.fail("clean wool came out polluted");
        } else if (fromDirty.getOrDefault(ModDataComponents.POLLUTION.get(), 0) != 5) {
            helper.fail("polluted wool came out with " + fromDirty.get(ModDataComponents.POLLUTION.get()));
        } else {
            helper.succeed();
        }
    }

    @GameTest(template = "empty")
    public static void suitKeepsExactMurk(GameTestHelper helper) {
        ItemStack dirty = new ItemStack(Items.WHITE_WOOL);
        dirty.set(ModDataComponents.POLLUTION.get(), 1429);
        ItemStack back = dirty;
        for (int i = 0; i < 10; i++) { // fitted and taken out again and again
            back = com.fogged.item.FogWalker.takeOut(com.fogged.item.FogWalker.fit(back));
        }
        int held = back.getOrDefault(ModDataComponents.POLLUTION.get(), 0);
        if (held != 1429) {
            helper.fail("a filter fitted and taken out ten times holds " + held + ", not 1429");
        } else {
            helper.succeed();
        }
    }

    @GameTest(template = "empty")
    public static void craftedMurkIsSharedOverFilters(GameTestHelper helper) {
        ItemStack clogged = new ItemStack(Items.WHITE_WOOL);
        clogged.set(ModDataComponents.POLLUTION.get(), 2000);
        CraftingInput input = CraftingInput.of(1, 1, List.of(clogged));
        ItemStack four = new ItemStack(Items.WHITE_WOOL, 4);
        FilterCarry.carry(input, four);
        ItemStack carpets = new ItemStack(Items.WHITE_CARPET, 3);
        FilterCarry.carry(input, carpets);
        int each = four.getOrDefault(ModDataComponents.POLLUTION.get(), 0);
        if (each != 500) { // a clogged wool's 2000 blocks of murk over four
            helper.fail("four wool from one clogged came out holding " + each + ", not 500");
        } else if (carpets.has(ModDataComponents.POLLUTION.get())) {
            helper.fail("carpet, no filter, took murk");
        } else {
            helper.succeed();
        }
    }

    private static ItemStack dye(GameTestHelper helper, ItemStack wool) {
        CraftingInput input = CraftingInput.of(2, 1, List.of(new ItemStack(Items.RED_DYE), wool));
        var level = helper.getLevel();
        var recipes = level.getRecipeManager();
        var match = recipes.getRecipeFor(RecipeType.CRAFTING, input, level);
        if (match.isEmpty()) {
            return ItemStack.EMPTY;
        }
        var recipe = match.get().value();
        return recipe.assemble(input, level.registryAccess());
    }
}
