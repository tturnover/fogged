#version 150

// The murk as a screen-space pass over the finished frame (see MurkComposite): every pixel is fogged
// by how much of the line of sight to it runs through the murk, which is the half-space on the
// fogged side of the boundary. Reading the scene depth back is what lets this see the murk from
// OUTSIDE it: the fog uniforms only ever describe the camera's own surroundings, so nothing they
// drive can fog the world glimpsed down through a hole in the surface -- which used to show clear
// to the sea floor.
//
// Under an Iris shader pack this pass is also the whole of the murk fog: a pack computes its own
// fog and never reads the vanilla uniforms the murk takes over (FogModifier).
//
// Sampler0 is a copy of the main render target's depth with the whole frame in it (SceneDepth.SCENE,
// retaken at the end) -- under Iris that is also the pack's depthtex0, so it holds everything the
// pack drew, hand included. Sampler1 is the copy from before the plane and the water (SceneDepth.OPAQUE),
// under a pack only: from inside the murk the world behind a pixel of water is fogged by its own
// distance, as the vanilla fog fogs it fragment by fragment before the water blends over it, where a
// pack fogs it its own way. Copies, because main is what this pass draws into. Named Sampler0/1 for
// the reason depth_copy.fsh gives.
uniform sampler2D Sampler0;
uniform sampler2D Sampler1;
uniform sampler2D Sampler2; // the columns a sealed room's air runs up through the surface in (RoomColumns)
uniform vec3 ColumnInfo;    // their corner, camera-relative, and edge (0 when none)
uniform sampler2D Sampler10; // the wells' floors, a block column to a texel (ClearWells)
uniform vec4 WellInfo;       // its corner (camera-relative), edge (0: none), and the Y a floor of 0 stands for
uniform float WellTop;       // the murk's top layer's top, in the same Y frame
uniform float ColumnTop;    // camera-relative height of the top of the murk's top layer of blocks
uniform sampler2D Sampler6; // where sealed rooms on Sable ships hold air (ShipRooms)
uniform int ShipCount;      // how many of them, up to 4
uniform float ShipMats[64]; // a matrix each, into its square of Sampler6 (see fogged_ships.glsl)
uniform float OpaqueValid;  // 0 when there is no pre-water copy from this frame: measure to Sampler0

uniform mat4 InvProjMat;    // inverse of the world projection, to unproject depth into view space
uniform mat4 InvViewMat;    // inverse of the camera view, to turn that into camera-relative world space
uniform vec3 MurkColor;     // the plane colour, as FogModifier sets the fog colour
uniform vec2 MurkRange;     // fog start / end in blocks of murk crossed (FogModifier: 0.25 * fogDistance, fogDistance)
uniform float PlaneY;       // camera-relative height of the boundary surface
uniform float MurkSide;     // +1: the murk lies below PlaneY, -1: above it (flipFog)
// The camera is in the murk. Then everything fogs by plain distance, as the fog uniforms do it, and
// the surface itself by the tighter PlaneFogEnd: on the murk side the core path fogs the plane from
// 0 to 0.15 * fogDistance (FogPlaneRenderer) so the ceiling reads as murk within a few blocks, and
// the pack path cannot fog its own draw, so every pixel that unprojects onto the surface gets it here.
uniform float CameraInside;
uniform float PlaneFogEnd;
uniform float FogInside;    // 0 when something else fogs the inside (the vanilla fog uniforms): only dim
uniform float Darkness;     // the surface's shadow: how much darker the world is under it (Config.murkDarkness)
const float DARKNESS_RAMP_BLOCKS = 3.0; // the shadow reaches full this deep under the surface
// From the clear side the murk is only ever seen down through the surface, so it ends where the
// surface starts to fade (FogPlaneRenderer's PlaneFadeStart/End), judged at the point where the line
// of sight enters the murk. The plane's rim fade exists to hand over to the horizon, and what it
// reveals there has to be the horizon: fogging it turned the whole fade zone into a dark band.
uniform vec2 PlaneFade;

