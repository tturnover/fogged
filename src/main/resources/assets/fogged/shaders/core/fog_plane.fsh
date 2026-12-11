#version 150

#moj_import <fog.glsl>

uniform sampler2D Sampler0; // world-space waterline map (R = solid/entity dist, G = plant dist)
uniform sampler2D Sampler1; // the baked noise fields (NoiseField); see fogged_field_sample.glsl
uniform sampler2D Sampler10; // the murk's top per block column (MurkColumns, fogged_columns.glsl)
uniform vec4 ColumnInfo;     // its corner and edge (0: nothing cut) in this shader's XZ frame, and the murk top layer's top in its Y frame
// 1 while drawing the murk's surface at a sealed room's air line (RoomSurfaces) rather than the plane:
// each face's vertex alpha then holds which of its eight neighbours are not surface, for its foam.
uniform float LocalSurface;
uniform float ShipLevel; // 1: a tilted ship room's sheet, kept to the room's blocks (LocalSurfaces.localSheet)
uniform sampler2D Sampler6; // where sealed rooms on Sable ships hold air (ShipRooms)
uniform sampler2D Sampler7; // every block of the ship rooms' air (ShipRooms, fogged_shipcells.glsl)
uniform int ShipCount;      // how many of them, up to 4
uniform float ShipMats[64]; // a matrix each, into its square of Sampler6 (see fogged_ships.glsl)
uniform float ShipPeel;     // 1: the ship rooms' air is in Sampler8 and Sampler9 instead (ShipPeel)
uniform sampler2D Sampler8; // per pixel, the depth its line of sight goes into a ship room's air
uniform sampler2D Sampler9; // and where it comes out
uniform sampler2D Sampler3; // scene depth snapshot (captured just before the plane) for soft edges
uniform sampler2D Sampler4; // LOD depth snapshot (DhFarPass); see fogged_lod.glsl
uniform sampler2D Sampler5; // DH's finished colour, with the far plane in it
uniform vec2 NoiseOrigin;   // anchor-relative world XZ of the noise texture's corner
uniform float NoiseCells;   // its edge length in texels
uniform float NoiseCellsPerBlock;
uniform float NoiseValid;   // 0 when there is no baked texture this frame
uniform float NoiseTime;    // the boil clock it was baked at
uniform float WispScale;    // the vapour field's frequency, for the fallback evaluation only

uniform vec4 ColorModulator;
uniform vec4 FoamColor;     // foam base colour (rgb) and strength (a)
uniform float FogStart;
uniform float FogEnd;
uniform vec4 FogColor;
uniform int FogShape;
uniform float FoamWidth;
// Config.DebugView ordinal: 0 renders normally, anything else replaces the plane with a raw
// view of one of the buffers behind it (see debugColor).
uniform int DebugView;
uniform vec2 WaterlineOrigin;   // world XZ of the waterline map's corner
uniform float WaterlineSize;    // map edge length in blocks
uniform float WaterlineMaxDist; // distance (blocks) the map's stored value of 1.0 represents
uniform float FoamPixelsPerBlock; // waterline map's cells-per-block resolution (Config.waterlineCellsPerBlock)
uniform float PlaneFadeStart;   // distance at which the surface starts fading to transparent
uniform float PlaneFadeEnd;     // distance at which it is fully gone (reveals the real horizon)
uniform mat4 ProjMat;           // reused to linearise depth for the soft-occlusion fade
uniform vec2 ScreenSize;        // framebuffer size in pixels, to map gl_FragCoord into the depth sampler
uniform float DepthValid;       // 0 if the scene-depth snapshot is unavailable/disabled this frame (see SceneDepth)
uniform float HolesActive;      // 1 on the fogged side (dissolve holes on), 0 on the dry side (solid plane)
uniform float FoamFog;          // 1 on the dry side: the foam takes the scene fog like the base; 0 in the murk
// Near-camera dither (Config.planeNearDither): near, far, min visibility, enabled (0/1). See below.
uniform vec4 NearDither;
uniform float DitherPixelSize;  // screen pixels per dither cell (Config.ditherPixelSize)
uniform int EntityHoleCount;    // number of active entity dissolve discs (0..MAX_ENTITY_HOLES)
// Packed 4 floats per entity: camera-relative centre X, Z, horizontal radius (blocks), vertical gap to
// the plane (blocks; 0 while the hitbox straddles it). Sized MAX_ENTITY_HOLES * 4 (see the renderer).
uniform float EntityHoles[128];
// Distant Horizons (see fogged_lod.glsl). FarInner > 0 means this draw is the far pass: the same surface
// drawn into DH's buffers from that distance out. LodStart is where LODs can begin.
uniform float LodActive;
uniform float LodStart;
uniform float LodClearDepth;
uniform mat4 LodInvViewProj;
uniform float FarInner;
uniform float MaskPass;     // 1 on the second draw that keeps DH's vanilla fade off the quad (DhFarPass)

