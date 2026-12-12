// Waterline-map sampling shared by fog_plane.fsh and fog_vapor.fsh, after the includer declares Sampler0,
// WaterlineOrigin, WaterlineSize, WaterlineMaxDist, FoamPixelsPerBlock and FoamWidth. Shared so the vapour
// thins exactly where the surface's foam ring is.

// Two foam rings combined by max; a ring's strength scales both its width and intensity, so a plant (0.5) is
// half a solid's.
const float FOGGED_SOLID_STRENGTH = 1.0;
const float FOGGED_PLANT_STRENGTH = 0.5;

// Where the map's answer starts fading out, as a share of its half-width, measured from the camera
// outwards; it reaches zero at the inscribed radius less a block. == WaterlineMap.FOAM_FADE_START /
// FOAM_FADE_MARGIN, which fade the baked foam over the same circle.
const float FOGGED_FOAM_FADE_START = 0.60;
const float FOGGED_FOAM_FADE_MARGIN = 1.0;

// How far into the map this point is, 1 inside and 0 at the map's inscribed circle less a block, so the map
// adds nothing where the square's rim (the pack path's seam) can be sampled.
float fogged_mapReach(float radius, float halfSize) {
    float fadeTo = max(1.0, halfSize - FOGGED_FOAM_FADE_MARGIN);
    float fadeFrom = min(FOGGED_FOAM_FADE_START * halfSize, fadeTo - 1.0);
    return 1.0 - smoothstep(fadeFrom, fadeTo, radius);
}

// World position snapped to the foam pixel grid, so everything drawn on the surface pixelates on the
// same lattice and lines up with the blocks: the foam ring, the surface spots, and the vapour's
// thinning. Anything reading the map or drawing over it should snap through here.
vec2 fogged_pixelSnap(vec2 worldXZ) {
    return floor(worldXZ * FoamPixelsPerBlock) / FoamPixelsPerBlock;
}

// Raw map sample: R the distance to a solid or entity crossing the surface, G to a plant, B to a solid just
// near it; eased to "nothing near" off the map. B is apart from R so the plane dissolves only round what
// stands through it; sampled at texel centres so NEAREST doesn't shift the ring.
vec3 fogged_waterline(vec2 worldXZ) {
    vec2 pworld = fogged_pixelSnap(worldXZ);
    vec2 luv = (pworld - WaterlineOrigin) / WaterlineSize + 0.5 / (WaterlineSize * FoamPixelsPerBlock);
    if (luv.x < 0.0 || luv.x > 1.0 || luv.y < 0.0 || luv.y > 1.0) {
        return vec3(1.0);
    }
    float halfSize = WaterlineSize * 0.5;
    float reach = fogged_mapReach(length(pworld - (WaterlineOrigin + halfSize)), halfSize);
    return mix(vec3(1.0), texture(Sampler0, luv).rgb, reach);
}

// How far out of the nearest Sable ship's footprint on the surface this is (the map's A channel): 0 on
// its hull or over the hole its rooms hold open, 1 at the end of the band its vapour clears across --
// wider for a bigger ship (WaterlineMap.shipBand) -- or further, or off the map.
float fogged_shipClear(vec2 worldXZ) {
    vec2 pworld = fogged_pixelSnap(worldXZ);
    vec2 luv = (pworld - WaterlineOrigin) / WaterlineSize + 0.5 / (WaterlineSize * FoamPixelsPerBlock);
    if (luv.x < 0.0 || luv.x > 1.0 || luv.y < 0.0 || luv.y > 1.0) {
        return 1.0;
    }
    float halfSize = WaterlineSize * 0.5;
    float reach = fogged_mapReach(length(pworld - (WaterlineOrigin + halfSize)), halfSize);
    return mix(1.0, texture(Sampler0, luv).a, reach);
}

// How strongly foam rings this spot, 0 well clear of anything to 1 hard against it.
float fogged_foamEdge(vec3 wl) {
    if (FoamWidth <= 0.0) {
        return 0.0;
    }
    float solid = min(wl.r, wl.b); // a crossing or something merely near it, whichever is closer
    float solidEdge = FOGGED_SOLID_STRENGTH
            * (1.0 - clamp(solid * WaterlineMaxDist / (FoamWidth * FOGGED_SOLID_STRENGTH), 0.0, 1.0));
    float plantEdge = FOGGED_PLANT_STRENGTH
            * (1.0 - clamp(wl.g * WaterlineMaxDist / (FoamWidth * FOGGED_PLANT_STRENGTH), 0.0, 1.0));
    return max(solidEdge, plantEdge);
}

// The foam ring's edge wavers along the surface on its pixel grid, as a wake's does; the dissolve keeps the
// true distance.
const float FOGGED_FOAM_WAVE = 0.35; // blocks the ring's edge moves in and out

vec3 fogged_foamWave(vec3 wl, vec2 p, float time) {
    vec2 q = (floor(p * FoamPixelsPerBlock) + 0.5) / FoamPixelsPerBlock;
    float w = sin(dot(q, vec2(1.7, 0.9)) + time * 1.3) * 0.45
            + sin(dot(q, vec2(-0.8, 2.3)) - time * 1.9) * 0.35
            + sin(dot(q, vec2(3.1, -1.4)) + time * 2.7) * 0.20;
    float shift = w * FOGGED_FOAM_WAVE / WaterlineMaxDist;
    return vec3(max(wl.r + shift, 0.0), wl.g, max(wl.b + shift, 0.0));
}

// How close this point is to something crossing the surface (1 at it), solids and entities only, gating the
// soft occlusion so what lies under the surface doesn't ghost through. Plants are left out, as their
// dissolves speckled the plane.
float fogged_nearCrossing(vec3 wl) {
    float d = wl.r * WaterlineMaxDist;
    return 1.0 - smoothstep(0.75, 2.0, d);
}