// The volumetric murk (volumetricMurk, no shader pack): the line of sight is marched through the murk,
// and the clear air in it -- sealed rooms, on ships too, and breathing spheres -- is left out of it.
uniform float Volume;       // 1: march (the rest of these only matter then)
uniform int MarchSteps;     // the most steps a line of sight takes
uniform float LightDepth;   // blocks under the surface the murk's light is dimmed all the way, by Darkness
uniform sampler2D Sampler3; // sealed rooms' air in the world about the camera, a bit a block (MurkAirMask)
uniform vec4 AirInfo;       // its corner, camera-relative, and edge (0 when it holds none)
uniform sampler2D Sampler7; // the same for the rooms on ships, in each ship's square (ShipRooms)
uniform int SphereCount;    // the nearest breathing spheres, up to 16 (the rest: FarAir)
uniform float Spheres[64];  // centre (camera-relative) and radius of each
uniform vec3 WorldTexel;    // the camera's place within its block, to keep a dither on the world's grid
uniform vec3 AirBoxMin;     // the box the world's rooms' air lies in, camera-relative (empty: min > max)
uniform vec3 AirBoxMax;
uniform sampler2D Sampler11; // the coarser clear air (FarAir)
uniform float FarAir[12];   // its three boxes: corner (camera-relative), and 1 when it holds any air
uniform vec3 FarBoxMin;     // the box all of it lies in, camera-relative (empty: min > max)
uniform vec3 FarBoxMax;
uniform vec3 WellBoxMin;    // the box all the wells lie in, camera-relative (empty: min > max)
uniform vec3 WellBoxMax;
uniform float ShipBoxes[24]; // the same for each ship room, in the world: min xyz, max xyz
uniform float ShipPeel;      // 1: the ship rooms' air is in Sampler8 and Sampler9 (ShipPeel), not ShipCount's lookup
uniform sampler2D Sampler8;  // per pixel, the depth its line of sight goes into a ship room's air
uniform sampler2D Sampler9;  // and where it comes out
uniform float PeelDebug;     // 1: show those two instead (Config.DebugView.SHIP_PEEL)
// That stretch of this pixel's line of sight, in blocks from the camera (fogged_air.glsl); none: in > out.
float peelIn = 1.0e9;
float peelOut = -1.0e9;
uniform int PocketCount;     // air pockets whose line runs through a layer of the air mask, up to 16
uniform float Pockets[80];   // each: its line, camera-relative, and that layer's footprint: min xz, max xz

out vec4 fragColor;

#moj_import <fogged:fogged_columns.glsl>
#moj_import <fogged:fogged_ships.glsl>
#moj_import <fogged:fogged_dither.glsl>
#moj_import <fogged:fogged_shipcells.glsl>
#moj_import <fogged:fogged_air.glsl>

const float WATER_SEE_THROUGH = 0.8; // the share of the murk behind water that shows through it: a pack's water is mostly refraction, so most of it

// Camera-relative world position of the pixel at this depth. Sky and anything undrawn sit at depth
// 1, which unprojects to infinity: take the direction from a point half-way in instead and push it
// out past any fog range.
vec3 unprojectAt(vec2 uv, float depth) {
    vec4 view = InvProjMat * vec4(vec3(uv, depth) * 2.0 - 1.0, 1.0);
    return (InvViewMat * vec4(view.xyz / view.w, 1.0)).xyz;
}

vec3 unproject(float depth) {
    vec2 uv = gl_FragCoord.xy / vec2(textureSize(Sampler0, 0));
    if (depth < 1.0) {
        return unprojectAt(uv, depth);
    }
    // The pixel's line of sight from two points along it, not from the camera to one: the view bobbing
    // as one walks shifts the eye a tenth of a block off the camera, which against a point a few
    // hundredths of a block out swung the direction by tens of degrees, every frame of a stride.
    vec3 near = unprojectAt(uv, 0.0);
    vec3 far = unprojectAt(uv, 0.9);
    return near + normalize(far - near) * 1.0e5;
}

// This pixel's stretch of line of sight through a ship room's air into peelIn and peelOut, from the
// depths ShipPeel drew; false when it runs through none.
bool loadPeel() {
    if (ShipPeel < 0.5) {
        return false;
    }
    vec2 uv = gl_FragCoord.xy / vec2(textureSize(Sampler0, 0));
    float dIn = texture(Sampler8, uv).r;
    float dOut = texture(Sampler9, uv).r;
    if (dOut >= 1.0 || dIn >= dOut) {
        return false;
    }
    peelIn = dIn <= 0.0 ? 0.0 : length(unprojectAt(uv, dIn));
    peelOut = length(unprojectAt(uv, dOut));
    return true;
}

