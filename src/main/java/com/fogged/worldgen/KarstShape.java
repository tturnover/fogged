package com.fogged.worldgen;

import net.minecraft.util.Mth;
import static com.fogged.worldgen.KarstRock.*;
import static com.fogged.worldgen.KarstPillarsFeature.*;
import static com.fogged.worldgen.KarstCarver.*;
import static com.fogged.worldgen.KarstPlacement.*;

/** The karst pillars' shape: each tower's layer outline by height, with ribs, ledges, strata and the support carried down. */
final class KarstShape {
    private KarstShape() {
    }

    /** One horizontal slice of a tower: where its axis is at that height, and its outline round it. */
    record Layer(double cx, double cz, double[] angular, double widest) {

        /** Whether the tower occupies this column at this height. Pure -- works outside any chunk. */
        boolean contains(int x, int z) {
            return within(x, z, 0.0);
        }

        /** How far outside the rock face this column lies, in blocks. Negative inside. */
        double beyond(int x, int z) {
            double ox = x + 0.5 - cx;
            double oz = z + 0.5 - cz;
            double theta = Math.atan2(oz, ox);
            int bucket = Math.floorMod(
                    Mth.floor(theta / (Math.PI * 2.0) * ANGULAR_STEPS + 0.5), ANGULAR_STEPS);
            return Math.sqrt(ox * ox + oz * oz) - angular[bucket];
        }

        /** As {@link #contains}, with every spoke lengthened by {@code extra} -- used for the skirt. */
        boolean within(int x, int z, double extra) {
            assert Double.isFinite(extra) : "extra " + extra;
            double ox = x + 0.5 - cx;
            double oz = z + 0.5 - cz;
            double distSqr = ox * ox + oz * oz;
            double reach = widest + extra;
            if (distSqr > reach * reach) {
                return false; // outside even the longest spoke, so no need to find the angle
            }
            double theta = Math.atan2(oz, ox);
            int bucket = Math.floorMod(
                    Mth.floor(theta / (Math.PI * 2.0) * ANGULAR_STEPS + 0.5), ANGULAR_STEPS);
            double spoke = angular[bucket] + extra;
            return distSqr <= spoke * spoke;
        }
    }

    // The tower's slice at height y into the given table, or null. No spoke is shorter than in the slice
    // above (support), so rock never hangs over air; the undercut is the only exception.
    static Layer layer(Tower tower, int y, double waterMark, double[] angular, double[] support) {
        if (y < tower.bottomY() || y > tower.topY()) {
            return null;
        }
        double t = (y - tower.bottomY()) / tower.height();
        double profile = verticalProfile(tower, t, y, waterMark);
        if (profile <= 0.0) {
            return null;
        }
        double layerRadius = tower.radius() * profile;
        double twist = (y - tower.bottomY()) * tower.twist();
        // A faceted tower is a smoother one: the lumps are what make karst knobbly, and a dolerite
        // column has none of them.
        double lumpScale = 1.0 - LUMP_SUPPRESSION * tower.facetStrength();
        double sector = Math.PI * 2.0 / tower.facetSides();
        // Inside the undercut the tower is MEANT to draw back in under itself, so the support clamp
        // stands down for those few blocks.
        boolean undercutting = Math.abs(y - waterMark) < NOTCH_HALF_HEIGHT;

        double widest = 0.0;
        for (int a = 0; a < ANGULAR_STEPS; a++) {
            double theta = a * (Math.PI * 2.0 / ANGULAR_STEPS);

            double lump = 1.0;
            for (int i = 0; i < LUMP_ORDERS.length; i++) {
                lump += LUMP_AMPLITUDES[i] * lumpScale
                        * Math.cos(LUMP_ORDERS[i] * (theta + twist) + tower.lumpPhase()[i]);
            }

            // Flat faces: the radial extent of a regular polygon, blended in by facetStrength. At full
            // strength this is exactly a polygon of facetSides sides; at zero it leaves the circle be.
            double intoSector = Mth.positiveModulo(theta + twist - tower.facetPhase(), sector) - sector * 0.5;
            double polygon = Math.cos(Math.PI / tower.facetSides()) / Math.cos(intoSector);
            double facet = 1.0 + tower.facetStrength() * (polygon - 1.0);

            double r = layerRadius * lump * facet + ledgeBoost(tower, y, theta)
                    + ribBoost(tower, y, theta);
            if (!undercutting) {
                r = Math.max(r, support[a]);
            }
            angular[a] = Math.max(0.0, r);
            widest = Math.max(widest, angular[a]);
        }
        if (widest <= 0.0) {
            return null;
        }
        double cx = tower.baseX() + tower.driftX() * (y - tower.bottomY());
        double cz = tower.baseZ() + tower.driftZ() * (y - tower.bottomY());
        return new Layer(cx, cz, angular, widest);
    }

    // How far this height's ribs push the outline out at this angle. Constant through a band and
    // reshuffled at every boundary, so a rib begins abruptly at a joint -- and the support clamp then
    // carries it down from there.
    static double ribBoost(Tower tower, int y, double theta) {
        assert tower != null : "rib of no tower";
        int band = Math.floorDiv(tower.topY() - y, Math.max(1, Mth.floor(tower.strataFine())));
        double boost = 0.0;
        for (int i = 0; i < RIBS_PER_BAND; i++) {
            long hash = mix(tower.strataSeed(), band, i, 0x81BBEDL);
            double angle = ((hash >>> 40) / (double) (1L << 24)) * Math.PI * 2.0;
            double amount = ((hash >>> 16) & 0xFFFFFL) / (double) (1L << 20);
            double width = ((hash >>> 4) & 0xFFFL) / (double) (1L << 12);
            double halfWidth = Math.toDegrees(
                    RIB_HALF_WIDTH_MIN + width * (RIB_HALF_WIDTH_MAX - RIB_HALF_WIDTH_MIN));
            double apart = Math.abs(Mth.wrapDegrees(Math.toDegrees(theta - angle)));
            if (apart >= halfWidth) {
                continue;
            }
            double f = 1.0 - apart / halfWidth;
            boost += tower.radius() * RIB_EXTRA_MAX * amount * amount * f * f * (3.0 - 2.0 * f);
        }
        return boost;
    }

