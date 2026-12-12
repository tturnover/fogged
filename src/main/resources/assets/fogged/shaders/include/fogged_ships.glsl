// Whether a camera-relative point lies in a ship room's air: each room's 64-block square of Sampler6 holds
// per column its lowest and highest air block (offset by one), and ShipMats takes a point into it. The block
// over a column's highest air counts too, as the surface runs through it; the includer declares Sampler6,
// ShipCount and ShipMats.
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
