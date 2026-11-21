// The sealed rooms on Sable ships about the camera (ShipRooms): whether a camera-relative point lies in
// one's air. Each room has a 64-block square of Sampler6, a texel per column of its ship's plot holding
// the lowest (r) block of air in it and the highest (g) block that is clean, the air or the open hull
// over it, offset by one so 0 is "none"; and a matrix in
// ShipMats taking a camera-relative point into that square, in the ship's own frame. Needs Sampler6,
// ShipCount and ShipMats (float[64]) declared by the includer.
//
// The block just over a column's highest air counts as well: the air stops under the murk's surface,
// while the surface itself runs through the block above.
// A camera-relative point, in ship room i's square: blocks from the square's corner, in the ship's frame.
vec3 fogged_shipPoint(int i, vec3 rel) {
    int b = i * 16;
    mat4 m = mat4(ShipMats[b], ShipMats[b + 1], ShipMats[b + 2], ShipMats[b + 3],
            ShipMats[b + 4], ShipMats[b + 5], ShipMats[b + 6], ShipMats[b + 7],
            ShipMats[b + 8], ShipMats[b + 9], ShipMats[b + 10], ShipMats[b + 11],
            ShipMats[b + 12], ShipMats[b + 13], ShipMats[b + 14], ShipMats[b + 15]);
    return (m * vec4(rel, 1.0)).xyz;
}

bool fogged_inShipAir(vec3 rel) {
    for (int i = 0; i < 4; i++) {
        if (i >= ShipCount) {
            break;
        }
        vec3 p = fogged_shipPoint(i, rel);
        vec2 c = floor(p.xz);
        if (c.x < 0.0 || c.y < 0.0 || c.x >= 64.0 || c.y >= 64.0) {
            continue;
        }
        vec4 t = texelFetch(Sampler6, ivec2(int(c.x) + i * 64, int(c.y)), 0);
        float lo = floor(t.r * 255.0 + 0.5);
        float hi = floor(t.g * 255.0 + 0.5);
        float y = floor(p.y) + 1.0;
        if (lo > 0.5 && y >= lo && y <= hi + 1.0) {
            return true;
        }
    }
    return false;
}
