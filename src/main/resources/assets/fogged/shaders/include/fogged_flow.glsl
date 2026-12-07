// The fog pouring down over a step in the murk's surface: on the standing side of the surface
// (fog_plane.fsh) and on the mist's sheets standing off it (fog_vapor.fsh), as liquid nitrogen's fog
// runs down over a pot's rim. Pure function of its parameters, so it can be imported anywhere.
//
// Drawn the way pixel art draws a waterfall, on the surface's own pixel grid:
// - columns of tone running unbroken from the top edge to the foot, of uneven widths -- a two-octave
//   noise across the side, cut into lit, dim and bare columns;
// - the columns leaning as they fall, a few pixels at most, neighbours together (the lean is a slow
//   noise across the side too), so each leaves the top on one pixel and lands at the foot on another;
// - highlight streaks of uneven length and spacing sliding down every column, each column at its own
//   speed, so it pours and never repeats in step.
//
// q: across the side and up it, in world blocks; down: how far down the side, 0 at its top edge and 1
// at its foot; ppb: the surface's pixels per block; time: seconds.
// Returns 0 on a bare column, FOGGED_FLOW_DIM on a dim one or a streak passing a bare one, and up to
// 1 on a lit column, brightest where a streak passes.

const float FOGGED_FLOW_LEAN = 3.0;        // the most pixels a column lands aside of where it left the top
const float FOGGED_FLOW_LEAN_SCALE = 9.0;  // pixels across over which the lean changes
const float FOGGED_FLOW_TONE_SCALE = 3.0;  // pixels across of the columns' tone noise
const float FOGGED_FLOW_SPEED_MIN = 0.8;   // blocks a second the slowest column's streaks fall
const float FOGGED_FLOW_SPEED_MAX = 2.4;   // and the fastest's
const float FOGGED_FLOW_DIM = 0.5;

float fogged_flowHash(float n) {
    return fract(sin(n * 91.345 + 3.17) * 47453.5453);
}

float fogged_flowHash2(float a, float b) {
    return fogged_flowHash(a * 157.31 + b * 1.618);
}

// Smooth value noise along a line, 0..1.
float fogged_flowNoise(float x) {
    float i = floor(x);
    float f = fract(x);
    return mix(fogged_flowHash(i), fogged_flowHash(i + 1.0), f * f * (3.0 - 2.0 * f));
}

float fogged_flowLines(vec2 q, float down, float ppb, float time) {
    float d = clamp(down, 0.0, 1.0);
    float px = floor(q.x * ppb);
    float py = floor(q.y * ppb); // pixel rows, counted up

    // Lean: the whole neighbourhood shifts together, a pixel at a time on the way down.
    float lean = (fogged_flowNoise(px / FOGGED_FLOW_LEAN_SCALE + 71.0) * 2.0 - 1.0) * FOGGED_FLOW_LEAN;
    float col = px - floor(lean * d + 0.5);

    // Tone: lit, dim or bare columns of uneven width.
    float n = fogged_flowNoise(col / FOGGED_FLOW_TONE_SCALE) * 0.65
            + fogged_flowNoise(col / (FOGGED_FLOW_TONE_SCALE * 0.37) + 19.0) * 0.35;
    float tone = n > 0.58 ? 0.8 : (n > 0.44 ? FOGGED_FLOW_DIM : 0.0);

    // Streaks: each column its own speed and phase; along it, cells of uneven length, most holding one
    // streak of uneven length at their head.
    float speed = mix(FOGGED_FLOW_SPEED_MIN, FOGGED_FLOW_SPEED_MAX, fogged_flowHash(col + 5.0));
    float u = py + floor(time * speed * ppb) + fogged_flowHash(col + 11.0) * 97.0;
    float cellLen = 5.0 + floor(fogged_flowHash(col + 23.0) * 9.0);
    float cell = floor(u / cellLen);
    float at = u - cell * cellLen;
    float h = fogged_flowHash2(col, cell);
    float len = 1.0 + floor(h * (cellLen - 2.0));
    bool streak = h > 0.25 && at < len;

    if (streak) {
        return tone > 0.0 ? 1.0 : FOGGED_FLOW_DIM;
    }
    return tone;
}
