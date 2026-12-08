#version 150

#moj_import <fog.glsl>

// Cold-vapour ("liquid nitrogen") layer drawn on top of the separation plane. Geometry (undulating
// mist sheets that rise/fall over the plane + distant splash wisps) comes from FogVapor; this shader
// carves a drifting, PIXELATED wispy mask out of each quad and dissolves it into the world fog so it
// matches the blocky look of the plane and never shows a hard rim.

uniform sampler2D Sampler0;     // waterline map, for thinning the mist where the foam is strong
uniform sampler2D Sampler1;     // the baked noise fields (NoiseField); see fogged_field_sample.glsl
uniform sampler2D Sampler10; // the murk's top per block column (MurkColumns, fogged_columns.glsl)
uniform vec4 ColumnInfo;     // its corner and edge (0: nothing cut) in this shader's XZ frame, and the murk top layer's top in its Y frame
uniform vec3 WorldOffset;  // the camera, less the noise anchor in X and Z (FogVapor)
uniform vec2 SheetLift;      // a sheet's lift off its surface: x + its threshold * y (FogVapor)
uniform sampler2D Sampler6; // where sealed rooms on Sable ships hold air (ShipRooms)
uniform sampler2D Sampler7; // every block of the ship rooms' air (ShipRooms, fogged_shipcells.glsl)
uniform float SurfaceRelY;  // camera-relative height of the murk's surface
uniform float ShipPeel;     // 1: the ship rooms' air is in Sampler8 and Sampler9 instead (ShipPeel)
uniform sampler2D Sampler8; // per pixel, the depth its line of sight goes into a ship room's air
uniform sampler2D Sampler9; // and where it comes out
uniform int ShipCount;      // how many of them, up to 4
uniform float ShipMats[64]; // a matrix each, into its square of Sampler6 (see fogged_ships.glsl)
uniform sampler2D Sampler3;     // scene depth snapshot (taken just before the plane) for the soft edge
uniform vec2 NoiseOrigin;       // anchor-relative world XZ of the noise texture's corner
uniform float NoiseCells;       // its edge length in texels
uniform float NoiseCellsPerBlock;
uniform float NoiseValid;       // 0 when there is no baked texture this frame
uniform float NoiseTime;        // the boil clock it was baked at

uniform vec4 ColorModulator;
uniform vec3 VaporColor;        // overall vapour tint, shared by every sheet (see the note on vertexColor below)
uniform float FogStart;
uniform float FogEnd;
uniform int FogShape;
uniform float WispScale;        // world-space frequency of the wisp/terrace noise
uniform float PixelsPerBlock;   // snap the noise to this grid (matches the plane's foam pixels)
uniform vec2 WaterlineOrigin;   // world XZ of the waterline map's corner
uniform float WaterlineSize;    // map edge length in blocks
uniform float WaterlineMaxDist; // distance (blocks) the map's stored value of 1.0 represents
uniform float FoamPixelsPerBlock; // the map's cells-per-block resolution (Config.waterlineCellsPerBlock)
uniform float FoamWidth;        // same foam band the surface draws, so the two line up
uniform float PlaneFadeStart;   // distance at which the vapour starts fading with the horizon
uniform float PlaneFadeEnd;     // distance at which it is fully gone
uniform mat4 ProjMat;           // reused to linearise depth for the soft-occlusion fade
uniform vec2 ScreenSize;        // framebuffer size in pixels, to map gl_FragCoord into the depth sampler
uniform float DepthValid;       // 0 if the scene-depth snapshot is unavailable/disabled this frame (see SceneDepth)
// Distant Horizons. LodActive means the mist is measured by plain distance, which is where LODs begin.
// FarFadeIn is set on the far pass only: the distances over which that copy of the mist fades in.
uniform float LodActive;
uniform vec2 FarFadeIn;

in vec4 vertexColor;
in vec2 worldXZ;
in vec3 relPos;

out vec4 fragColor;

const float WISP_STEPS = 4.0; // alpha quantised into this many chunky bands

