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
    public static void craftedMurkIsSharedOverFilters(GameTestHelper helper) {
        ItemStack clogged = new ItemStack(Items.WHITE_WOOL);
        clogged.set(ModDataComponents.POLLUTION.get(), ModDataComponents.MAX_POLLUTION);
        CraftingInput input = CraftingInput.of(1, 1, List.of(clogged));
        ItemStack four = new ItemStack(Items.WHITE_WOOL, 4);
        FilterCarry.carry(input, four);
        ItemStack carpets = new ItemStack(Items.WHITE_CARPET, 3);
        FilterCarry.carry(input, carpets);
        int each = four.getOrDefault(ModDataComponents.POLLUTION.get(), 0);
        if (each != 2) { // a clogged wool's 7 steps over four: 1.75 each, rounded up
            helper.fail("four wool from one clogged came out at step " + each + ", not 2");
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
