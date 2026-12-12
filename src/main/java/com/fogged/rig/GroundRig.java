package com.fogged.rig;

import org.joml.Quaternionf;
import org.joml.Vector3f;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Fits an animated pose, authored on a flat floor, to the ground: the body takes the planted feet's
 * weighted height and slope, and each leg bends or slides for the rest. Bones, scales and tuning are
 * described in blockbench/README.md ("How the ground fit works").
 */
final class GroundRig {

    /** A jump in ground or body height bigger than this (blocks) is a teleport, taken at once. */
    private static final double SNAP = 4;

    private GroundRig() {}

    // One fit's shared state: the model, how much of the fit the animation wants, and each contact's
    // place, plant weight, sole guard and ground (pixels from the animation's floor).
    private static final class Fit {
        final RigLayout layout;
        final RigGeometry g;
        final RigTuning t;
        final RigLayout.Leg[] legs;
        final RigPose pose;
        final RigState state;
        final float maxStep;
        final float depth;
        final float strength;
        final float ease;
        final Vector3f[] contact;
        final float[] weight;
        final float[] bodyWeight;
        final float[] guard;
        final boolean[] found; // real ground under it, not just the end of the search
        final float[] ground;
        float weightSum;
        float heightSum;

        Fit(RigModel model, RigPose pose, RigState state, float maxStep, float strength, float ease) {
            assert model != null && pose != null && state != null : "fit without a model, pose or state";
            assert maxStep >= 0.0F && strength >= 0.0F && ease >= 0.0F : "negative tuning";
            layout = model.layout();
            g = model.geometry();
            t = model.tuning();
            legs = layout.legs;
            this.pose = pose;
            this.state = state;
            this.maxStep = maxStep;
            this.depth = maxStep + Math.max(0, t.reachDown());
            this.strength = strength;
            this.ease = ease;
            int n = legs.length;
            contact = new Vector3f[n];
            weight = new float[n];
            bodyWeight = new float[n];
            guard = new float[n];
            found = new boolean[n];
            ground = new float[n];
        }
    }

    static void apply(RigModel model, RigPose pose, RigState state, Entity entity, Vec3 origin, float bodyYaw, float dt) {
        assert entity != null && origin != null : "ground fit without an entity";
        RigLayout layout = model.layout();
        RigGeometry g = model.geometry();
        RigTuning t = model.tuning();
        if (layout.legs.length == 0) {
            return;
        }
        float maxStep = t.maxStep() >= 0 ? t.maxStep() : entity.maxUpStep();
        Quaternionf toWorld = new Quaternionf().rotationY((float) Math.toRadians(180 - bodyYaw));
        pose.solve(g);
        // How much of the fit the animation wants right now: the `ground` bone's scale for all of it.
        float strength = layout.ground >= 0 ? clamp01(pose.scale[layout.ground * 3]) : 1;
        state.ensureLegs(layout.legs.length);
        Fit f = new Fit(model, pose, state, maxStep, strength, rate(t.ease(), dt));
        probeFeet(f, entity, origin, toWorld, dt);
        if (layout.tiltBones.length > 0) {
            tilt(f.legs, f.contact, f.bodyWeight, f.ground, state, t, dt);
        }
        liftBody(f, origin, dt);
        if (layout.tiltBones.length > 0) {
            leanBody(f);
        }
        pose.solve(g);
        for (int i = 0; i < f.legs.length; i++) {
            fitLeg(f, i);
        }
    }

