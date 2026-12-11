// The clear air the volumetric murk is marched around (murk_composite.fsh): sealed rooms' air in the
// world (MurkAirMask), on Sable ships (ShipRooms), nozzle filters' breathing spheres, and the columns
// the murk's top is cut down in (fogged_columns.glsl, included before this); and, coarser, what of
// those the exact paths leave out (FarAir: Sampler11, FarAir[12]). Needs, declared
// by the includer: Sampler3 and AirInfo (the world's rooms), PocketCount and Pockets (the air pockets'
// lines), SphereCount and Spheres, WorldTexel (see fogged_airSphere), and peelIn and peelOut (the ship
// rooms' stretch of this line of sight, from ShipPeel). Include after fogged_shipcells.glsl (the ships') and fogged_dither.glsl.


// A camera-relative point under an air pocket's line in the layer it runs through: the mask marks the
// whole block as air, but the murk the pocket's weight lets in fills it up to the line.
bool fogged_underPocketLine(vec3 p) {
    for (int i = 0; i < 16; i++) {
        if (i >= PocketCount) {
            break;
        }
        int b = i * 5;
        float line = Pockets[b];
        if (p.y < line && p.y >= floor(line + WorldTexel.y) - WorldTexel.y
                && p.x >= Pockets[b + 1] && p.z >= Pockets[b + 2] && p.x < Pockets[b + 3] && p.z < Pockets[b + 4]) {
            return true;
        }
    }
    return false;
}

// A camera-relative point in a sealed room's air in the world: a bit per block in a box about the
// camera, two texels of 32 blocks a column.
bool fogged_worldAir(vec3 p) {
    if (AirInfo.w <= 0.0) {
        return false;
    }
    vec3 c = floor(p - AirInfo.xyz);
    if (c.x < 0.0 || c.y < 0.0 || c.z < 0.0 || c.x >= AirInfo.w || c.z >= AirInfo.w || c.y >= 64.0) {
        return false;
    }
    int y = int(c.y);
    return fogged_bit(texelFetch(Sampler3, ivec2(int(c.x) * 2 + (y >> 5), int(c.z)), 0), y & 31)
            && !fogged_underPocketLine(p);
}


// Ordered dither on the world's own pixel grid, 16 to a block, so what it cuts stays put in the world
// as the camera moves, rather than crawling over it with the screen. WorldTexel is the camera's position
// in the world, kept small (it only has to be right to the texel, modulo 4 blocks).
float fogged_worldBayer(vec3 p) {
    ivec3 t = ivec3(floor((p + WorldTexel) * 16.0));
    return FOGGED_BAYER[(t.x + t.y * 2) & 3][(t.z + t.y * 3) & 3];
}

// Inside a breathing sphere. Its last half block is dithered on the world's pixel grid rather than cut
// as a smooth ball, so its edge stays pixel-sized whatever the distance.
bool fogged_airSphere(vec3 p) {
    for (int i = 0; i < 16; i++) {
        if (i >= SphereCount) {
            break;
        }
        int b = i * 4;
        float r = Spheres[b + 3];
        float d = length(p - vec3(Spheres[b], Spheres[b + 1], Spheres[b + 2]));
        if (d < r - 0.5) {
            return true;
        }
        if (d < r && (r - d) * 2.0 > fogged_worldBayer(p)) {
            return true;
        }
    }
    return false;
}

// In clear air FarAir holds at a coarser detail: the spheres past the nearest 16, and rooms' air
// outside the fine box. Three nested boxes about the camera, cells 2, 4 and 8 blocks on a side, a bit a
// cell packed as the fine box's, side by side in Sampler11; the finest box the point is in answers.
bool fogged_farAir(vec3 p) {
    for (int k = 0; k < 3; k++) {
        if (FarAir[k * 4 + 3] < 0.5) {
            return false;
        }
        float c = exp2(float(k + 1));
        vec3 q = floor((p - vec3(FarAir[k * 4], FarAir[k * 4 + 1], FarAir[k * 4 + 2])) / c);
        if (q.x < 0.0 || q.y < 0.0 || q.z < 0.0 || q.x >= 128.0 || q.y >= 64.0 || q.z >= 128.0) {
            continue;
        }
        int y = int(q.y);
        return fogged_bit(texelFetch(Sampler11, ivec2((k * 128 + int(q.x)) * 2 + (y >> 5), int(q.z)), 0), y & 31);
    }
    return false;
}

// Along this pixel's line of sight through a ship room's air, as ShipPeel found it (peelIn, peelOut).
// Not under a tilted room's level line, though: the peel follows the room's blocks, whose lowest dip
// under the line on a tilted ship, and the murk is there, level, as in a bell -- cut per block, it
// showed in steps through the room's own surface.
bool fogged_peelAir(vec3 p) {
    float t = length(p);
    if (!(t > peelIn && t < peelOut)) {
        return false;
    }
    // Every square, not ShipCount's: the peel sets that to 0. A square with no tilted room has no line.
    for (int i = 0; i < 4; i++) {
        vec3 lo = vec3(ShipBoxes[i * 6], ShipBoxes[i * 6 + 1], ShipBoxes[i * 6 + 2]);
        vec3 hi = vec3(ShipBoxes[i * 6 + 3], ShipBoxes[i * 6 + 4], ShipBoxes[i * 6 + 5]);
        if (all(greaterThanEqual(p, lo)) && all(lessThanEqual(p, hi)) && p.y < ShipLines[i]) {
            return false;
        }
    }
    return true;
}

// Over a tilted ship room's level line, in the room's columns on its own grid (its air, and the
// blocks under that air down to the line): its air. The room's level surface is there, and the
// blocks the server holds as murk over it -- their middles under the line, their tops over it -- were
// fogged in steps between the eye and the surface. Every square, not ShipCount's (the peel zeroes it);
// a square with no tilted room has no line.
bool fogged_levelRoomAir(vec3 p) {
    for (int i = 0; i < 4; i++) {
        if (ShipLines[i] < -1.0e8 || p.y < ShipLines[i]) {
            continue;
        }
        vec3 lo = vec3(ShipBoxes[i * 6], ShipBoxes[i * 6 + 1], ShipBoxes[i * 6 + 2]);
        vec3 hi = vec3(ShipBoxes[i * 6 + 3], ShipBoxes[i * 6 + 4], ShipBoxes[i * 6 + 5]);
        if (all(greaterThanEqual(p, lo)) && all(lessThanEqual(p, hi)) && fogged_shipCellOrUnderIn(i, p)) {
            return true;
        }
    }
    return false;
}

bool fogged_air(vec3 p) {
    return fogged_worldAir(p) || fogged_shipCell(p) || fogged_peelAir(p) || fogged_levelRoomAir(p) || fogged_airSphere(p)
            || p.y >= fogged_columnFloor(p.xz) // where the murk's top is cut down (fogged_columns.glsl)
            || fogged_farAir(p);
}
