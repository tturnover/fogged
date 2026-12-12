package com.fogged.compat;

import com.fogged.client.CreateAirHud;


import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.neoforged.fml.ModList;

/**
 * Soft integration with Create's Encased Fan, read by name for the nozzle filter: its speed sets the radius
 * and its flow direction tells suck from blow. Degrades to an empty state if Create is absent or changes;
 * names no client class, as it runs on the server.
 */
public final class CreateCompatibility {

    // Create is optional at runtime. When it is absent every fan lookup below is skipped and the nozzle
    // filter simply stays inert; when it is there, its classes are named only in com.fogged.create,
    // which is loaded only then.
    private static final boolean CREATE = ModList.get().isLoaded("create");

    private static final ResourceLocation ENCASED_FAN = ResourceLocation.fromNamespaceAndPath("create", "encased_fan");

    /** A fan's readout: speed magnitude (RPM) and the direction it currently moves air (null if idle). */
    public record FanState(float speed, Direction airFlow) {
        public static final FanState NONE = new FanState(0.0F, null);
    }

    /**
     * The attached fan's state, checking the block on {@code attachSide} first (a Create nozzle only
     * attaches to a fan, so that is where it should be) then the remaining neighbours as a fallback.
     * Returns {@link FanState#NONE} when no running fan is found or Create is not present.
     */
    public static FanState attachedFan(Level level, BlockPos pos, Direction attachSide) {
        if (!CREATE) {
            return FanState.NONE; // Create not installed: no fans exist.
        }
        FanState best = fanAt(level, pos.relative(attachSide));
        if (best.speed() > 0.0F) {
            return best;
        }
        for (Direction d : Direction.values()) {
            if (d == attachSide) {
                continue;
            }
            FanState other = fanAt(level, pos.relative(d));
            if (other.speed() > 0.0F) {
                return other;
            }
        }
        return FanState.NONE;
    }

    /** Whether Create is installed at all. Callers can skip fan-dependent behaviour when it isn't. */
    public static boolean installed() {
        return CREATE;
    }

    /** True when the block at {@code pos} is a Create Encased Fan. */
    public static boolean isFan(BlockGetter level, BlockPos pos) {
        return CREATE && ENCASED_FAN.equals(net.minecraft.core.registries.BuiltInRegistries.BLOCK
                .getKey(level.getBlockState(pos).getBlock()));
    }

    /**
     * The direction a Create Encased Fan at {@code pos} faces (the way it blows / where its nozzle
     * attaches), or {@code null} if it is not a fan. Read generically off the block's {@code facing}
     * property, so there is still no compile dependency on Create's block class.
     */
    public static Direction fanFacing(BlockGetter level, BlockPos pos) {
        if (!isFan(level, pos)) {
            return null;
        }
        BlockState state = level.getBlockState(pos);
        for (Property<?> property : state.getProperties()) {
            if (property.getName().equals("facing") && state.getValue(property) instanceof Direction dir) {
                return dir;
            }
        }
        return null;
    }

    private static FanState fanAt(Level level, BlockPos pos) {
        if (!level.isLoaded(pos) || !isFan(level, pos)) {
            return FanState.NONE;
        }
        BlockEntity be = level.getBlockEntity(pos);
        return be == null ? FanState.NONE : com.fogged.create.CreateContent.fan(be);
    }

    private CreateCompatibility() {
    }
}
