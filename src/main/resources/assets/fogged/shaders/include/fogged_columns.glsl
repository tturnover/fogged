// The columns a sealed room's air runs up through the murk's surface in (RoomColumns): how many blocks
// of room air run down from the murk's top layer at a block column, 0 where it holds none. Needs
// Sampler2 (the texture) and ColumnInfo (its corner in this shader's XZ frame, and its edge in blocks,
// 0 when nothing is cut) declared by the includer -- and Sampler10, WellInfo and WellTop
// (ClearWells.apply): the wells fog_clearing blocks hold open, which run up through the surface the
// same way, however many there are.

// The floor of the well at xz, in the shader's own Y frame, or a long way up where there is none. The
// wells' floors are kept a block column to a texel (ClearWells), so this is one fetch whatever their
// number: WellInfo is the texture's corner in the shader's XZ frame, its edge (0: no wells), and the
// Y a stored floor of 0 stands for.
float fogged_wellFloor(vec2 xz) {
    if (WellInfo.z <= 0.0) {
        return 1.0e9;
    }
    vec2 c = floor(xz - WellInfo.xy);
    if (c.x < 0.0 || c.y < 0.0 || c.x >= WellInfo.z || c.y >= WellInfo.z) {
        return 1.0e9;
    }
    vec4 t = texelFetch(Sampler10, ivec2(c), 0);
    float v = floor(t.r * 255.0 + 0.5) + floor(t.g * 255.0 + 0.5) * 256.0;
    return v > 0.0 ? WellInfo.w + v : 1.0e9;
}

// How many blocks of air run down from the murk's top layer (WellTop) at xz in a well, 0 out of all.
float fogged_wellDepth(vec2 xz) {
    float f = fogged_wellFloor(xz);
    return f < 1.0e8 ? max(WellTop - f, 0.0) : 0.0;
}

// Whether xz is in a well and at least inset from every side of it along X and Z: a sheet of the open
// mist lifted that far off the surface runs that far in over the well's top, to meet the sheet standing
// that far off its side (FogVapor).
bool fogged_inWellBy(vec2 xz, float inset) {
    return fogged_wellDepth(xz) > 0.0 && (inset <= 0.0
            || fogged_wellDepth(xz + vec2(inset, 0.0)) > 0.0 && fogged_wellDepth(xz - vec2(inset, 0.0)) > 0.0
            && fogged_wellDepth(xz + vec2(0.0, inset)) > 0.0 && fogged_wellDepth(xz - vec2(0.0, inset)) > 0.0);
}

float fogged_roomColumnDepth(vec2 xz) {
    if (ColumnInfo.z <= 0.0) {
        return 0.0;
    }
    vec2 c = floor(xz - ColumnInfo.xy);
    if (c.x < 0.0 || c.y < 0.0 || c.x >= ColumnInfo.z || c.y >= ColumnInfo.z) {
        return 0.0;
    }
    return floor(texelFetch(Sampler2, ivec2(c), 0).r * 255.0 + 0.5);
}

float fogged_columnDepth(vec2 xz) {
    return max(fogged_roomColumnDepth(xz), fogged_wellDepth(xz));
}

// Whether xz lies within FOGGED_HOLE_REACH blocks of a hole in the open surface -- a well's column or a
// room's -- by the flag ClearWells and RoomColumns keep beside each texel (blue, green): one fetch each,
// so the search below is made only where it can find something.
const int FOGGED_HOLE_REACH = 3;

bool fogged_nearHole(vec2 xz) {
    if (WellInfo.z > 0.0) {
        vec2 c = floor(xz - WellInfo.xy);
        if (c.x >= 0.0 && c.y >= 0.0 && c.x < WellInfo.z && c.y < WellInfo.z && texelFetch(Sampler10, ivec2(c), 0).b > 0.5) {
            return true;
        }
    }
    if (ColumnInfo.z > 0.0) {
        vec2 c = floor(xz - ColumnInfo.xy);
        if (c.x >= 0.0 && c.y >= 0.0 && c.x < ColumnInfo.z && c.y < ColumnInfo.z && texelFetch(Sampler2, ivec2(c), 0).g > 0.5) {
            return true;
        }
    }
    return false;
}

// How far p is from the nearest block column of a hole within FOGGED_HOLE_REACH, in blocks; past it, the reach.
float fogged_holeEdgeDist(vec2 p) {
    vec2 at = floor(p);
    float d = float(FOGGED_HOLE_REACH);
    for (int dz = -FOGGED_HOLE_REACH; dz <= FOGGED_HOLE_REACH; dz++) {
        for (int dx = -FOGGED_HOLE_REACH; dx <= FOGGED_HOLE_REACH; dx++) {
            vec2 c = at + vec2(float(dx), float(dz));
            if (fogged_columnDepth(c + 0.5) > 0.0) {
                d = min(d, length(p - clamp(p, c, c + 1.0)));
            }
        }
    }
    return d;
}

// How far xz is from where the surface drops below the height {@code from} -- the open surface, or a
// well's floor -- into a well's deeper floor, in blocks, within FOGGED_HOLE_REACH: back from the edge
// plus, out over the drop minus, the reach either way where no edge is nearer. Heights as
// fogged_wellFloor's; 1.0e9 for the open surface.
float fogged_dropDist(vec2 xz, float from) {
    bool inside = fogged_wellFloor(xz) < from - 0.5;
    vec2 at = floor(xz);
    float d = float(FOGGED_HOLE_REACH);
    for (int dz = -FOGGED_HOLE_REACH; dz <= FOGGED_HOLE_REACH; dz++) {
        for (int dx = -FOGGED_HOLE_REACH; dx <= FOGGED_HOLE_REACH; dx++) {
            vec2 c = at + vec2(float(dx), float(dz));
            if ((fogged_wellFloor(c + 0.5) < from - 0.5) != inside) {
                d = min(d, length(xz - clamp(xz, c, c + 1.0)));
            }
        }
    }
    return inside ? -d : d;
}

// (Only for includers that declare FoamPixelsPerBlock and WaterlineMaxDist, and say so with
// FOGGED_HOLE_RING before the import.)
#ifdef FOGGED_HOLE_RING
// The foam map's channels at xz on the open surface, with the edge of any hole in it near xz rung as
// something near the surface is (B): the plane and the mist over it read the same ring.
vec3 fogged_withHoles(vec3 wl, vec2 xz) {
    if (fogged_nearHole(xz)) {
        vec2 p = floor(xz * FoamPixelsPerBlock) / FoamPixelsPerBlock + 0.5 / FoamPixelsPerBlock;
        wl.b = min(wl.b, fogged_holeEdgeDist(p) / WaterlineMaxDist);
    }
    return wl;
}
#endif
