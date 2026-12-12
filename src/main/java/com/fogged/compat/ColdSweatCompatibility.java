package com.fogged.compat;

import com.fogged.Fogged;

import com.momosoftworks.coldsweat.api.event.core.init.DefaultTempModifiersEvent;
import com.momosoftworks.coldsweat.api.event.core.registry.TempModifierRegisterEvent;
import com.momosoftworks.coldsweat.api.util.Temperature;

import com.momosoftworks.coldsweat.common.blockentity.HearthBlockEntity;
import com.momosoftworks.coldsweat.common.blockentity.IceboxBlockEntity;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.neoforged.bus.api.IEventBus;

/**
 * Everything fogged does with Cold Sweat, loaded only when Fogged found it. The murk is cold
 * (MurkTempModifier takes warmth while the eyes are under), and a smothered hearth throws out its fuel slot
 * but keeps its tank.
 */
public final class ColdSweatCompatibility {

    private static final ResourceLocation MURK = ResourceLocation.fromNamespaceAndPath(Fogged.MODID, "murk");

    private ColdSweatCompatibility() {
    }

    /** Register the murk's temperature modifier and hand it to players. Cold Sweat posts both on the game bus. */
    public static void register(IEventBus gameBus) {
        gameBus.addListener((TempModifierRegisterEvent event) -> event.register(MURK, MurkTempModifier::new));
        gameBus.addListener((DefaultTempModifiersEvent event) -> {
            if (event.getEntity() instanceof Player) {
                event.addModifier(Temperature.Trait.WORLD, new MurkTempModifier());
            }
        });
    }

    // Slot 0 is the fuel input on a hearth (its only slot) and on a boiler (whose other nine hold the
    // bottles it heats, which are not the murk's to throw out).
    private static final int FUEL_SLOT = 0;

    /**
     * Throws out a hearth's or boiler's fuel item, true when there was one. The slot is emptied before
     * setChanged, which would otherwise burn it into fuel.
     */
    public static boolean ejectFuel(Level level, BlockPos pos, BlockEntity be) {
        if (!(be instanceof HearthBlockEntity hearth) || be instanceof IceboxBlockEntity) {
            return false;
        }
        ItemStack fuel = hearth.getItem(FUEL_SLOT);
        if (fuel.isEmpty()) {
            return false;
        }
        Block.popResource(level, pos, fuel.copy());
        hearth.setItem(FUEL_SLOT, ItemStack.EMPTY);
        return true;
    }
}