in vec4 vertexColor;
in vec2 worldXZ;
in vec2 noiseXZ;
in vec2 localXZ; // the surface's own grid: the world's, or a ship's (fog_plane.vsh)
uniform mat4 ShipLocal; // camera-relative world to a ship's grid, and back (FogPlaneRenderer.shipLocal)
uniform mat4 ShipWorld;
in vec3 relPos;


out vec4 fragColor;

// --- shader-side 3D value noise (fogged_fbm3 etc., shared with fog_vapor.fsh -- see fogged_noise.glsl).
// TILEABLE: the spatial lattice (xy) wraps at a world-space period so the field repeats seamlessly.
// That period is made equal to the renderer's NOISE_ANCHOR, so when the anchor tile flips as the camera
// moves the pattern is identical across the jump -- no seam at ANY distance. The z axis is time
// (unwrapped), so it still boils forward in place. Octaves are NOT rotated here: a rotated lattice does
// not tile on the world axes, so seamlessness requires dropping it. ---
const float NOISE_PERIOD_BLOCKS = 4096.0; // MUST equal FogPlaneRenderer.NOISE_ANCHOR for a seamless wrap -- see Config.java's mirrored-constants comment
#moj_import <fogged:fogged_noise.glsl>
#moj_import <fogged:fogged_field.glsl>
#moj_import <fogged:fogged_field_sample.glsl>

// Waterline map sampling, shared with fog_vapor.fsh so the mist thins on exactly the ring drawn here
// (see fogged_foam.glsl).
#moj_import <fogged:fogged_foam.glsl>

// What DH drew here, for the foam and for the cut against LODs the depth test cannot make out of DH's pass.
#moj_import <fogged:fogged_lod.glsl>

// Foam & spot pixelation: FoamPixelsPerBlock pixels per block. Both the foam edge and the surface spots
// snap to this same grid so their pixels are identical in size and aligned.
const float FOAM_STEPS = 4.0;

// Soft occlusion (fogged_softOcclusion, shared with fog_vapor.fsh -- see fogged_occlusion.glsl); needs
// Sampler3/ScreenSize/ProjMat/DepthValid, all declared above.
#moj_import <fogged:fogged_occlusion.glsl>

// Bayer dither and the near-camera visibility ramp (fogged_bayer / fogged_nearVisibility -- see
// fogged_dither.glsl, shared with the shader-pack path).
#moj_import <fogged:fogged_dither.glsl>

// Room air up through the surface (fogged_columnDepth -- see fogged_columns.glsl).
#define FOGGED_HOLE_RING
#moj_import <fogged:fogged_columns.glsl>
#moj_import <fogged:fogged_ships.glsl>
#moj_import <fogged:fogged_shipcells.glsl>


