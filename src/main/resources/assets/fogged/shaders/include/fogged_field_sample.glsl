// Reads the baked noise fields (NoiseField) for fog_vapor.fsh and fog_plane.fsh, after fogged_field.glsl,
// with Sampler1, NoiseOrigin, NoiseCells, NoiseCellsPerBlock, NoiseValid and NoiseTime declared. Off the
// texture the fields are evaluated in place at the same clock, so the seam doesn't show.

// R = vapour field, G = spot field, for the pixel-snapped q (a cell corner).
vec2 fogged_fields(vec2 q, float wispScale) {
    if (NoiseValid > 0.5) {
        vec2 cell = (q - NoiseOrigin) * NoiseCellsPerBlock;
        if (cell.x >= 0.0 && cell.y >= 0.0 && cell.x < NoiseCells && cell.y < NoiseCells) {
            return texelFetch(Sampler1, ivec2(cell + 0.5), 0).rg;
        }
    }
    return vec2(fogged_vaporField(q, NoiseTime, wispScale), fogged_spotField(q, NoiseTime));
}