// Soft occlusion (fogged_softOcclusion, shared with fog_plane.fsh -- see fogged_occlusion.glsl); needs
// Sampler3/ScreenSize/ProjMat/DepthValid, all declared above. The snapshot omits the plane, so the
// vapour never fades against the surface it rides on.
#moj_import <fogged:fogged_occlusion.glsl>

// --- world-space 3D value-noise fbm (fogged_fbm3 etc., shared with fog_plane.fsh -- see
// fogged_noise.glsl). TILEABLE: the spatial lattice (xy) wraps at a world period equal to the
// renderer's NOISE_ANCHOR, so the field is identical across the anchor tile flip -> no seam at any
// distance. z is time (unwrapped); no octave rotation (a rotated lattice would not tile). ---
const float NOISE_PERIOD_BLOCKS = 4096.0; // MUST equal FogPlaneRenderer.NOISE_ANCHOR for a seamless wrap -- see Config.java's mirrored-constants comment
#moj_import <fogged:fogged_noise.glsl>
#moj_import <fogged:fogged_field.glsl>
#moj_import <fogged:fogged_field_sample.glsl>

// Waterline map sampling, shared with fog_plane.fsh (see fogged_foam.glsl).
#moj_import <fogged:fogged_foam.glsl>

// Room air up through the surface (see fogged_columns.glsl): no mist over a pumped-out shaft.
#define FOGGED_HOLE_RING
#moj_import <fogged:fogged_columns.glsl>
#moj_import <fogged:fogged_ships.glsl>
#moj_import <fogged:fogged_shipcells.glsl>


// How much of the mist the foam takes away where it is at full strength. Not all of it: the two are
// the same surface seen two ways, and a hard hole in the mist around every block reads worse than a
// thinning does.
const float FOAM_THINNING = 0.85;

// Whether this fragment lies in a ship room's air, as the plane asks it (fog_plane.fsh): between where
// the line of sight goes into the air and where it comes out. Exact to the hull, at any tilt.
bool inShipPeel() {
    if (ShipPeel < 0.5) {
        return false;
    }
    vec2 uv = gl_FragCoord.xy / ScreenSize;
    return gl_FragCoord.z > texture(Sampler8, uv).r && gl_FragCoord.z < texture(Sampler9, uv).r;
}

in vec2 blockUV;
uniform float DitherPixelSize; // screen pixels per dither cell (Config.ditherPixelSize), as the plane's
#moj_import <fogged:fogged_dither.glsl>
#moj_import <fogged:fogged_flow.glsl>

// A room sheet thinning to the walls of its room, as fog_plane.fsh's localEdgeDist rings a room's
// surface with foam: how far the point f in its block is from its edges on the sides that meet a wall
// (bits: north, east, south, west, then the corners north-east, south-east, south-west, north-west).
float wallDist(vec2 f, int bits) {
    float d = 8.0;
    if ((bits & 1) != 0) d = min(d, f.y);
    if ((bits & 2) != 0) d = min(d, 1.0 - f.x);
    if ((bits & 4) != 0) d = min(d, 1.0 - f.y);
    if ((bits & 8) != 0) d = min(d, f.x);
    if ((bits & 16) != 0) d = min(d, length(f - vec2(1.0, 0.0)));
    if ((bits & 32) != 0) d = min(d, length(f - vec2(1.0, 1.0)));
    if ((bits & 64) != 0) d = min(d, length(f - vec2(0.0, 1.0)));
    if ((bits & 128) != 0) d = min(d, length(f));
    return d;
}

// How much of a room sheet is left here: none at a wall, all of it from half a block off, read at the
// centre of its pixel on the block's own grid (so it keeps to the block whichever way the sheet is
// turned or seen) -- and stippled in, as the surface opens at its edges, rather than in steps of alpha,
// which stacked over five sheets drew rings round the room.
bool roomWallCut(vec2 inBlock) {
    // fract and clamp: a standing sheet carries its place on the ship's grid in the UV too (see main).
    vec2 uv = vec2(inBlock.x > 1.0 ? fract(inBlock.x) : inBlock.x, clamp(inBlock.y, 0.0, 1.0));
    vec2 f = min(floor(uv * PixelsPerBlock) + 0.5, PixelsPerBlock - 0.5) / PixelsPerBlock;
    float fade = clamp(wallDist(f, int(vertexColor.b * 255.0 + 0.5)) / 0.5, 0.0, 1.0);
    return fade < fogged_bayer(gl_FragCoord.xy, DitherPixelSize);
}

