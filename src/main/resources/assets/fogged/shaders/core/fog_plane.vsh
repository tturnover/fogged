#version 150

in vec3 Position;
in vec4 Color;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;
uniform vec3 WorldOffset;
uniform float LocalSurface;
uniform mat4 ShipLocal; // camera-relative world to a ship's own grid (x, z), for its rooms' surfaces

out vec4 vertexColor;
out vec2 worldXZ;
out vec2 noiseXZ;
out vec2 localXZ;
out vec3 relPos;

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);

    vertexColor = Color;
    // Camera-relative position: interpolates correctly, so the fragment shader can take a true
    // per-pixel distance (a per-vertex fog_distance would just average the far corners).
    relPos = Position;
    // Absolute world X/Z so the procedural foam pattern is anchored to the world, not the camera.
    worldXZ = Position.xz + WorldOffset.xz;
    // Where the surface's own pattern is read: over the ground, but across and up a standing side of a
    // ship room's surface (FogPlaneRenderer.shipSides, Color.b), or it would run down it in stripes.
    noiseXZ = worldXZ;
    localXZ = worldXZ;
    if (LocalSurface > 1.5 && LocalSurface < 2.5) {
        // A ship's: its spots and pixels on its own blocks, turned with it.
        localXZ = (ShipLocal * vec4(Position, 1.0)).xz;
        noiseXZ = localXZ;
    }
    if (LocalSurface > 1.5 && Color.b > 0.5) {
        noiseXZ = vec2(Position.x + Position.z + WorldOffset.x + WorldOffset.z, Position.y + WorldOffset.y);
    }
}
