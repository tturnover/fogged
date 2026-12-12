package com.fogged.entity;

import java.util.List;

import com.fogged.rig.RigActor;
import com.fogged.rig.RigGameplay;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.control.MoveControl;
import net.minecraft.world.level.Level;

/**
 * A mob drawn by the rig, whose model sets its step height (reach bones) and turn rate (max_turn), capped
 * from every source so a big creature turns slowly and walks wide arcs. It can play an action animation over
 * everything until cleared, synced and saved.
 */
public abstract class RiggedMob extends PathfinderMob implements RigActor {

    private static final EntityDataAccessor<String> ACTION = SynchedEntityData.defineId(RiggedMob.class, EntityDataSerializers.STRING);

    /** Most it turns in a tick, in degrees; 0 leaves turning to vanilla. */
    private final float maxTurn;
    private final String model;
    /** Whether the current action is one the model stands still for. Server side. */
    private boolean still;

    protected RiggedMob(EntityType<? extends RiggedMob> type, Level level, String model) {
        super(type, level);
        this.model = model;
        maxTurn = RigGameplay.maxTurnPerTick(model);
        if (maxTurn > 0) {
            moveControl = new TurnLimitedMoveControl(this, maxTurn);
        }
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(ACTION, "");
    }

    @Override
    public String rigAction() {
        return entityData.get(ACTION);
    }

    /** Plays an action from {@link #actions()}; empty clears it. */
    public void setAction(String action) {
        entityData.set(ACTION, action);
        still = !action.isEmpty() && RigGameplay.standsStill(model, action);
    }

    public List<String> actions() {
        return RigGameplay.actions(model);
    }

    /** Whether its action keeps it from walking. */
    public boolean standingStill() {
        return still;
    }

    @Override
    public void tick() {
        super.tick();
        if (maxTurn > 0) {
            // The body follows the yaw (or the head, standing still); hold it to the same rate.
            yBodyRot = yBodyRotO + Mth.clamp(Mth.wrapDegrees(yBodyRot - yBodyRotO), -maxTurn, maxTurn);
        }
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        RigGameplay.restore(this); // the model's step height, not the one saved with the world
        setAction(tag.getString("RigAction"));
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putString("RigAction", rigAction());
    }

    /**
     * Vanilla's move control, with the yaw held to {@code maxTurn} a tick from where it started the tick
     * (which also catches a goal that set it directly, like looking at a target), and moving slowed by how
     * far it still faces off its way.
     */
    static final class TurnLimitedMoveControl extends MoveControl {
        private final float maxTurn;

        TurnLimitedMoveControl(Mob mob, float maxTurn) {
            super(mob);
            this.maxTurn = maxTurn;
        }

        @Override
        public void tick() {
            assert mob != null : "look control without a mob";
            assert mob.level() != null : "a mob outside a level";
            clampYaw();
            boolean moving = operation == Operation.MOVE_TO;
            double dx = wantedX - mob.getX();
            double dz = wantedZ - mob.getZ();
            super.tick();
            clampYaw();
            if (moving && dx * dx + dz * dz > 1e-6) {
                float wanted = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90;
                float off = Math.abs(Mth.wrapDegrees(wanted - mob.getYRot()));
                mob.setSpeed(mob.getSpeed() * Math.max(0.15f, Mth.cos(Math.min(90, off) * Mth.DEG_TO_RAD)));
            }
        }

        private void clampYaw() {
            float turned = Mth.wrapDegrees(mob.getYRot() - mob.yRotO);
            if (Math.abs(turned) > maxTurn) {
                mob.setYRot(mob.yRotO + Math.copySign(maxTurn, turned));
            }
        }
    }
}