// Whether this pixel is the murk surface itself rather than something else that happens to reach its
// height. Matching the height alone is not enough: the surface sits at a fractional Y, so no block's
// TOP shares it -- but a block's SIDE runs through every height between its own, so the sides of
// everything the boundary cuts through had a row of pixels passing the test, and got painted with the
// surface's fog: a murk-coloured line drawn across every column where it meets the plane.
//
// The pre-plane depth copy settles it as a fact rather than a guess. Sampler1 is the frame as it stood
// BEFORE the plane was drawn (SceneDepth.OPAQUE), so a pixel is the plane exactly when the finished
// frame is nearer than that copy: the column's side face sits at the same depth in both and is not the
// plane, while the plane is in front of whatever the copy holds. The height band stays, and is what
// keeps the water -- also drawn after the copy -- from being taken for the surface.
//
// An earlier version asked instead whether the surface under the pixel was flat, by comparing the
// screen-space gradients of rel.y and rel.xz. That drew a shape of its own: |dFdx| + |dFdy| summed
// over x and z is an L1 norm, and its level set is a square turned 45 degrees -- with rel.y rebuilt
// from quantised depth, the gradient grows with distance until the test flips, and it flipped at a
// different distance along the world axes than along the diagonals. The result was a diamond edge
// standing around the camera. Derivatives of a value read back from a depth buffer -- one the plane
// itself dithers into -- have no bound worth relying on here.
bool onPlaneSurface(vec3 rel, float dist, float depth, float behind) {
    return depth < 1.0
        && abs(rel.y - PlaneY) < 0.05 + dist * 0.004
        && (OpaqueValid < 0.5 || behind > depth);
}

// How much of the murk's fog lies over a pixel with m blocks of murk crossed on the way to it: the same
// curve as the fog uniforms draw it inside the murk (FogModifier), so with no air in the way the volume
// comes out exactly the distance fog it replaces.
float murkFog(float m) {
    return smoothstep(MurkRange.x, MurkRange.y, m);
}

// How lit the murk is at p: the light comes down from the surface and dies in the murk, so the murk
// itself darkens with depth -- and so does whatever is seen through it, while what stands in clear air
// keeps its own light.
float murkLight(vec3 p) {
    float under = MurkSide * (PlaneY - p.y);
    return mix(1.0, 1.0 - Darkness, smoothstep(0.0, LightDepth, under));
}

// Where a line of sight from the camera along dir is in the box mn..mx: distances in and out (in > out
// when it misses).
vec2 rayBox(vec3 dir, vec3 mn, vec3 mx) {
    // Kept off zero, so an axis the line runs square to gives an endless slab rather than a NaN.
    vec3 safe = mix(dir, vec3(1.0e-6), vec3(lessThan(abs(dir), vec3(1.0e-6))));
    vec3 inv = 1.0 / safe;
    vec3 t0 = mn * inv;
    vec3 t1 = mx * inv;
    vec3 lo = min(t0, t1);
    vec3 hi = max(t0, t1);
    return vec2(max(max(lo.x, lo.y), lo.z), min(min(hi.x, hi.y), hi.z));
}

// The running sums of a line of sight through the murk: blocks of murk crossed (m), the fog so far (f),
// and its light (lit, weighted by each step's share of f).
struct Murk {
    float m;
    float f;
    float lit;
};

// From s0 to s1 along dir all of it murk, with no air in it: a few samples are plenty, as only its light
// changes along it, and that slowly. Only as far as the fog still deepens, which also keeps a line of
// sight to the sky from being lit as from thousands of blocks down.
Murk solidMurk(Murk k, vec3 dir, float s0, float s1) {
    s1 = min(s1, s0 + max(MurkRange.y - k.m, 0.0));
    float len = (s1 - s0) / 4.0;
    for (int i = 0; i < 4; i++) {
        if (len <= 0.0 || k.f >= 1.0) {
            break;
        }
        k.m += len;
        float fn = murkFog(k.m);
        k.lit += (fn - k.f) * murkLight(dir * (s0 + len * (float(i) + 0.5)));
        k.f = fn;
    }
    return k;
}

