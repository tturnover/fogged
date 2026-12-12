package com.fogged.air;

import com.fogged.murk.MurkField;
import com.fogged.murk.PlaneSensor;

import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/**
 * The one question the murk's rules ask: is this spot in breathable air, a filter's sphere or an air body?
 * Breathing, mobs and the scour all ask here, so they never disagree.
 */
public final class Shelter {

    /** True when the world-space {@code point} is in breathable air. */
    public static boolean isBreathable(Level level, Vec3 point) {
        return BreatheSpheres.isBreathable(level, point) || MurkField.inZone(level, point)
                || AirPockets.isBreathable(level, point);
    }

    /**
     * True when entity breathes clean air at its eyes; a player's room air is smoothed (AirtightSync), so
     * doorways don't flicker the bar.
     */
    public static boolean breathes(Entity entity) {
        if (BreatheSpheres.isBreathable(entity.level(), entity.getEyePosition())
                || MurkField.inZone(entity.level(), entity.getEyePosition())) {
            return true;
        }
        return entity instanceof Player player
                ? AirtightSync.sheltered(player)
                : AirPockets.isBreathable(entity.level(), entity.getEyePosition());
    }

    /** True when the block at {@code pos} stands in breathable air, and so is none of the murk's business. */
    public static boolean shelters(Level level, BlockPos pos) {
        if (PlaneSensor.onSubLevel(level, pos)) {
            Vec3 c = PlaneSensor.worldCenter(level, pos);
            return BreatheSpheres.isBreathable(level, c) || MurkField.inZone(level, c) || AirPockets.shelters(level, pos);
        }
        double x = pos.getX() + 0.5, y = pos.getY() + 0.5, z = pos.getZ() + 0.5;
        return BreatheSpheres.isBreathable(level, x, y, z) || MurkField.inZone(level, x, y, z)
                || AirPockets.shelters(level, pos);
    }

    private Shelter() {}
}
