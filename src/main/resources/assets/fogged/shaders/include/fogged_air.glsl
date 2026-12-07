// The clear air the volumetric murk is marched around (murk_composite.fsh): sealed rooms' air in the
// world (MurkAirMask), on Sable ships (ShipRooms), and nozzle filters' breathing spheres. Needs, declared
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

// Along this pixel's line of sight through a ship room's air, as ShipPeel found it (peelIn, peelOut).
bool fogged_peelAir(vec3 p) {
    float t = length(p);
    return t > peelIn && t < peelOut;
}

bool fogged_air(vec3 p) {
    return fogged_worldAir(p) || fogged_shipCell(p) || fogged_peelAir(p) || fogged_airSphere(p);
}