// The volumetric murk over this pixel: its colour, and how much of it there is (alpha). The stretch of
// the line of sight on the murk's side of the surface is taken front to back, each bit of murk adding
// its share of the fog in its own light. Where it runs through clear air -- the boxes the rooms, ships
// and spheres lie in -- it is marched, half a block at a time to begin with, and a step in air adds
// nothing; the rest is all murk and is summed in a few samples.
//
// The surface itself is taken like anything else, with no test for which pixels are it: seen from the
// clear side the line of sight to it never reaches the murk, and from inside it is fogged by the murk
// in front of it. A test by height, as onPlaneSurface makes, comes apart far off, where the depth
// buffer no longer holds the surface's height to within its tolerance -- and the view bobbing as one
// walks tipped whole rows of the far surface in and out of it every frame, flashing them bright.
vec4 marchMurk(vec3 rel, float dist, float depth, float behind) {
    float h0 = MurkSide * (0.0 - PlaneY);
    float h1 = MurkSide * (rel.y - PlaneY);
    // The depth buffer's error lies along the line of sight, growing with distance; how much of it shows
    // as height is that times how steeply the line runs (rel.y / dist), so the tolerance is in height
    // 0.05 + dist * 0.004 * |rel.y| / dist. Taken whole as height, it grew to a block and more far off,
    // and something truly under the surface there, seen from above, came through with no murk at all.
    if (h0 >= 0.0 && h1 > -(0.05 + abs(rel.y) * 0.004)) {
        // From the clear side, what the depth buffer puts within its own error of the surface is the
        // surface: the far end of the plane must not pick up a sliver of murk it is not under.
        return vec4(0.0);
    }
    float ta;
    float tb;
    if (h0 < 0.0 && h1 < 0.0) {
        ta = 0.0;
        tb = 1.0;
    } else if (h0 < 0.0) {
        ta = 0.0;
        tb = h0 / (h0 - h1);
    } else if (h1 < 0.0) {
        ta = h0 / (h0 - h1);
        tb = 1.0;
    } else {
        return vec4(0.0); // all of it on the clear side
    }
    vec3 dir = rel / max(dist, 1.0e-4);
    float a = ta * dist;
    float b = tb * dist;

    // Where along it there may be air at all.
    float ea = 1.0e9;
    float eb = -1.0e9;
    if (AirInfo.w > 0.0) {
        vec2 r = rayBox(dir, AirBoxMin, AirBoxMax);
        if (r.x < r.y) {
            ea = min(ea, r.x);
            eb = max(eb, r.y);
        }
    }
    for (int i = 0; i < 4; i++) {
        if (i >= ShipCount) {
            break;
        }
        vec2 r = rayBox(dir, vec3(ShipBoxes[i * 6], ShipBoxes[i * 6 + 1], ShipBoxes[i * 6 + 2]),
                vec3(ShipBoxes[i * 6 + 3], ShipBoxes[i * 6 + 4], ShipBoxes[i * 6 + 5]));
        if (r.x < r.y) {
            ea = min(ea, r.x);
            eb = max(eb, r.y);
        }
    }
    {
        vec2 r = rayBox(dir, FarBoxMin, FarBoxMax);
        if (r.x < r.y) {
            ea = min(ea, r.x);
            eb = max(eb, r.y);
        }
    }
    {
        vec2 r = rayBox(dir, WellBoxMin, WellBoxMax);
        if (r.x < r.y) {
            ea = min(ea, r.x);
            eb = max(eb, r.y);
        }
    }
    if (loadPeel()) {
        ea = min(ea, peelIn);
        eb = max(eb, peelOut);
    }
    for (int i = 0; i < 16; i++) {
        if (i >= SphereCount) {
            break;
        }
        vec3 c = vec3(Spheres[i * 4], Spheres[i * 4 + 1], Spheres[i * 4 + 2]);
        float rad = Spheres[i * 4 + 3];
        vec2 r = rayBox(dir, c - vec3(rad), c + vec3(rad));
        if (r.x < r.y) {
            ea = min(ea, r.x);
            eb = max(eb, r.y);
        }
    }
    ea = max(ea, a);
    eb = min(eb, b);

    Murk k = Murk(0.0, 0.0, 0.0);
    if (ea >= eb) {
        k = solidMurk(k, dir, a, b);
    } else {
        k = solidMurk(k, dir, a, ea);
        float jitter = fogged_bayer(gl_FragCoord.xy, 1.0);
        float s = ea;
        for (int i = 0; i < 256; i++) {
            if (i >= MarchSteps || s >= eb || k.f >= 1.0) {
                break;
            }
            float ds = min(max(0.5, (s - ea) * 0.06), eb - s);
            vec3 p = dir * (s + ds * jitter);
            if (!fogged_air(p)) {
                k.m += ds;
                float fn = murkFog(k.m);
                k.lit += (fn - k.f) * murkLight(p);
                k.f = fn;
            }
            s += ds;
        }
        k = solidMurk(k, dir, s, b); // the rest: past the air, or past where the steps ran out
    }
    float f = k.f;
    float lit = k.lit;
    // Water in front of something: the world behind it is in the murk too, and shows through it.
    if (OpaqueValid > 0.5 && behind > depth && h1 < 0.0) {
        float beyond = max(length(unproject(behind)) - dist, 0.0);
        float more = (1.0 - f) * WATER_SEE_THROUGH * murkFog(k.m + beyond) * smoothstep(0.06, 0.14, dist);
        lit += more * murkLight(rel);
        f += more;
    }
    // From the clear side, the murk ends where the surface starts to fade (see PlaneFade).
    if (CameraInside < 0.5) {
        vec3 entry = dir * a;
        float rim = 1.0 - smoothstep(PlaneFade.x * 0.9, PlaneFade.x, max(length(entry.xz), abs(entry.y)));
        lit *= rim;
        f *= rim;
    }
    if (f <= 0.0) {
        return vec4(0.0);
    }
    return vec4(MurkColor * (lit / f), f);
}

