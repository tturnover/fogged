package com.fogged.rig;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a model's bone names say it has: naming is the whole contract with Blockbench, listed in
 * blockbench/README.md ("Bone names"). Anything that looks like part of a leg but makes no whole one is
 * reported, not guessed at.
 */
public final class RigLayout {

    /**
     * One leg: {@code upper} is the pillar itself when {@code lower} is -1. {@code up} and {@code down}
     * are its reach bones, or -1.
     */
    public record Leg(String id, int upper, int lower, int contact, int up, int down) {
        public boolean pillar() {
            return lower < 0;
        }
    }

    private static final Pattern UPPER = Pattern.compile("leg_(.+)_upper");
    private static final Pattern PILLAR = Pattern.compile("leg_(.+)");

    public final Leg[] legs;
    /** Bones that take the body height: {@code root}, or every top-level bone. */
    public final int[] bodyBones;
    public final int[] tiltBones;
    public final int[] levelBones;
    /** The {@code ground} control bone, or -1. */
    public final int ground;
    public final List<String> problems;

    private RigLayout(Leg[] legs, int[] bodyBones, int[] tiltBones, int[] levelBones, int ground, List<String> problems) {
        this.legs = legs;
        this.bodyBones = bodyBones;
        this.tiltBones = tiltBones;
        this.levelBones = levelBones;
        this.ground = ground;
        this.problems = problems;
    }

    /** Adds a leg's reach bones; one inside the leg would move with it and limit nothing, so it is refused. */
    private static Leg withReach(RigGeometry g, Leg leg, List<String> problems) {
        assert g != null && leg != null && problems != null : "reach of no leg";
        assert leg.upper >= 0 && leg.upper < g.bones.length : "leg bone " + leg.upper;
        int[] reach = new int[2];
        String[] names = {"reach_" + leg.id() + "_up", "reach_" + leg.id() + "_down"};
        for (int k = 0; k < 2; k++) {
            int bone = g.bone(names[k]);
            if (bone >= 0 && (bone == leg.upper() || g.descendsFrom(bone, leg.upper()))) {
                problems.add(names[k] + " is inside its leg, so it moves with it; put it beside the leg (in root or the body)");
                bone = -1;
            }
            reach[k] = bone;
        }
        return new Leg(leg.id(), leg.upper(), leg.lower(), leg.contact(), reach[0], reach[1]);
    }

    public static RigLayout of(RigGeometry g) {
        assert g != null : "layout of no geometry";
        assert g.bones.length > 0 : "geometry of no bones";
        List<String> problems = new ArrayList<>();
        List<Leg> legs = new ArrayList<>();
        it.unimi.dsi.fastutil.ints.IntArrayList tilt = new it.unimi.dsi.fastutil.ints.IntArrayList();
        it.unimi.dsi.fastutil.ints.IntArrayList level = new it.unimi.dsi.fastutil.ints.IntArrayList();
        for (int i = 0; i < g.bones.length; i++) {
            String name = g.bones[i].name;
            if (name.endsWith("_level")) {
                level.add(i);
            }
            if (name.endsWith("_tilt")) {
                tilt.add(i);
            }
            Leg leg = legAt(g, i, problems);
            if (leg != null) {
                legs.add(leg);
            }
        }
        checkStrays(g, legs, problems);
        int ground = g.bone("ground");
        if (ground >= 0) {
            boolean children = false;
            for (RigGeometry.Bone b : g.bones) {
                children |= b.parent == ground;
            }
            if (g.bones[ground].quads.length > 0 || children) {
                problems.add("ground is a control bone: its scale switches the ground fit, so it should hold nothing");
            }
        }
        // A leg hangs from a leaning body but doesn't lean with it: only its animation angles it.
        for (Leg leg : legs) {
            if (descendsFromAny(g, leg.upper, tilt)) {
                level.add(leg.upper);
            }
        }
        return new RigLayout(legs.toArray(new Leg[0]), bodyBones(g), tilt.toIntArray(),
                level.toIntArray(), ground, problems);
    }

    // The leg whose top bone is bone i (leg_<id> or leg_<id>_upper), or null; a malformed one is a problem.
    private static Leg legAt(RigGeometry g, int i, List<String> problems) {
        String name = g.bones[i].name;
        if (!name.endsWith("_upper") && !name.endsWith("_lower")) {
            Matcher p = PILLAR.matcher(name);
            if (!p.matches()) {
                return null;
            }
            String id = p.group(1);
            int contact = g.bone("contact_" + id);
            if (contact < 0) {
                problems.add("leg " + id + " has no contact_" + id);
            } else if (!g.descendsFrom(contact, i)) {
                problems.add("contact_" + id + " is not inside leg_" + id);
            } else {
                return withReach(g, new Leg(id, i, -1, contact, -1, -1), problems);
            }
            return null;
        }
        Matcher m = UPPER.matcher(name);
        if (!m.matches()) {
            return null;
        }
        String id = m.group(1);
        int lower = g.bone("leg_" + id + "_lower");
        int contact = g.bone("contact_" + id);
        if (lower < 0 || contact < 0) {
            problems.add("leg " + id + " has no " + (lower < 0 ? "leg_" + id + "_lower" : "contact_" + id));
        } else if (!g.descendsFrom(lower, i)) {
            problems.add("leg_" + id + "_lower is not inside leg_" + id + "_upper");
        } else if (!g.descendsFrom(contact, lower)) {
            problems.add("contact_" + id + " is not inside leg_" + id + "_lower");
        } else {
            return withReach(g, new Leg(id, i, lower, contact, -1, -1), problems);
        }
        return null;
    }

    // contact_ and reach_ bones that belong to no leg.
    private static void checkStrays(RigGeometry g, List<Leg> legs, List<String> problems) {
        for (int i = 0; i < g.bones.length; i++) {
            String name = g.bones[i].name;
            if (name.startsWith("contact_") && !contactOfAny(legs, i)) {
                problems.add(name + " belongs to no leg");
            }
            if (name.startsWith("reach_") && !reachOfAny(legs, name)) {
                problems.add(name + " belongs to no leg (reach_<id>_up / reach_<id>_down)");
            }
        }
    }

    // The bones the ground lifts: root if there is one, else every top-level bone.
    private static int[] bodyBones(RigGeometry g) {
        assert g != null : "body bones of no geometry";
        int root = g.bone("root");
        if (root >= 0) {
            return new int[] {root};
        }
        it.unimi.dsi.fastutil.ints.IntArrayList top = new it.unimi.dsi.fastutil.ints.IntArrayList();
        for (int i = 0; i < g.bones.length; i++) {
            if (g.bones[i].parent < 0) {
                top.add(i);
            }
        }
        return top.toIntArray();
    }

    private static boolean descendsFromAny(RigGeometry g, int bone, it.unimi.dsi.fastutil.ints.IntArrayList ancestors) {
        for (int i = 0; i < ancestors.size(); i++) {
            if (g.descendsFrom(bone, ancestors.getInt(i))) {
                return true;
            }
        }
        return false;
    }

    private static boolean contactOfAny(List<Leg> legs, int bone) {
        for (Leg l : legs) {
            if (l.contact == bone) {
                return true;
            }
        }
        return false;
    }

    private static boolean reachOfAny(List<Leg> legs, String name) {
        for (Leg l : legs) {
            if (name.equals("reach_" + l.id + "_up") || name.equals("reach_" + l.id + "_down")) {
                return true;
            }
        }
        return false;
    }
}
