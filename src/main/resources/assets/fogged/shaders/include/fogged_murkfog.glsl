// The murk's fog and fade curves, shared by every pass so their edges agree; the distances come from MurkFog.java.

// Vanilla's linear fog amount, 0 before start and 1 past end.
float fogged_linearFog(float dist, vec2 range) {
    return clamp((dist - range.x) / max(range.y - range.x, 1e-4), 0.0, 1.0);
}

// How much murk fog lies over a point dist blocks of murk away, as FogModifier's SPHERE fog draws it.
float fogged_murkFog(float dist, vec2 range) {
    return smoothstep(range.x, range.y, dist);
}

// How far a point is for the rim: the larger of its horizontal radius and its height off the camera.
float fogged_rimDist(vec3 rel) {
    return max(length(rel.xz), abs(rel.y));
}

// How much of the surface or its vapour is left at rimDist, 1 inside the fade and 0 past it.
float fogged_rimFade(float rimDist, vec2 fade) {
    return 1.0 - smoothstep(fade.x, fade.y, rimDist);
}
