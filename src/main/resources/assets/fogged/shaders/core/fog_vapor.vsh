#version 150

in vec3 Position;
in vec2 UV0;
in vec4 Color;

uniform mat4 ModelViewMat;
uniform mat4 ProjMat;
uniform vec3 WorldOffset;

out vec4 vertexColor;
out vec2 worldXZ;
out vec3 relPos;
out vec2 blockUV; // a room sheet's place in its block (FogVapor.roomSheets)

void main() {
    gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);

    vertexColor = Color;
    blockUV = UV0;
    // Camera-relative position for a true per-pixel fog/rim distance in the fragment shader.
    relPos = Position;
    // Absolute world X/Z so the wisp noise is anchored to the world (drifts, doesn't swim with camera).
    worldXZ = Position.xz + WorldOffset.xz;
    if (Color.g > 0.5 && Color.g < 0.7) {
        // A standing sheet, off the side of a room's surface (FogVapor.roomSheets): its noise across and
        // up it, or the whole height of it would take one value and stand in stripes.
        worldXZ = vec2(Position.x + Position.z + WorldOffset.x + WorldOffset.z, Position.y + WorldOffset.y);
    }
}