    // 1. Each contact's place, how planted it is and the ground under it, probed every frame so a lifted
    // foot comes down knowing it; smoothed as world heights, so the entity's instant step up never shows.
    private static void probeFeet(Fit f, Entity entity, Vec3 origin, Quaternionf toWorld, float dt) {
        assert f != null && entity != null && origin != null && toWorld != null : "probe without a fit";
        RigTuning t = f.t;
        RigState state = f.state;
        float footRate = rate(t.footSmoothing(), dt);
        for (int i = 0; i < f.legs.length; i++) {
            RigLayout.Leg leg = f.legs[i];
            Vector3f c = f.pose.pivotOf(f.g, leg.contact());
            f.contact[i] = c;
            float plant = 1 - clamp01((c.y - t.plantLow()) / Math.max(1e-3f, t.plantHigh() - t.plantLow()));
            float mode = f.pose.scale[leg.contact() * 3]; // 0 off, 1 fitted and kept out of blocks, 2 fitted
            plant *= clamp01(mode);
            // A leg with a reach_<id>_down bone looks as deep as it plus a step, the most the body may lower.
            Vector3f wp = toWorld.transform(new Vector3f(c.x, 0, c.z).div(16));
            float legDepth = leg.down() >= 0
                    ? Math.max(0, -f.pose.pivotOf(f.g, leg.down()).y / 16) + f.maxStep : f.depth;
            double h = groundAt(entity, origin.x + wp.x, origin.y, origin.z + wp.z, f.maxStep, legDepth);
            boolean reachable = !Double.isNaN(h); // NaN: inside something taller than a step
            f.found[i] = reachable && h > -legDepth + 1e-3;
            boolean underBody = reachable && h >= -f.maxStep; // deeper is a drop: reach, but don't follow
            if (reachable) {
                double y = origin.y + h;
                double last = state.footY[i];
                state.footY[i] = Double.isNaN(last) || Math.abs(y - last) > SNAP ? y : last + (y - last) * footRate;
            }
            state.footReach[i] += ((reachable ? 1 : 0) - state.footReach[i]) * footRate;
            state.footBody[i] += ((underBody ? 1 : 0) - state.footBody[i]) * footRate;
            if (Double.isNaN(state.footY[i])) {
                continue; // never seen ground: left to the animation
            }
            f.ground[i] = (float) (state.footY[i] - origin.y) * 16;
            f.weight[i] = plant * state.footReach[i];
            f.bodyWeight[i] = plant * state.footBody[i];
            f.guard[i] = clamp01(1 - Math.abs(mode - 1));
            f.weightSum += f.bodyWeight[i];
            f.heightSum += f.bodyWeight[i] * f.ground[i];
        }
    }

    // 2. The body eases toward the feet's weighted height, kept where every planted foot can still reach
    // its ground (putting a floating foot down wins); with no foot down it keeps its last lift, so a fall carries it.
    private static void liftBody(Fit f, Vec3 origin, float dt) {
        assert f != null && origin != null : "lift without a fit";
        RigState state = f.state;
        float lift = f.weightSum > 1e-3f ? f.heightSum / f.weightSum : state.bodyLift * 16;
        float lowest = Float.NEGATIVE_INFINITY;
        float highest = Float.POSITIVE_INFINITY;
        for (int i = 0; i < f.legs.length; i++) {
            if (f.weight[i] < 0.5f || !f.found[i]) {
                continue; // lifted, or nothing under it (a cliff edge: reach down, but don't crouch for it)
            }
            // A lean already carries each hip part of the way to its ground.
            float leaned = 0;
            if (f.layout.tiltBones.length > 0) {
                Vector3f pivot = f.g.bones[f.layout.tiltBones[0]].pivot;
                leaned = (state.slopeX * (f.contact[i].x - pivot.x) + state.slopeZ * (f.contact[i].z - pivot.z)) * f.strength;
            }
            float[] reach = reach(f.g, f.pose, f.legs[i], f.contact[i], f.maxStep);
            lowest = Math.max(lowest, f.ground[i] - leaned - reach[0]);
            highest = Math.min(highest, f.ground[i] - leaned + reach[1]);
        }
        lift = lowest <= highest ? Math.max(lowest, Math.min(highest, lift)) : highest;
        state.bodyLift = lift / 16;
        double bodyTarget = origin.y + state.bodyLift;
        state.bodyY = Double.isNaN(state.bodyY) || Math.abs(bodyTarget - state.bodyY) > SNAP ? bodyTarget
                : state.bodyY + (bodyTarget - state.bodyY) * rate(f.t.bodySmoothing(), dt);
        float body = (float) Math.max(-f.depth, Math.min(f.maxStep, state.bodyY - origin.y)) * 16 * f.strength;
        state.bodyShift += (body - state.bodyShift) * f.ease;
        for (int bone : f.layout.bodyBones) {
            f.pose.addPositionY(bone, state.bodyShift);
        }
    }

    // The tilt bones lean to the ground's slope, and the level bones turn back by as much.
    private static void leanBody(Fit f) {
        assert f != null && f.state != null : "lean without a fit";
        assert f.g != null : "lean without geometry";
        RigState state = f.state;
        f.pose.solve(f.g);
        Vector3f normal = new Vector3f(-state.slopeX, 1, -state.slopeZ).normalize();
        state.lean.slerp(new Quaternionf().slerp(new Quaternionf().rotationTo(new Vector3f(0, 1, 0), normal), f.strength), f.ease);
        Quaternionf lean = new Quaternionf(state.lean);
        for (int bone : f.layout.tiltBones) {
            f.pose.rotateInModelSpace(f.g, bone, lean);
            f.pose.solve(f.g);
        }
        Quaternionf back = new Quaternionf(lean).conjugate();
        for (int bone : f.layout.levelBones) {
            f.pose.rotateInModelSpace(f.g, bone, back);
            f.pose.solve(f.g);
        }
    }