// A room's air-line face (LocalSurface): how far the point f in its block (0..1 each way, at a foam
// pixel's centre so the ring keeps to the foam grid) is from the face's edges on the sides that are not
// surface (bits: north, east, south, west, then the corners north-east, south-east, south-west,
// north-west), in blocks. It sees only its own block, so the ring runs a block wide at most.
float localEdgeDist(vec2 f, int bits) {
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

// How far p (its place in its block) is from the nearest wall round a ship room's face, from the 24 bits
// of the 5x5 blocks round it in the vertex colour (FogPlaneRenderer.shipFaces); 8 where none is.
float shipWallDist(vec2 p) {
    int walls = int(vertexColor.r * 255.0 + 0.5) | (int(vertexColor.g * 255.0 + 0.5) << 8)
            | (int(vertexColor.a * 255.0 + 0.5) << 16);
    float d = 8.0;
    int bit = 0;
    for (int dz = -2; dz <= 2; dz++) {
        for (int dx = -2; dx <= 2; dx++) {
            if (dx == 0 && dz == 0) {
                continue;
            }
            if ((walls & (1 << bit)) != 0) {
                vec2 lo = vec2(float(dx), float(dz));
                d = min(d, length(p - clamp(p, lo, lo + 1.0)));
            }
            bit++;
        }
    }
    return d;
}

// Raw views of the buffers feeding the plane, selected by DebugView (== Config.DebugView's ordinal).
vec3 debugColor(vec3 wl, float edge, float lum, float opacity, float entityHole) {
    if (DebugView == 1) {                 // FOAM
        return vec3(edge, 0.0, lum);
    }
    if (DebugView == 2) {                 // SCENE_DEPTH
        if (DepthValid < 0.5) {
            return vec3(1.0, 0.0, 1.0);   // magenta: nothing was captured / occlusion is off
        }
        float sceneD = texture(Sampler3, gl_FragCoord.xy / ScreenSize).r;
        if (sceneD >= 1.0) {
            return vec3(0.0, 0.0, 1.0);   // blue: open sky behind, nothing to fade against
        }
        return vec3(1.0 - clamp(fogged_viewDist(sceneD) / 64.0, 0.0, 1.0));
    }
    if (DebugView == 3) {                 // PLANE_OPACITY
        return vec3(1.0 - opacity, opacity, 0.0);
    }
    if (DebugView == 4) {                 // DISSOLVE_HOLES
        return vec3(0.0, entityHole * HolesActive, 0.0);
    }
    if (DebugView == 5) {                 // WATERLINE_MAP
        return vec3(1.0 - wl.r, 1.0 - wl.g, 1.0 - wl.b);
    }
    return vec3(0.0);
}

// Whether this fragment of the surface lies in a ship room's air: between where this pixel's line of
// sight goes into it and where it comes out (ShipPeel). Exact to the hull, as the ship was drawn.
bool inShipPeel() {
    if (ShipPeel < 0.5) {
        return false;
    }
    vec2 uv = gl_FragCoord.xy / ScreenSize;
    return gl_FragCoord.z > texture(Sampler8, uv).r && gl_FragCoord.z < texture(Sampler9, uv).r;
}

#moj_import <fogged:fogged_flow.glsl>

void main() {
    if (MaskPass > 0.5) {
        fragColor = vec4(0.0);
        return;
    }
    if (FarInner > 0.0) {
        if (length(relPos) < FarInner) {
            discard;
        }
    } else if (LodActive > 0.5 && length(relPos) >= LodStart) {
        // Where LODs can stand in front of the quad it shows what DH finished with here, the far plane
        // or the LOD before it, and stays only to hide the vanilla world below. Their depth cannot
        // settle this: it is shifted a fraction of a pixel every frame by DH's anti-aliasing, and
        // only its colour is smoothed, so asking it flickered along every LOD block edge.
        if (length(relPos.xz) > PlaneFadeEnd) {
            discard;
        }
        fragColor = vec4(texture(Sampler5, gl_FragCoord.xy / ScreenSize).rgb, 1.0);
        return;
    }
    vec3 lodPos;
    bool lod = FarInner > 0.0 && fogged_lodAt(lodPos);

    // No surface where a sealed room's air runs up through it: that column holds no murk. Whole block
    // columns, so the cut keeps to the block grid. Nor in a ship room's air -- the open surface, and
    // every surface under it too (a room's, a pocket's, a well's floor), since a ship can float down
    // to any of them. Not a ship room's own surface (2): that is the air's line, drawn in it.
    bool shipRoomSurface = LocalSurface > 1.5 && LocalSurface < 2.5;
    if (fogged_columnDepth(worldXZ) > 0.0 || !shipRoomSurface && (fogged_shipAirUnderSurface(relPos, relPos.y)
            || inShipPeel())) {
        discard;
    }
    // A tilted ship room's murk line: one sheet over the room in its own frame, kept where it lies in a block of the
    // room's air or under one in its column -- the murk inside the room's walls -- so its edge follows the
    // hull, pixel by pixel on the ship's own grid.
    if (shipRoomSurface && ShipLevel > 0.5 && !fogged_shipCellOrUnder(relPos)) {
        discard;
    }

    // Near-camera dither: the closer a fragment is to the eye, the more of its pixels are dropped, so
    // the surface opens into a chunky screen-door around the camera instead of snapping in as a hard
    // sheet at eye level when the head crosses it. A discard, not alpha, so it costs nothing in
    // sorting and behaves identically in both depth passes below: a dropped pixel is dropped in each.
    if (NearDither.w > 0.5) {
        float nearVis = fogged_nearVisibility(length(relPos), NearDither.x, NearDither.y, NearDither.z);
        if (nearVis < fogged_bayer(gl_FragCoord.xy, DitherPixelSize)) {
            discard;
        }
    }

    vec4 color = vertexColor * ColorModulator;

    // Foam edge: world-space distance to the nearest surface-crossing block/entity, ringed within
    // FoamWidth. World-space, so it never flickers with view angle (see fogged_foam.glsl for the
    // pixel snap and how the two rings combine).
    vec3 wl; // R = crossing dist, G = plant dist, B = near-surface dist; also DebugView 5
    // What the soft edge below dissolves against: something crossing the surface -- for a room's, a well's
    // or a ship room's surface its own walls too, as the open surface dissolves against a block.
    float crossing;
    if (LocalSurface > 1.5) {
        // A ship room's face: its place in its own block rides in the vertex colour (the face is turned
        // with the ship, so the world's grid is not its own), and its colour in ColorModulator.
        vec2 f = min(floor(vertexColor.rg * FoamPixelsPerBlock) + 0.5, FoamPixelsPerBlock - 0.5) / FoamPixelsPerBlock;
        if (LocalSurface < 2.5 && vertexColor.b < 0.5) {
            // A ship's face: its place in its block from the ship's grid, and the walls round it in the
            // 24 bits of red, green and alpha (FogPlaneRenderer.shipFaces) -- the true distance to the
            // nearest, two blocks out.
            vec2 cell = (floor(fract(localXZ) * FoamPixelsPerBlock) + 0.5) / FoamPixelsPerBlock;
            wl = vec3(shipWallDist(cell) / WaterlineMaxDist, 1.0, 1.0);
        } else {
            wl = vec3(localEdgeDist(f, int(vertexColor.a * 255.0 + 0.5)) / WaterlineMaxDist, 1.0, 1.0);
        }
        // Not a tilted ship room's sheet (ShipLevel): the map was taken at the world's surfaces' heights,
        // not its line, and laid the hull's staircase where it crosses them over it.
        if (vertexColor.b < 0.5 && ShipLevel < 0.5) {
            // The foam map was taken at this surface's height over each column (WaterlineMap,
            // MurkSurfaces): it rings what crosses it, and dithers the edge, as the open surface's.
            // A ship room's is read at the middle of this pixel on the ship's grid, so the map's foam
            // pixelates on the ship's blocks, turned with it. A well's floor (3) is on the world's grid,
            // as the open surface: ShipLocal is not set for it, and holds whatever the last ship room
            // left there -- or nothing, which put its foam on a grid that moved with the camera.
            vec2 at = worldXZ;
            if (LocalSurface < 2.5) {
                vec3 lp = (ShipLocal * vec4(relPos, 1.0)).xyz;
                vec2 snapped = (floor(lp.xz * FoamPixelsPerBlock) + 0.5) / FoamPixelsPerBlock;
                vec3 rel = (ShipWorld * vec4(snapped.x, lp.y, snapped.y, 1.0)).xyz;
                at = rel.xz + (worldXZ - relPos.xz);
            }
            vec3 map = fogged_waterline(at);
            wl = min(wl, map);
        }
        crossing = fogged_nearCrossing(wl);
        color = ColorModulator;
    } else if (LocalSurface > 0.5) {
        vec2 p = fogged_pixelSnap(worldXZ) + 0.5 / FoamPixelsPerBlock;
        wl = vec3(localEdgeDist(p - floor(p), int(vertexColor.a * 255.0 + 0.5)) / WaterlineMaxDist, 1.0, 1.0);
        vec3 map = fogged_waterline(worldXZ); // the foam map, taken at its height (MurkSurfaces)
        wl = min(wl, map);
        crossing = fogged_nearCrossing(wl);
        color.a = ColorModulator.a;
    } else {
        wl = fogged_waterline(worldXZ);
        crossing = fogged_nearCrossing(wl);
        // The edge of a hole in it -- a well, or a sealed room's air up through it: rung whole, as a
        // room's surface is at its walls. Only near one is it looked for (fogged_nearHole).
        wl = fogged_withHoles(wl, worldXZ);
    }
    float edge = fogged_foamEdge(fogged_foamWave(wl, localXZ, NoiseTime));
    if (lod) {
        edge = max(edge, fogged_lodFoam(lodPos, relPos));
    }

    // Surface spots: low-frequency world-space noise blobs, on the same pixel grid as the foam, that
    // fade in/out in place (fogged_spotField) -- a texel of the baked field (NoiseField) wherever it
    // reaches, evaluated in place beyond.
    float s = fogged_fields(fogged_pixelSnap(noiseXZ), WispScale).g;
    // Map onto the two lowest foam bands only (0.25/0.50) so a spot reads as foam not next to an edge.
    float t = smoothstep(0.45, 0.70, s);
    float lum = ceil(t * 2.0) / 4.0;
    lum *= FoamColor.a; // same foam strength the edge foam uses
    if (LocalSurface > 1.5 && vertexColor.b > 0.5) {
        // A standing side of a ship room's surface, where it steps down (FogPlaneRenderer.shipSides):
        // the fog pouring over the step (fogged_flow.glsl), its lines brightest at the top, where it
        // comes over, and fading into the plane's colour down it. noiseXZ is across it and up it here
        // (fog_plane.vsh); vertexColor.g how far down it, 0 at the top.
        // Between the lines it shades from the plane above's pixel at its top edge to the plane below's
        // at its foot, so it meets each without a seam: the spots, the same on both (they are read
        // over the ground), and below the foam the plane at the foot rings its wall with, a pixel off it.
        float down = vertexColor.g;
        float spot = ceil(smoothstep(0.45, 0.70, fogged_fields(fogged_pixelSnap(localXZ), WispScale).g) * 2.0) / 4.0;
        float footEdge = fogged_foamEdge(vec3(0.5 / FoamPixelsPerBlock / WaterlineMaxDist, 1.0, 1.0));
        float rung = ceil(footEdge * footEdge * (3.0 - 2.0 * footEdge) * FOAM_STEPS) / FOAM_STEPS;
        float foot = max(spot, rung);
        // A well's side up to the open surface (alpha 1) meets it where it rings the hole: foam at the top too.
        float head = LocalSurface > 2.5 && vertexColor.a > 0.5 ? foot : spot;
        float between = mix(head, foot, down);
        // A line leaves the top bright, where the fog comes over, and lands on the foot's own colour.
        // A well's sides stand on the world's grid, and noiseXZ is across and up them. A ship's are turned
        // with the ship: their lines go by its own grid -- where along its line the side starts and its
        // row, over half the blue (ShipRooms.sideCode), and the place across and down it in red and green.
        vec2 q = noiseXZ;
        if (LocalSurface < 2.5) {
            int code = int(vertexColor.b * 255.0 + 0.5) - 128;
            q = vec2(float(code / 4) + vertexColor.r, float(code - (code / 4) * 4) + 1.0 - vertexColor.g);
        }
        float flow = fogged_flowLines(q, down, FoamPixelsPerBlock, NoiseTime);
        float line = mix(max(0.9, head), foot, down) * flow;
        lum = ceil(max(between, line) * FOAM_STEPS) / FOAM_STEPS * FoamColor.a;
    }
    // Past a few blocks to the pixel the spots are finer than the screen can show and only shimmer.
    // The near view never gets there, so this is only ever the view over LODs.
    if (LodActive > 0.5) {
        lum *= 1.0 - smoothstep(1.0, 4.0, length(fwidth(noiseXZ)));
    }

    // Base that the foam and spots blend up from. Kept near the full plane colour: the plane is
    // opaque, so a heavily darkened base showed as a dark disc around the player (no fog there).
    vec3 planarFog = color.rgb * 0.92;

    // Foam: distance-to-edge gradient, stair-stepped into FOAM_STEPS chunky bands. Follows the
    // contour of every block/entity. f = whichever is stronger, the edge foam or the surface spot.
    float foam = edge * edge * (3.0 - 2.0 * edge);
    foam = ceil(foam * FOAM_STEPS) / FOAM_STEPS;
    foam *= FoamColor.a;
    float f = max(foam, lum);

    // Fog the base, then lay foam on top. In the murk the foam is left unfogged, or the murk fog would
    // blend it away a few blocks out; on the dry side it takes the scene fog too, or the far plane
    // stayed a lighter, foam-flecked band over terrain that had already dissolved into the horizon.
    float fogDist = fog_distance(relPos, FogShape);
    vec4 fogged = linear_fog(vec4(planarFog, color.a), fogDist, FogStart, FogEnd, FogColor);
    float fogA = clamp((fogDist - FogStart) / max(FogEnd - FogStart, 1e-4), 0.0, 1.0);

    vec4 outColor = color;
    outColor.rgb = mix(fogged.rgb, mix(FoamColor.rgb, FogColor.rgb, fogA * FoamFog), f);
    outColor.a = max(fogged.a, f);

    // Raise alpha by the fog amount so distant geometry behind the plane tints to the plane colour
    // (the fragment is already that colour there) while the near footprint keeps the config alpha.
    outColor.a = max(outColor.a, fogA);

    // Fade the far rim by the larger of the HORIZONTAL radius and the VERTICAL drop to the surface.
    // Horizontal keeps the murk disc at full radius no matter the camera height (a pure 3D distance
    // shrank it as the player climbed); the vertical term then fades the whole plane once the camera
    // is farther above the surface than it can see. On the dry side the range starts past the last
    // visible terrain, where the scene fog has already taken the plane to the backdrop colour.
    // With LODs below there is no void to fade over and the surface carries on: only the radius counts.
    float fade = 1.0 - smoothstep(PlaneFadeStart, PlaneFadeEnd, max(length(relPos.xz), abs(relPos.y) * (1.0 - LodActive)));

    // Entity dissolve discs: a soft hole opened around every entity near the plane, sized by its
    // hitbox, so a crossing mob/player isn't hard-cut by the depth-writing plane -- it pokes through
    // a soft hole instead. Each disc fades out radially past its hitbox radius and vertically as the
    // entity separates from the plane (ENTITY_HOLE_HEIGHT). Constant loop bound for GLSL 150.
    const float ENTITY_HOLE_HEIGHT = 1.0; // vertical gap past the hitbox over which a disc closes
    float entityHole = 0.0;
    for (int i = 0; i < 32; i++) {
        if (i >= EntityHoleCount) {
            break;
        }
        vec2 c = vec2(EntityHoles[i * 4], EntityHoles[i * 4 + 1]);
        float radius = EntityHoles[i * 4 + 2];
        float vgap = EntityHoles[i * 4 + 3];
        float radial = 1.0 - smoothstep(0.0, radius, length(relPos.xz - c));
        float vgate = 1.0 - smoothstep(0.0, ENTITY_HOLE_HEIGHT, vgap);
        entityHole = max(entityHole, radial * vgate);
    }
    // Entity holes stay dry-side-gated: from the dry side (looking down onto the murk) a hole would
    // be a clear, unfogged window straight through to the world the murk should hide; keep the plane
    // solid there for OTHER entities. On the fogged side the revealed content sits in the murk fog,
    // so it stays hidden.
    float hole = entityHole * HolesActive;

    // Everything that makes the plane less than solid, in one opacity term: the soft occlusion edge
    // against whatever is already in the depth snapshot (grazing shores, block silhouettes, and --
    // since the snapshot is taken after them -- mobs and machines crossing the boundary), the
    // entity holes, and the far rim + camera-height falloff.
    // The occlusion fade is confined to where the map says something crosses (fogged_nearCrossing):
    // the depth gap alone cannot tell a block's face just under the surface next to its silhouette
    // from a block lying wholly beneath it, and the second used to show through as a ghost.
    float occlusion = mix(1.0, fogged_softOcclusion(), crossing);
    float opacity = occlusion * (1.0 - hole) * fade;

    // Debug views replace the plane wholesale, always fully opaque so nothing shows through.
    if (DebugView != 0 && DebugView != 6) { // SHIP_PEEL is shown by the volumetric pass
        fragColor = vec4(debugColor(wl, edge, lum, opacity, entityHole), 1.0);
        return;
    }

    // Everything softened is a Bayer discard, never alpha, in this one depth-writing draw -- as the
    // shader-pack path has it. A surviving pixel is solid and writes depth, so what is behind it
    // stays hidden; a dropped one shows whatever is behind, and whatever is drawn later there. That
    // is what makes a dissolve INTO water read right: the water pass comes after the plane, and
    // against an alpha-softened plane that wrote no depth it simply painted itself over the fade
    // and the foam, a bright pit where the surface should thin into it. Dithered, the plane's
    // surviving pixels hide the water behind them and the dropped ones let it through, and the two
    // interleave into the fade. Alpha was tried for the smoother ramp it gives over a wide terrain
    // gradient; the pixel size is config (ditherPixelSize) for anyone who finds the grain too fine.
    if (opacity < fogged_bayer(gl_FragCoord.xy, DitherPixelSize)) {
        discard;
    }
    if (outColor.a <= 0.003) {
        discard;
    }

    fragColor = outColor;
}
