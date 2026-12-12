package com.fogged.murk;

import com.fogged.registry.ModDataComponents;
import com.fogged.registry.ModRecipes;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import java.util.Arrays;
import java.util.stream.Stream;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Ingredient;
import net.neoforged.neoforge.common.crafting.ICustomIngredient;
import net.neoforged.neoforge.common.crafting.IngredientType;

/**
 * {@code {"type": "fogged:polluted", "base": <ingredient>}}: a filter matching {@code base} that holds murk.
 * Fan-washing recipes take it so they refuse clean filters, and JEI shows the input clogged.
 */
public record PollutedIngredient(Ingredient base) implements ICustomIngredient {
    public static final MapCodec<PollutedIngredient> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
            Ingredient.CODEC_NONEMPTY.fieldOf("base").forGetter(PollutedIngredient::base))
            .apply(i, PollutedIngredient::new));

    public static final StreamCodec<RegistryFriendlyByteBuf, PollutedIngredient> STREAM_CODEC =
            Ingredient.CONTENTS_STREAM_CODEC.map(PollutedIngredient::new, PollutedIngredient::base);

    public PollutedIngredient {
        assert base != null : "a polluted ingredient over nothing";
    }

    @Override
    public boolean test(ItemStack stack) {
        return stack != null && stack.getOrDefault(ModDataComponents.POLLUTION.get(), 0) > 0 && base.test(stack);
    }

    @Override
    public Stream<ItemStack> getItems() {
        return Arrays.stream(base.getItems()).map(PollutedIngredient::clogged);
    }

    @Override
    public boolean isSimple() {
        return false; // the match reads a data component, not just the item
    }

    @Override
    public IngredientType<?> getType() {
        return ModRecipes.POLLUTED_INGREDIENT.get();
    }

    private static ItemStack clogged(ItemStack stack) {
        ItemStack shown = stack.copy();
        shown.set(ModDataComponents.POLLUTION.get(), ModDataComponents.MAX_POLLUTION);
        return shown;
    }
}