    // How far a bench pushes the outline out at this height and angle.
    //
    // Flat on top and abrupt at the bottom, deliberately: holding the extra constant through the
    // bench's whole thickness is what keeps its top level enough to grass, and the buttress that
    // carries it is not drawn here at all -- the support clamp in layer() grows one automatically out
    // of whatever the bench needs, which is both simpler and impossible to get wrong.
    static double ledgeBoost(Tower tower, int y, double theta) {
        double boost = 0.0;
        for (Ledge ledge : tower.ledges()) {
            if (y > ledge.topY() || y <= ledge.topY() - ledge.thickness()) {
                continue;
            }
            double apart = Math.abs(Mth.wrapDegrees(Math.toDegrees(theta - ledge.angle())));
            double halfWidth = Math.toDegrees(ledge.halfWidth());
            if (apart >= halfWidth) {
                continue;
            }
            // Eased across the sector so a bench tapers into the flank at its ends rather than
            // stopping dead. That easing is horizontal, so it does not tilt the top.
            double f = 1.0 - apart / halfWidth;
            boost += ledge.extra() * f * f * (3.0 - 2.0 * f);
        }
        return boost;
    }

    // Hand this slice's finished outline down to the next one as the minimum it must carry.
    static void carrySupport(double[] support, Layer layer) {
        if (layer == null) {
            return; // a gap holds nothing up, so the requirement passes through unchanged
        }
        System.arraycopy(layer.angular(), 0, support, 0, support.length);
    }

    // Level enough for soil: every neighbouring column has ground within a block of this one, asked of
    // the geometry so grass doesn't stop at chunk lines. Same-height solids would leave domes bald.
    static boolean isLevel(Layer current, Layer below, int x, int z) {
        return supported(current, below, x - 1, z) && supported(current, below, x + 1, z)
                && supported(current, below, x, z - 1) && supported(current, below, x, z + 1);
    }

    // Ground under this neighbouring column at this height or the one under it -- so a step of one is
    // still level ground, and a step of two is a drop.
    static boolean supported(Layer current, Layer below, int x, int z) {
        return current.contains(x, z) || (below != null && below.contains(x, z));
    }

    // Radius multiplier at height fraction t (world height y), before the cross-section is applied.
    static double verticalProfile(Tower tower, double t, int y, double waterMark) {
        assert tower != null : "profile of no tower";
        assert t >= -1.0e-6 && t <= 1.0 + 1.0e-6 : "profile t " + t;
        double profile = 1.0 - tower.taper() * t;

        // Widen downward through the strata: flat through each band, easing out to the next over the
        // top of it. Monotonic by construction, so no band can ever hang over the one below.
        profile *= 1.0 + strataWiden(tower, y);

        // The undercut: a notch bitten out at the murk's high-water mark, deepest exactly at the line
        // and easing out over a few blocks either side. A tower that stops short of the mark never
        // reaches it and simply goes without.
        double fromMark = Math.abs(y - waterMark);
        if (fromMark < NOTCH_HALF_HEIGHT) {
            double bite = 1.0 - fromMark / NOTCH_HALF_HEIGHT;
            profile *= 1.0 - NOTCH_DEPTH * bite * bite;
        }

        // The cap. A shallow one on a faceted tower barely rounds the rim and leaves a broad flat top
        // to stand on; a deep one on a karst tower domes it off.
        if (t > 1.0 - tower.dome()) {
            double intoDome = (t - (1.0 - tower.dome())) / tower.dome(); // 0 at the shoulder, 1 at the tip
            profile *= Math.sqrt(Math.max(0.0, 1.0 - intoDome * intoDome));
        }
        return profile;
    }

    // How much wider the tower is here than at its crown, as a fraction of its radius. 0 at the top,
    // strataTotal at the foot, never decreasing on the way down.
    static double strataWiden(Tower tower, int y) {
        double fromTop = tower.topY() - y;
        double height = tower.height();
        double fine = bandRamp(fromTop, tower.strataFine(), tower.strataEase(), height);
        double coarse = bandRamp(fromTop, tower.strataCoarse(), tower.strataEase(), height);
        double mixed = fine * tower.strataBlend() + coarse * (1.0 - tower.strataBlend());
        return tower.strataTotal() * Math.pow(mixed, STRATA_CROWN_BIAS);
    }

    // One scale of banding, 0 at the crown and 1 at the foot. Flat through the body of each band and
    // eased across to the next over the first {@code ease} of it -- so the joint is a slope a couple of
    // blocks deep, which is what turns a lip into a shoulder.
    static double bandRamp(double fromTop, double bandHeight, double ease, double height) {
        double u = fromTop / bandHeight;
        double band = Math.floor(u);
        double frac = Math.min(1.0, (u - band) / ease);
        double eased = band + frac * frac * (3.0 - 2.0 * frac);
        return eased / Math.max(1.0, height / bandHeight);
    }

}
