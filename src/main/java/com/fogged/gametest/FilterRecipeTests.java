package com.fogged.gametest;

import com.fogged.Fogged;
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

/** Crafting is no wash: dyeing polluted white wool red gives polluted red wool, clean gives clean. */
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
