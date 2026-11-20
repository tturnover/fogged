// The columns a sealed room's air runs up through the murk's surface in (RoomColumns): how many blocks
// of room air run down from the murk's top layer at a block column, 0 where it holds none. Needs
// Sampler2 (the texture) and ColumnInfo (its corner in this shader's XZ frame, and its edge in blocks,
// 0 when nothing is cut) declared by the includer.
float fogged_columnDepth(vec2 xz) {
    if (ColumnInfo.z <= 0.0) {
        return 0.0;
    }
    vec2 c = floor(xz - ColumnInfo.xy);
    if (c.x < 0.0 || c.y < 0.0 || c.x >= ColumnInfo.z || c.y >= ColumnInfo.z) {
        return 0.0;
    }
    return floor(texelFetch(Sampler2, ivec2(c), 0).r * 255.0 + 0.5);
}