void main() {
    // All sheets are drawn in one call (see FogVapor.render), so the per-sheet StepThreshold and alpha
    // that used to be separate per-draw uniforms now ride per-vertex in Color instead: Color.r is this
    // sheet's terrace threshold (0..1), Color.a is this sheet's alpha, Color.g marks a sheet over a
    // room's own surface (FogVapor.roomSheets), 0.8 / 0.6 a ship room's lying / standing one, and Color.b then which edges of
    // its block meet a wall (roomWallFade). The actual tint is shared by every
    // sheet, so it now comes from the VaporColor uniform instead of vertexColor.
    bool room = vertexColor.g > 0.5;
    bool shipRoom = room && vertexColor.g < 0.9; // a ship room's own mist, inside the ship air the peel cuts
    if (!shipRoom && inShipPeel()) {
        discard;
    }
    float stepThreshold = vertexColor.r;
    // Over a fog_clearing well a sheet lifted off the surface runs as far in over the well as it is
    // lifted, to meet the well's own sheet standing that far off its side; under the surface, in the
    // well's air, there is none at all.
    // Over the open surface a sheet stops as far back from a well's rim as it is lifted, and the well's own
    // sheets as far under it as they stand off its side: the stack ends on a slope down over the edge.
    float lift = SheetLift.x + stepThreshold * SheetLift.y;
    bool cutForWell = relPos.y > SurfaceRelY
            ? (fogged_nearHole(worldXZ) || fogged_columnDepth(worldXZ) > 0.0)
                    && fogged_dropDist((floor(worldXZ * PixelsPerBlock) + 0.5) / PixelsPerBlock, 1.0e9) < lift
            : fogged_columnDepth(worldXZ) > 0.0;
    if (!room && (cutForWell
            || fogged_shipAirUnderSurface(relPos, SurfaceRelY))) {
        discard;
    }
    // Where the sheet's pattern is laid out: on the world's grid, or a ship's for a sheet over a ship
    // room -- a lying one's block on it and its place in the block in the UV (FogVapor.roomSheets), a
    // standing one's place along its line and up it.
    vec2 gridXZ = worldXZ;
    vec2 inBlock = blockUV;
    if (vertexColor.g > 0.7 && vertexColor.g < 0.78) {
        vec2 cell = floor(blockUV / 8.0);
        inBlock = blockUV - cell * 8.0 - 4.0;
        gridXZ = cell + inBlock;
    } else if (vertexColor.g > 0.5 && vertexColor.g < 0.625) {
        float row = floor(blockUV.x / 64.0);
        // Less the one FogVapor adds to keep it over 0: on the same lines as the side under it (fog_plane.fsh).
        gridXZ = vec2(blockUV.x - row * 64.0 - 1.0, row + 1.0 - blockUV.y);
    }
    float alpha = vertexColor.a * ColorModulator.a;
    if (room && roomWallCut(inBlock)) {
        discard;
    }
    vec3 tint = VaporColor * ColorModulator.rgb;

    // Pixel-snap the world position (== the plane's foam resolution); the pattern does NOT translate.
    // It only reshapes in place (see fogged_vaporField), so it boils without sliding. This single
    // field drives both the terrace coverage and the surface texture -- one texel fetch from the baked
    // field (NoiseField) wherever it reaches, evaluated in place beyond.
    vec2 q = floor(gridXZ * PixelsPerBlock) / PixelsPerBlock;
    float nval = fogged_fields(q, WispScale).r;

    // Terrace: this plane is present where the noise reaches its step threshold, with a soft per-pixel
    // edge band (rather than a hard cut) so the steps read but don't look like solid blocks. Stacking
    // the equally-spaced planes nests them into noise-shaped steps at the pixel grid.
    float cov = smoothstep(stepThreshold, stepThreshold + 0.12, nval);
    if (vertexColor.g > 0.5 && vertexColor.g < 0.7) {
        // A sheet standing off the side of a ship room's surface (FogVapor.roomSheets): the fog pouring
        // down over the step, as the side itself draws it (fogged_flow.glsl), thicker at the top where
        // it comes over and thinning down it. blockUV.y: how far down it, 0 at the top. Each sheet a
        // little behind the one in front, so the lines do not stack into one.
        // On the same lines as the side (worldXZ is across it and up it here), each sheet's a few
        // pixels along from the one in front, so they do not stack into one.
        // A well's sheet (0.65) on the world's grid; a ship's (0.6) on the ship's own, its place on it in
        // the UV: its row times 64 and where along its line it is, then down from its block's top
        // (FogVapor.roomSheets, ShipRooms.sideAlong).
        float down = blockUV.y;
        vec2 at = gridXZ;
        if (vertexColor.g < 0.625) {
            down = clamp(blockUV.y, 0.0, 1.0);
        }
        // Each sheet its own: its lines from somewhere else along the side and up it, falling at its own
        // speed, and thinned in slow clumps along the side -- so the sheets behind one another never line up
        // and no stretch of the side repeats the next.
        float sheet = floor(stepThreshold * 7.0);
        float h = fogged_flowHash(sheet + 3.0);
        vec2 shifted = at + vec2(floor(h * 97.0) / PixelsPerBlock + sheet * 5.3, fogged_flowHash(sheet + 9.0) * 3.0);
        float flow = fogged_flowLines(shifted, down, PixelsPerBlock, NoiseTime * (0.75 + 0.5 * h));
        float clump = fogged_flowNoise(floor(shifted.x * PixelsPerBlock) / (PixelsPerBlock * 1.7) + sheet * 11.0);
        flow *= clump > 0.35 ? 1.0 : 0.5;
        cov = ceil(flow * (1.0 - 0.7 * down) * 4.0) / 4.0;
    }
    if (cov <= 0.0) {
        discard;
    }

    // Chunky surface texture within the terrace.
    float tex = ceil(smoothstep(0.30, 0.95, nval) * WISP_STEPS) / WISP_STEPS;
    float a = alpha * (0.6 + 0.4 * tex) * cov;

    // Dissolve into the world/murk fog so distant vapour blends away exactly like the plane under it.
    float fogDist = fog_distance(relPos, FogShape);
    float fogA = 1.0 - clamp((fogDist - FogStart) / max(FogEnd - FogStart, 1e-4), 0.0, 1.0);
    a *= fogA;

    // Fade the far rim by max(horizontal radius, vertical drop), matching the plane: full render-
    // distance radius at any height, but the whole layer fades once the camera climbs farther above
    // the surface than it can see, so it doesn't hang in the void after the world below fogs out.
    float rimDist = LodActive > 0.5 ? length(relPos) : max(length(relPos.xz), abs(relPos.y));
    a *= 1.0 - smoothstep(PlaneFadeStart, PlaneFadeEnd, rimDist);
    if (FarFadeIn.y > 0.0) {
        a *= smoothstep(FarFadeIn.x, FarFadeIn.y, length(relPos));
    }

    // Thin out over foam. Mist and foam are both "the surface is disturbed here", and stacking them
    // buries the foam's shape under a wash of grey exactly where it is most worth seeing -- against
    // the blocks and entities breaking through. Read from the same map through the same helper the
    // surface uses, so the two agree on where the ring is to the pixel.
    // The map is taken at whichever surface stands over each column (MurkSurfaces), so every sheet lying
    // over one thins and dissolves as the open surface's does; one standing off a side has no column.
    if (!(vertexColor.g > 0.5 && vertexColor.g < 0.7)) {
        // A ship room's lying sheet reads the map at the middle of its pixel on the ship's grid, and
        // waves the ring on that grid, as the plane under it does (fog_plane.fsh, LocalSurface 2) -- or
        // the mist thins on the world's pixels while the foam under it lies on the ship's. The sheet is
        // flat, so the ship's grid maps onto the world's linearly across it: the screen derivatives of
        // the two give the world offset of that pixel's middle.
        vec2 mapAt = worldXZ;
        vec2 waveAt = worldXZ;
        if (vertexColor.g > 0.7 && vertexColor.g < 0.78) {
            vec2 snapped = (floor(gridXZ * FoamPixelsPerBlock) + 0.5) / FoamPixelsPerBlock;
            mat2 gridToScreen = mat2(dFdx(gridXZ), dFdy(gridXZ));
            mat2 worldToScreen = mat2(dFdx(worldXZ), dFdy(worldXZ));
            if (abs(determinant(gridToScreen)) > 1.0e-12) {
                mapAt = worldXZ + worldToScreen * inverse(gridToScreen) * (snapped - gridXZ);
            }
            waveAt = gridXZ;
        }
        vec3 wl = fogged_waterline(mapAt);
        if (!room) {
            wl = fogged_withHoles(wl, worldXZ); // and thins where the plane rings a hole in it
        }
        a *= 1.0 - fogged_foamEdge(fogged_foamWave(wl, waveAt, NoiseTime)) * FOAM_THINNING;

        // Soft occlusion edge against terrain (see fogged_softOcclusion), so vapour grazing a block
        // dissolves -- only near something crossing the surface (see fogged_nearCrossing), as the plane does.
        a *= mix(1.0, fogged_softOcclusion(), fogged_nearCrossing(wl));
    }

    // Over a well's rim the mist rolls over the edge rather than stopping square: a sheet lying over the
    // open surface thins out toward the rim, and runs out where it ends over the well, and one standing
    // off the well's side thins toward its top -- each over as far as it is lifted, so the higher ones
    // go from further back and the stack rounds over the edge (FogVapor.wellSheets).
    // Each sheet ends on the slope over an edge into a well (see cutForWell, FogVapor.wellSheets) fading
    // out rather than cut straight -- as it thins over foam, by the same ring (fogged_foamEdge) read at
    // how far back from its end it is, on the same pixel grid.
    float fromEnd = 1.0e3;
    bool wellLying = vertexColor.g > 0.79 && vertexColor.g < 0.81;
    vec2 px = (floor(worldXZ * PixelsPerBlock) + 0.5) / PixelsPerBlock;
    if (!room && relPos.y > SurfaceRelY && fogged_nearHole(worldXZ)) {
        fromEnd = fogged_dropDist(px, 1.0e9) - lift;
    } else if (wellLying) {
        // Over a well's floor: back from where it drops to a deeper one (lifted off the floor it lies over).
        float from = floor(relPos.y + WorldOffset.y - lift + 0.5);
        fromEnd = fogged_dropDist(px, from) - min(lift, 0.98);
    } else if (vertexColor.g > 0.64 && vertexColor.g < 0.66) {
        // A well's standing sheet: down from its top, blocks below it in UV x.
        fromEnd = (floor(blockUV.x * PixelsPerBlock) + 0.5) / PixelsPerBlock;
    }
    // None of the murk's mist over a ship -- its hull or the hole its rooms hold open -- and thinner across
    // a band about it as wide as the ship is big (WaterlineMap.shipBand): the open murk's sheets, and a
    // well's or a room's over whatever surface the ship floats on; only the ship's own room mist is left.
    // A higher sheet starts thinning further out, so the stack slopes down to the ship, not square.
    bool shipOwn = (vertexColor.g > 0.55 && vertexColor.g < 0.62) || (vertexColor.g > 0.7 && vertexColor.g < 0.78);
    if (!shipOwn && (room || relPos.y > SurfaceRelY)) {
        float away = fogged_shipClear(px);
        if (away < 0.999) {
            float start = 0.15 + 0.35 * stepThreshold;
            a *= smoothstep(0.0, 1.0, clamp((away - start) / (1.0 - start), 0.0, 1.0));
            if (away <= start) {
                discard;
            }
        }
    }
    if (fromEnd < 1.0e2) {
        a *= 1.0 - fogged_foamEdge(vec3(max(fromEnd, 0.0) / WaterlineMaxDist, 1.0, 1.0));
    }

    if (a <= 0.003) {
        discard;
    }

    fragColor = vec4(tint, a);
}