    // 3. A planted leg bends to put its contact on the ground, within its reach bones (a pillar without
    // one slides a step at most), and a guarded foot, lifted or not, comes up out of it.
    private static void fitLeg(Fit f, int i) {
        assert f != null && i >= 0 : "leg " + i;
        RigGeometry g = f.g;
        RigPose pose = f.pose;
        RigLayout.Leg leg = f.legs[i];
        float fit = f.weight[i] * f.strength;
        float stop = f.guard[i] * f.strength;
        Vector3f now = pose.pivotOf(g, leg.contact());
        float high = leg.up() >= 0 ? pose.pivotOf(g, leg.up()).y : leg.pillar() ? now.y + f.maxStep * 16 : Float.POSITIVE_INFINITY;
        float y = now.y;
        if (fit > 0) {
            float low = leg.down() >= 0 ? pose.pivotOf(g, leg.down()).y : leg.pillar() ? now.y - f.maxStep * 16 : Float.NEGATIVE_INFINITY;
            if (leg.pillar() && leg.down() >= 0) {
                low = Math.max(low, now.y - slideLeft(g, pose, leg));
            }
            y += (f.contact[i].y + f.ground[i] - y) * fit;
            y = Math.max(Math.min(low, high), Math.min(high, y));
        }
        RigState state = f.state;
        state.legShift[i] += (y - now.y - state.legShift[i]) * f.ease;
        y = now.y + state.legShift[i];
        if (state.legShift[i] < 0 && leg.pillar() && leg.down() >= 0) {
            y = Math.max(y, now.y - Math.max(0, slideLeft(g, pose, leg))); // easing doesn't pull it out of the body
        }
        if (y < f.ground[i]) {
            y = Math.max(y, Math.min(high, y + (f.ground[i] - y) * stop)); // never pulls a raised foot back down
        }
        if (y == now.y) {
            return;
        }
        if (leg.pillar()) {
            pose.moveInModelSpace(g, leg.upper(), new Vector3f(0, y - now.y, 0));
            pose.solve(g);
        } else {
            reach(g, pose, leg, new Vector3f(now.x, y, now.z));
        }
    }

    /**
     * How far a leg's sole may move up and down from where the animation has it, in pixels: its reach
     * bones where it has them; otherwise a step for a pillar, and for a jointed leg as far as it
     * straightens (it can always fold up). Measured before the body moves, which carries both alike.
     */
    private static float[] reach(RigGeometry g, RigPose pose, RigLayout.Leg leg, Vector3f contact, float maxStep) {
        assert g != null && pose != null && leg != null && contact != null : "reach without a leg";
        assert maxStep >= 0.0F : "negative step";
        float up, down;
        if (leg.pillar()) {
            up = down = maxStep * 16;
        } else {
            float length = pose.pivotOf(g, leg.upper()).distance(pose.pivotOf(g, leg.lower()))
                    + pose.pivotOf(g, leg.lower()).distance(contact);
            up = Float.POSITIVE_INFINITY;
            down = Math.max(0, length - pose.pivotOf(g, leg.upper()).distance(contact));
        }
        if (leg.up() >= 0) {
            up = pose.pivotOf(g, leg.up()).y - contact.y;
        }
        if (leg.down() >= 0) {
            down = contact.y - pose.pivotOf(g, leg.down()).y;
            if (leg.pillar()) {
                down = Math.min(down, slideLeft(g, pose, leg));
            }
        }
        return new float[] {up, down};
    }

    // How much further a pillar may slide down, in pixels: the down bone's depth below the resting sole,
    // less what the animation already slid it, as a pillar's top doesn't rise when the leg swings out.
    private static float slideLeft(RigGeometry g, RigPose pose, RigLayout.Leg leg) {
        float hidden = g.bones[leg.contact()].pivot.y - g.bones[leg.down()].pivot.y;
        return hidden + pose.position[leg.upper() * 3 + 1];
    }

