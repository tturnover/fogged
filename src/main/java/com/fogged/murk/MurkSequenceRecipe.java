package com.fogged.murk;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;

import com.fogged.registry.ModRecipes;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeInput;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;

/**
 * A murk conversion of blocks standing together (a crop on farmland), turned all at once before single-block
 * rules: pattern parts have from, an optional to (none makes a condition) and an offset, defaulting to on top
 * of the last. rotate allows any facing; the transforms list writes a column with '+' (Config.parseSequence),
 * and nothing is craftable.
 */
public record MurkSequenceRecipe(List<Part> pattern, int depth, boolean rotate, boolean silent)
        implements Recipe<RecipeInput> {

    /** Most parts a pattern may have, and furthest a part may sit from the first along any axis. */
    public static final int MAX_PARTS = 16;
    public static final int MAX_REACH = 8;

    /**
     * One block of a pattern. {@code offset} is empty for "straight on top of the part before" (the
     * first part's is the origin); {@code to} is empty for a condition that is left as it stands.
     */
    public record Part(Optional<BlockPos> offset, List<String> from, Optional<String> to) {
        // "from" as one string or a list of them: one block is what most parts name, and a list of one
        // around it is noise. Kept in here, ahead of CODEC, so the two initialise in the right order.
        private static final Codec<List<String>> ONE_OR_MORE = Codec.withAlternative(
                Codec.STRING.listOf(1, 64), Codec.STRING.xmap(List::of, list -> list.get(0)));

        public static final Codec<Part> CODEC = RecordCodecBuilder.create(instance -> instance.group(
                BlockPos.CODEC.optionalFieldOf("offset").forGetter(Part::offset),
                ONE_OR_MORE.fieldOf("from").forGetter(Part::from),
                Codec.STRING.optionalFieldOf("to").forGetter(Part::to)
        ).apply(instance, Part::new));
    }

    public static final MapCodec<MurkSequenceRecipe> CODEC = RecordCodecBuilder.<MurkSequenceRecipe>mapCodec(instance ->
            instance.group(
                    Part.CODEC.listOf(1, MAX_PARTS).fieldOf("pattern").forGetter(MurkSequenceRecipe::pattern),
                    Codec.intRange(0, 512).optionalFieldOf("depth", 0).forGetter(MurkSequenceRecipe::depth),
                    Codec.BOOL.optionalFieldOf("rotate", false).forGetter(MurkSequenceRecipe::rotate),
                    Codec.BOOL.optionalFieldOf("silent", false).forGetter(MurkSequenceRecipe::silent)
            ).apply(instance, MurkSequenceRecipe::new))
            .validate(MurkSequenceRecipe::validate);

    // A pattern that changes nothing is a mistake rather than a rule, and one that reaches across half a
    // chunk would have the sweep reading blocks it has no business loading.
    private static DataResult<MurkSequenceRecipe> validate(MurkSequenceRecipe recipe) {
        if (!anyTo(recipe.pattern())) {
            return DataResult.error(() -> "murk_sequence: no part of the pattern has a \"to\"");
        }
        for (BlockPos offset : recipe.offsets()) {
            if (Math.abs(offset.getX()) > MAX_REACH || Math.abs(offset.getY()) > MAX_REACH
                    || Math.abs(offset.getZ()) > MAX_REACH) {
                return DataResult.error(() -> "murk_sequence: a part sits more than " + MAX_REACH
                        + " blocks from the first");
            }
        }
        return DataResult.success(recipe);
    }

    /**
     * Where each part sits relative to the first, in pattern order: its own offset where it gives one,
     * otherwise one block above the part before it.
     */
    public List<BlockPos> offsets() {
        List<BlockPos> out = new ArrayList<>(pattern.size());
        BlockPos previous = null;
        for (Part part : pattern) {
            BlockPos at = part.offset().orElse(previous == null ? BlockPos.ZERO : previous.above());
            out.add(at);
            previous = at;
        }
        return out;
    }

    // --- Recipe, none of which the murk uses (see MurkTransformRecipe) --------

    @Override
    public boolean matches(RecipeInput input, net.minecraft.world.level.Level level) {
        return false;
    }

    @Override
    public ItemStack assemble(RecipeInput input, HolderLookup.Provider registries) {
        return ItemStack.EMPTY;
    }

    @Override
    public boolean canCraftInDimensions(int width, int height) {
        return false;
    }

    @Override
    public ItemStack getResultItem(HolderLookup.Provider registries) {
        return ItemStack.EMPTY;
    }

    @Override
    public boolean isSpecial() {
        return true;
    }

    @Override
    public RecipeSerializer<?> getSerializer() {
        return ModRecipes.MURK_SEQUENCE_SERIALIZER.get();
    }

    @Override
    public RecipeType<?> getType() {
        return ModRecipes.MURK_SEQUENCE.get();
    }

    /** Through the codec on both sides, as {@link MurkTransformRecipe.Serializer} is and for the same reason. */
    public static final class Serializer implements RecipeSerializer<MurkSequenceRecipe> {
        private static final StreamCodec<RegistryFriendlyByteBuf, MurkSequenceRecipe> STREAM_CODEC =
                ByteBufCodecs.fromCodecWithRegistries(CODEC.codec());

        @Override
        public MapCodec<MurkSequenceRecipe> codec() {
            return CODEC;
        }

        @Override
        public StreamCodec<RegistryFriendlyByteBuf, MurkSequenceRecipe> streamCodec() {
            return STREAM_CODEC;
        }
    }

    private static boolean anyTo(List<Part> pattern) {
        for (Part p : pattern) {
            if (p.to().isPresent()) {
                return true;
            }
        }
        return false;
    }
}
