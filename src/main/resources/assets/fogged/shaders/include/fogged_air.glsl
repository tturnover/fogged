// The clear air the volumetric murk is marched around (murk_composite.fsh): sealed rooms' air in the
// world (MurkAirMask), on Sable ships (ShipRooms), and nozzle filters' breathing spheres. Needs, declared
// by the includer: Sampler3 and AirInfo (the world's rooms), Sampler4 with fogged_ships.glsl's Sampler6,
// ShipCount and ShipMats (the ships'), SphereCount and Spheres, and WorldTexel (see fogged_airSphere).
// Include after fogged_ships.glsl and fogged_dither.glsl.

// Bit k (0..31) of a texel holding 32 bits, 8 to a channel, red lowest.
bool fogged_bit(vec4 t, int k) {
    float ch = k < 8 ? t.r : (k < 16 ? t.g : (k < 24 ? t.b : t.a));
    int v = int(ch * 255.0 + 0.5);
    return ((v >> (k & 7)) & 1) != 0;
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
    return fogged_bit(texelFetch(Sampler3, ivec2(int(c.x) * 2 + (y >> 5), int(c.z)), 0), y & 31);
}

// The same for the rooms on ships, block by block in each ship's own frame.
bool fogged_shipCellAir(vec3 rel) {
    for (int i = 0; i < 4; i++) {
        if (i >= ShipCount) {
            break;
        }
        vec3 c = floor(fogged_shipPoint(i, rel));
        if (c.x < 0.0 || c.y < 0.0 || c.z < 0.0 || c.x >= 64.0 || c.y >= 64.0 || c.z >= 64.0) {
            continue;
        }
        int y = int(c.y);
        if (fogged_bit(texelFetch(Sampler4, ivec2(i * 128 + int(c.x) * 2 + (y >> 5), int(c.z)), 0), y & 31)) {
            return true;
        }
    }
    return false;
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

bool fogged_air(vec3 p) {
    return fogged_worldAir(p) || fogged_shipCellAir(p) || fogged_airSphere(p);
}