void main() {
    if (PeelDebug > 0.5) {
        vec2 uv = gl_FragCoord.xy / vec2(textureSize(Sampler0, 0));
        float dIn = ShipPeel > 0.5 ? texture(Sampler8, uv).r : 1.0;
        float dOut = ShipPeel > 0.5 ? texture(Sampler9, uv).r : 1.0;
        fragColor = vec4(dIn < 1.0 ? 1.0 : 0.0, dOut < 1.0 ? 1.0 : 0.0, dIn < dOut && dOut < 1.0 ? 1.0 : 0.0, 0.6);
        return;
    }
    float depth = texelFetch(Sampler0, ivec2(gl_FragCoord.xy), 0).r;
    vec3 rel = unproject(depth);
    float dist = length(rel);
    // The frame before the plane and the water, where there is one this frame (see SceneDepth.OPAQUE).
    float behind = OpaqueValid > 0.5 ? texelFetch(Sampler1, ivec2(gl_FragCoord.xy), 0).r : depth;
    bool onPlane = onPlaneSurface(rel, dist, depth, behind);

    if (Volume > 0.5) {
        vec4 v = marchMurk(rel, dist, depth, behind);
        if (v.a <= 0.0) {
            discard;
        }
        fragColor = v;
        return;
    }

    float fog;
    if (CameraInside > 0.5 && FogInside < 0.5) {
        fog = 0.0; // fogged already; the dim below is all this pass adds
    } else if (CameraInside > 0.5) {
        // From within, the murk is the camera's whole world: plain distance.
        fog = smoothstep(MurkRange.x, MurkRange.y, dist);
        // Water in front of something (Sampler1 sees further than Sampler0) also carries the murk of
        // what is behind it, the way it does without a pack, where the world behind is fogged fragment
        // by fragment and the water blends over that: only the share of the water that is see-through
        // takes it, so the surface keeps its own colour instead of vanishing into flat murk. Not the
        // hand, though, which is drawn after that copy too: Iris draws it with its depth squeezed
        // right up against the camera, so it is told apart by distance alone -- eased in over a
        // sliver, since a hard cut showed as a disc on water the camera was nearly touching.
        if (OpaqueValid > 0.5) {
            if (behind > depth) {
                float fogBehind = smoothstep(MurkRange.x, MurkRange.y, length(unproject(behind)));
                fog += (1.0 - fog) * WATER_SEE_THROUGH * fogBehind * smoothstep(0.06, 0.14, dist);
            }
        }
        // The surface's own tighter fog (see PlaneFogEnd), on the surface only (see onPlaneSurface).
        if (PlaneFogEnd > 0.0 && onPlane) {
            fog = max(fog, smoothstep(0.0, PlaneFogEnd, dist));
        }
    } else if (onPlane) {
        fog = 0.0; // the surface itself, seen from the clear side: the murk is behind it, not in front
    } else {
        // Signed height of the camera and of the point over the boundary, negative on the murk side.
        float c0 = MurkSide * (0.0 - PlaneY);
        float c1 = MurkSide * (rel.y - PlaneY);
        if (c1 >= 0.0) {
            fog = 0.0; // both ends on the clear side
        } else {
            float t = c0 / (c0 - c1); // where the line of sight enters the murk
            // Through a column a sealed room's air runs up in, the murk only starts under that air: a
            // shaft pumped clear is seen clear down to its air line. The line of sight is taken to stay
            // in that column, as it does looking down a shaft.
            float air = MurkSide > 0.0 ? fogged_columnDepth((rel * t).xz) : 0.0;
            if (air > 0.0) {
                float floorY = ColumnTop - air;
                float d1 = rel.y - floorY;
                t = d1 >= 0.0 ? 1.0 : (0.0 - floorY) / (0.0 - floorY - d1);
            }
            // Down into a ship's room, pumped clear through the surface: taken as clear all the way, the
            // ship's own walls being what bounds it.
            if (MurkSide > 0.0 && (fogged_inShipAir(rel * t) || loadPeel() && t * dist > peelIn && t * dist < peelOut)) {
                t = 1.0;
            }
            float inMurk = (1.0 - t) * dist;
            // The rim fade scales the fog, not the path: past the rim the path under the surface is
            // hundreds of blocks, and half of that is still all the fog there is.
            vec3 entry = rel * t;
            float rim = 1.0 - smoothstep(PlaneFade.x * 0.9, PlaneFade.x, max(length(entry.xz), abs(entry.y)));
            fog = smoothstep(MurkRange.x, MurkRange.y, inMurk) * rim;
        }
    }
    // The surface's shadow: a pixel is dimmed by how deep under the surface it lies, so what the
    // murk covers is darker than what stands in the open, from either side alike, and the light
    // never jumps as the camera crosses. Not the sky, which is under nothing.
    float dim = 0.0;
    if (depth < 1.0) {
        dim = Darkness * smoothstep(0.0, DARKNESS_RAMP_BLOCKS, MurkSide * (PlaneY - rel.y));
        // Fade the shadow out with whatever fog has already taken the pixel. A shadow falls on the
        // world; once the fog has closed over a pixel there is no world left on it to shade, only
        // murk -- and murk casts none on itself.
        //
        // This matters where the pass adds no fog of its own because the vanilla fog uniforms are
        // doing it (inside the murk, no shader pack): there fog is 0 here, so nothing else scaled the
        // dim, and the far terrain -- already fogged to exactly the background colour, invisible --
        // came back darkened by it. Against the cleared sky behind, which is at depth 1 and takes no
        // dim at all, that drew the terrain's outline as a darker band: a silhouette along the horizon
        // where there is meant to be nothing but flat murk.
        //
        // The vanilla fog's own curve, reproduced: it is smoothstep(start, end, distance) over the
        // same MurkRange, and since FogModifier pins the shape to SPHERE its distance is length(rel),
        // which is dist. So this cancels the dim exactly where the fog reaches full.
        float already = (CameraInside > 0.5 && FogInside < 0.5)
            ? smoothstep(MurkRange.x, MurkRange.y, dist)
            : fog;
        dim *= 1.0 - already;
    }
    // One alpha blend does both the dim and the fog: the frame is to become
    // frame * (1 - dim) * (1 - fog) + murk * fog, and src * a + dst * (1 - a) is exactly that with
    // a = 1 - (1 - dim) * (1 - fog) and src = murk * fog / a (a >= fog, so src <= murk).
    float a = 1.0 - (1.0 - dim) * (1.0 - fog);
    if (a <= 0.0) {
        discard;
    }
    fragColor = vec4(MurkColor * (fog / a), a);
}
