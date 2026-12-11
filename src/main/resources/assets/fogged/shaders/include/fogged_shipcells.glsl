// Every block of air in the sealed rooms on Sable ships about the camera (ShipRooms), a bit a block in
// each room's square of Sampler7: two texels of 32 blocks a column, 8 to a channel, red lowest. Exact
// where fogged_ships.glsl's lowest-to-highest range per column is not, and asked in the world's own
// up and down however the ship lies. Needs Sampler7 declared by the includer; include after
// fogged_ships.glsl.

// Bit k (0..31) of a texel holding 32 bits, 8 to a channel, red lowest.
bool fogged_bit(vec4 t, int k) {
    float ch = k < 8 ? t.r : (k < 16 ? t.g : (k < 24 ? t.b : t.a));
    int v = int(ch * 255.0 + 0.5);
    return ((v >> (k & 7)) & 1) != 0;
}

// Whether a camera-relative point is in a block of a ship room's air.
bool fogged_shipCell(vec3 rel) {
    for (int i = 0; i < 4; i++) {
        if (i >= ShipCount) {
            break;
        }
        vec3 c = floor(fogged_shipPoint(i, rel));
        if (c.x < 0.0 || c.y < 0.0 || c.z < 0.0 || c.x >= 64.0 || c.y >= 64.0 || c.z >= 64.0) {
            continue;
        }
        int y = int(c.y);
        if (fogged_bit(texelFetch(Sampler7, ivec2(i * 128 + int(c.x) * 2 + (y >> 5), int(c.z)), 0), y & 31)) {
            return true;
        }
    }
    return false;
}

// Whether a camera-relative point is in a block of a ship room's air, or under one in its column on the
// ship's own grid (up to six blocks down): inside a tilted room's walls, below its air.
bool fogged_shipCellOrUnderIn(int i, vec3 rel) {
    vec3 c = floor(fogged_shipPoint(i, rel));
    if (c.x < 0.0 || c.z < 0.0 || c.x >= 64.0 || c.z >= 64.0 || c.y < -6.0 || c.y >= 64.0) {
        return false;
    }
    for (int k = 0; k < 7; k++) {
        int y = int(c.y) + k;
        if (y < 0 || y >= 64) {
            continue;
        }
        if (fogged_bit(texelFetch(Sampler7, ivec2(i * 128 + int(c.x) * 2 + (y >> 5), int(c.z)), 0), y & 31)) {
            return true;
        }
    }
    return false;
}

bool fogged_shipCellOrUnder(vec3 rel) {
    for (int i = 0; i < 4; i++) {
        if (i >= ShipCount) {
            break;
        }
        if (fogged_shipCellOrUnderIn(i, rel)) {
            return true;
        }
    }
    return false;
}

// Whether a ship room's air holds the murk's top block under this point: tested straight down in the
// world's own down, through the block just under the surface (at camera-relative height surfaceRelY),
// so a ship lying tipped over still has its surface and mist cut over its air and nowhere beside it,
// and a hull sunk just under the surface keeps them over its roof. The air stops under the surface,
// in a block whose middle is somewhere in that last block; four samples down it always find it.
bool fogged_shipAirUnderSurface(vec3 rel, float surfaceRelY) {
    for (int j = 0; j < 4; j++) {
        if (fogged_shipCell(vec3(rel.x, surfaceRelY - 0.125 - 0.25 * float(j), rel.z))) {
            return true;
        }
    }
    return false;
}