    /**
     * Two-bone reach: turns the upper and lower bone, each about its own pivot and only in the plane
     * the leg already bends in, so the contact lands on {@code target} (or as near as the leg allows).
     */
    private static void reach(RigGeometry g, RigPose pose, RigLayout.Leg leg, Vector3f target) {
        assert g != null && pose != null && leg != null && target != null : "reach without a leg";
        Vector3f hip = pose.pivotOf(g, leg.upper());
        Vector3f knee = pose.pivotOf(g, leg.lower());
        Vector3f foot = pose.pivotOf(g, leg.contact());

        Vector3f upper = new Vector3f(knee).sub(hip);
        Vector3f lower = new Vector3f(foot).sub(knee);
        float a = upper.length();
        float b = lower.length();
        Vector3f toTarget = new Vector3f(target).sub(hip);
        float d = toTarget.length();
        if (a < 1e-4f || b < 1e-4f || d < 1e-4f) {
            return;
        }
        d = Math.max(Math.abs(a - b) + 1e-3f, Math.min(a + b - 1e-3f, d));
        Vector3f dir = toTarget.normalize();

        // The bend plane. A dead-straight leg has none, so it folds its knee toward the model's front.
        Vector3f axis = new Vector3f(upper).cross(new Vector3f(foot).sub(hip));
        if (axis.lengthSquared() < 1e-6f) {
            axis.set(-1, 0, 0);
        }
        axis.normalize();

        float cosHip = (a * a + d * d - b * b) / (2 * a * d);
        float hipAngle = (float) Math.acos(Math.max(-1, Math.min(1, cosHip)));
        Vector3f newUpper = new Quaternionf().rotationAxis(-hipAngle, axis).transform(new Vector3f(dir)).mul(a);

        pose.rotateInModelSpace(g, leg.upper(), new Quaternionf().rotationTo(upper.normalize(), new Vector3f(newUpper).normalize()));
        pose.solve(g);

        Vector3f newKnee = pose.pivotOf(g, leg.lower());
        Vector3f newFoot = pose.pivotOf(g, leg.contact());
        Vector3f reachFoot = new Vector3f(dir).mul(d).add(hip);
        pose.rotateInModelSpace(g, leg.lower(), new Quaternionf().rotationTo(
                newFoot.sub(newKnee).normalize(), reachFoot.sub(newKnee).normalize()));
        pose.solve(g);
    }

    /** Weighted least-squares plane through the planted feet, smoothed into the state's slopes. */
    private static void tilt(RigLayout.Leg[] legs, Vector3f[] contact, float[] weight, float[] ground,
            RigState state, RigTuning t, float dt) {
        double sw = 0, sx = 0, sz = 0, sxx = 0, szz = 0, sxz = 0, sh = 0, sxh = 0, szh = 0;
        int planted = 0;
        for (int i = 0; i < legs.length; i++) {
            double w = weight[i];
            if (w <= 0) {
                continue;
            }
            planted++;
            double x = contact[i].x, z = contact[i].z, h = ground[i];
            sw += w; sx += w * x; sz += w * z; sxx += w * x * x; szz += w * z * z; sxz += w * x * z;
            sh += w * h; sxh += w * x * h; szh += w * z * h;
        }
        float slopeX = 0, slopeZ = 0;
        if (planted >= 3) {
            // Centre the sums, then solve the 2x2 normal equations for the two slopes.
            double mx = sx / sw, mz = sz / sw, mh = sh / sw;
            double cxx = sxx / sw - mx * mx, czz = szz / sw - mz * mz, cxz = sxz / sw - mx * mz;
            double cxh = sxh / sw - mx * mh, czh = szh / sw - mz * mh;
            double det = cxx * czz - cxz * cxz;
            if (Math.abs(det) > 1e-3) {
                slopeX = (float) Math.max(-1, Math.min(1, (cxh * czz - czh * cxz) / det));
                slopeZ = (float) Math.max(-1, Math.min(1, (czh * cxx - cxh * cxz) / det));
            }
        }
        float k = rate(t.tiltSmoothing(), dt);
        state.slopeX += (slopeX - state.slopeX) * k;
        state.slopeZ += (slopeZ - state.slopeZ) * k;
    }

    /**
     * Height of the ground under a point, in blocks relative to {@code y}: up to {@code maxStep} above,
     * down to {@code depth} below, and {@code -depth} when nothing is there (a foot over a drop reaches
     * all the way down). NaN when the point is inside a block taller than a step.
     */
    private static double groundAt(Entity entity, double x, double y, double z, float maxStep, float depth) {
        Vec3 from = new Vec3(x, y + maxStep + 0.01, z);
        Vec3 to = new Vec3(x, y - depth - 0.01, z);
        BlockHitResult hit = entity.level().clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, entity));
        if (hit.isInside()) {
            return Double.NaN;
        }
        if (hit.getType() == HitResult.Type.MISS) {
            return -depth;
        }
        return Math.max(-depth, Math.min(maxStep, hit.getLocation().y - y));
    }

    private static float rate(float perSecond, float dt) {
        return perSecond <= 0 ? 1 : 1 - (float) Math.exp(-perSecond * dt);
    }

    private static float clamp01(float v) {
        return Math.max(0, Math.min(1, v));
    }
}
