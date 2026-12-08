// The murk's top per block column (MurkColumns): how many blocks it is cut down from its top layer's top
// at a column -- by a zone (a fog_clearing well, worldgen, the zone tools) or by a sealed room's air
// running up through the surface -- 0 where it is not. Needs Sampler10 (the texture) and ColumnInfo
// declared by the includer: the texture's corner in this shader's XZ frame, its edge (0: nothing cut),
// and the murk top layer's top in this shader's Y frame.

// Blocks the murk's top is cut down at xz, 0 where it is not.
float fogged_columnDepth(vec2 xz) {
    if (ColumnInfo.z <= 0.0) {
        return 0.0;
    }
    vec2 c = floor(xz - ColumnInfo.xy);
    if (c.x < 0.0 || c.y < 0.0 || c.x >= ColumnInfo.z || c.y >= ColumnInfo.z) {
        return 0.0;
    }
    vec4 t = texelFetch(Sampler10, ivec2(c), 0);
    return floor(t.r * 255.0 + 0.5) + floor(t.g * 255.0 + 0.5) * 256.0;
}

// The murk's top at xz where it is cut, in this shader's Y frame, or a long way up where it is not.
float fogged_columnFloor(vec2 xz) {
    float d = fogged_columnDepth(xz);
    return d > 0.0 ? ColumnInfo.w - d : 1.0e9;
}

// Whether xz is in a cut column and at least inset from every side of it along X and Z: a sheet of the
// open mist lifted that far off the surface runs that far in over the hole, to meet the sheet standing that
// far off its side (FogVapor).
bool fogged_inHoleBy(vec2 xz, float inset) {
    return fogged_columnDepth(xz) > 0.0 && (inset <= 0.0
            || fogged_columnDepth(xz + vec2(inset, 0.0)) > 0.0 && fogged_columnDepth(xz - vec2(inset, 0.0)) > 0.0
            && fogged_columnDepth(xz + vec2(0.0, inset)) > 0.0 && fogged_columnDepth(xz - vec2(0.0, inset)) > 0.0);
}

// Whether xz lies within FOGGED_HOLE_REACH blocks of a cut column, by the flag MurkColumns keeps beside
// each (blue): one fetch, so the searches below are made only where they can find something.
const int FOGGED_HOLE_REACH = 3;

bool fogged_nearHole(vec2 xz) {
    if (ColumnInfo.z <= 0.0) {
        return false;
    }
    vec2 c = floor(xz - ColumnInfo.xy);
    return c.x >= 0.0 && c.y >= 0.0 && c.x < ColumnInfo.z && c.y < ColumnInfo.z && texelFetch(Sampler10, ivec2(c), 0).b > 0.5;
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
// hole's floor -- into a deeper floor, in blocks, within FOGGED_HOLE_REACH: back from the edge plus, out
// over the drop minus, the reach either way where no edge is nearer. Heights as fogged_columnFloor's;
// 1.0e9 for the open surface.
float fogged_dropDist(vec2 xz, float from) {
    bool inside = fogged_columnFloor(xz) < from - 0.5;
    vec2 at = floor(xz);
    float d = float(FOGGED_HOLE_REACH);
    for (int dz = -FOGGED_HOLE_REACH; dz <= FOGGED_HOLE_REACH; dz++) {
        for (int dx = -FOGGED_HOLE_REACH; dx <= FOGGED_HOLE_REACH; dx++) {
            vec2 c = at + vec2(float(dx), float(dz));
            if ((fogged_columnFloor(c + 0.5) < from - 0.5) != inside) {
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
