#version 300 es
// Amepaper — rain on glass (v2, tuned against Rain Paper).
// The wallpaper is seen through wet glass: softly blurred, covered in small irregular droplets
// that act as lenses (sharp, upside-down view of the picture, dark outline, bright highlight),
// plus drips that slide down and leave clear, dotted trails.
precision highp float;

in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uTexA;   // sharp image
uniform sampler2D uMidA;   // lightly blurred copy
uniform sampler2D uFogA;   // heavily blurred copy (also fills letterbox bars)
uniform vec4 uRectA;       // image rect on screen (x0, y0, x1, y1), 0..1, top-left origin
uniform vec4 uCoverA;      // rect where the image would cover the screen
uniform vec4 uFxA;         // x brightness, y vignette, z grayscale, w rain visibility
uniform vec4 uLookA;       // x frost, y frost strip at the top (>= 1 = whole screen), z strip at the bottom, w pop
uniform vec4 uShadeA;      // x widget shade top, y shade bottom, z reach, w depth blur
uniform vec4 uMoveA;       // x drift on, y light specks, z per-picture seed
uniform vec4 uFilmA;       // x grade (0 none, 1 warm, 2 teal & orange, 3 noir, 4 faded), y grain, z light leaks, w time-of-day tint on
uniform vec4 uAmbA;        // x falling amount, y kind (0 cherry blossoms, 1 autumn leaves), z fireflies, w tilt parallax

uniform sampler2D uTexB;
uniform sampler2D uMidB;
uniform sampler2D uFogB;
uniform vec4 uRectB;
uniform vec4 uCoverB;
uniform vec4 uFxB;
uniform vec4 uLookB;
uniform vec4 uShadeB;
uniform vec4 uMoveB;
uniform vec4 uFilmB;
uniform vec4 uAmbB;
uniform float uMix;        // 0 = layer A, 1 = layer B

uniform vec2 uRes;         // surface size, px
uniform vec3 uFallPh;      // falling-rain scroll per depth layer (wrapped on the CPU, seamless)
uniform vec3 uDriftPh;     // slow drift phases (wrapped on the CPU, seamless)
uniform float uClock;      // real seconds, for the light specks
uniform vec2 uSwayPh;      // faster phases for sway, spin and blinking (wrapped on the CPU, seamless)
uniform vec2 uPetalPh;     // falling petals/leaves scroll, in cells (wrapped on the CPU, seamless)
uniform vec2 uTilt;        // phone tilt, -1..1, smoothed
uniform vec4 uDay;         // time-of-day tint: rgb multiplier, saturation
uniform float uTime;       // seconds (already multiplied by speed)
uniform float uRain;       // sliding drops 0..1
uniform float uDrops;      // droplets on the glass 0..1
uniform float uSize;       // drop size multiplier
uniform float uFog;        // glass blur 0..1
uniform float uRefr;       // refraction 0..1
uniform float uTrail;      // how clear the trails are 0..1
uniform float uImpact;     // raindrops hitting the glass 0..1
uniform float uFall;       // rain falling outside the window 0..1

#define TAU 6.28318530718

// Hash without sine (Dave Hoskins, MIT)
float h11(float p) { p = fract(p * 0.1031); p *= p + 33.33; p *= p + p; return fract(p); }
float h21(vec2 p) { vec3 p3 = fract(vec3(p.xyx) * 0.1031); p3 += dot(p3, p3.yzx + 33.33); return fract((p3.x + p3.y) * p3.z); }
vec2 h22(vec2 p) { vec3 p3 = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973)); p3 += dot(p3, p3.yzx + 33.33); return fract((p3.xx + p3.yz) * p3.zy); }

// e = offset from the drop's centre in (shape-corrected) radii, m = coverage,
// r = radius in screen-height units
struct Drop { vec2 e; float m; float r; };

Drop noDrop() { Drop d; d.e = vec2(0.0); d.m = 0.0; d.r = 0.0; return d; }

// Distance in radii to an irregular, slightly bottom-heavy droplet outline.
float blob(vec2 off, float r, vec2 h) {
    float ang = (h.x - 0.5) * 1.2;                       // slight random tilt
    float ca = cos(ang);
    float sa = sin(ang);
    vec2 o = vec2(ca * off.x - sa * off.y, sa * off.x + ca * off.y);
    o.x *= mix(0.8, 1.2, h.y);                           // some wider, some narrower
    o.y *= o.y > 0.0 ? 0.85 : 1.12;                      // water gathers at the bottom
    float a = atan(o.y, o.x);
    float wob = 1.0 + 0.07 * sin(2.0 * a + h.x * TAU) + 0.05 * sin(3.0 * a + h.y * TAU) + 0.025 * sin(5.0 * a + h.x * 17.0);
    return length(o) / (r * wob);
}

// Two droplets that touched and merged: smooth union of two blobs.
float blob2(vec2 off, float r, vec2 h, out vec2 eOff) {
    float d1 = blob(off, r, h);
    eOff = off;
    if (h.y > 0.45) return d1;
    float a = h.x * TAU;
    vec2 lobe = vec2(cos(a), sin(a) * 0.6 + 0.4) * r * 0.95;
    float r2 = r * mix(0.45, 0.75, h.y * 2.0);
    float d2 = blob(off - lobe, r2, h.yx);
    float k = 0.25;
    float hh = clamp(0.5 + 0.5 * (d2 - d1) / k, 0.0, 1.0);
    float d = mix(d2, d1, hh) - k * hh * (1.0 - hh);
    if (d2 < d1) eOff = (off - lobe) * (r / r2);
    return d;
}

Drop makeDrop(vec2 off, float d, float r, float scale) {
    Drop dr;
    float len = max(length(off), 1e-5);
    dr.e = off / len * d;
    float rpx = r / scale * uRes.y;
    float aa = clamp(1.5 / max(rpx, 1.0), 0.03, 0.5);
    // the tiniest droplets fade out as they shrink below ~1.5 px, so they never flicker or pop
    dr.m = (1.0 - smoothstep(1.0 - aa, 1.0, d)) * smoothstep(0.45, 1.5, rpx);
    dr.r = r / scale;
    return dr;
}

// Droplets sitting on the glass. Each grid is rotated so no rows show. A droplet lands, slowly
// evaporates (shrinking the whole time), and dries up; heavier ones creep down a little first.
// Nothing stays put for long: every droplet is gone within roughly 7–35 seconds.
Drop droplets(vec2 b, float S, float ang, float t, float density, float seed, float creep) {
    float ca = cos(ang);
    float sa = sin(ang);
    vec2 q = vec2(ca * b.x - sa * b.y, sa * b.x + ca * b.y) * S;
    vec2 id = floor(q);
    vec2 f = fract(q) - 0.5;
    float n = h21(id + seed * 1.7 + 3.1);
    if (n > density) return noDrop();
    float rate = 0.028 + 0.07 * h21(id + seed + 5.3);
    float p = t * rate + n * 7.0;
    float k = floor(p);
    float life = p - k;
    vec2 h = h22(id + seed + k * 3.17);
    vec2 h3 = h22(id + seed + k * 5.91 + 2.0);
    float age = life / rate;                                   // seconds since it landed
    float pop = smoothstep(0.0, 0.12, age);
    float wob = 1.0 + 0.15 * exp(-age * 14.0) * sin(age * 55.0);
    float fade = 1.0 - smoothstep(0.5, 1.0, life);              // dries up gently over the second half
    if (fade < 0.01) return noDrop();
    float evap = mix(1.0, 0.65, smoothstep(0.1, 1.0, life));    // keeps shrinking as it evaporates
    float size0 = 0.07 + 0.145 * h.x * h.x;
    float r = size0 * (0.4 + 0.6 * pop) * wob * evap * mix(0.45, 1.0, fade);

    // creeping droplets: start a bit higher and slide slowly down (eased), in screen-down direction
    float moves = step(1.0 - creep * 0.45, h3.x) * step(size0, 0.14);
    float dist = moves * mix(0.12, 0.24, h3.y);
    float slide = smoothstep(0.2, 0.95, life);
    slide = slide * slide * (3.0 - 2.0 * slide);
    vec2 down = vec2(-sa, ca);                                  // screen-down, in this grid's rotated space
    vec2 c = (h - 0.5) * mix(0.22, 0.12, moves) + down * dist * (slide - 0.5);

    vec2 off = f - c;
    vec2 offW = vec2(ca * off.x + sa * off.y, -sa * off.x + ca * off.y);   // gravity still points down
    vec2 eOff;
    float d = blob2(offW, r, h22(id + seed + 11.0 + k), eOff);
    if (d > 1.2) return noDrop();
    Drop dr = makeDrop(eOff, d, r, S);
    // ease in on landing and melt away at the end, so nothing blinks in or out
    dr.m *= smoothstep(0.0, 0.05, age) * smoothstep(0.0, 0.35, fade);
    return dr;
}

// Raindrops hitting the glass: a drop lands at a random spot, pops in with a wobble,
// throws out a few tiny droplets and a quick ripple, then slowly dries up.
Drop impacts(vec2 b, float S, float t, float amount, float seed, out vec3 ring) {
    ring = vec3(0.0);
    vec2 q = b * S;
    vec2 id = floor(q);
    vec2 f = fract(q) - 0.5;
    float n = h21(id + seed);
    if (n > amount) return noDrop();
    float rate = mix(0.05, 0.14, h21(id + seed + 2.7));
    float p = t * rate + n * 11.0;
    float k = floor(p);
    float life = p - k;
    float age = life / rate;
    vec2 h = h22(id + k * 1.73 + seed);
    vec2 h2 = h22(id + k * 2.31 + seed + 4.0);
    vec2 c = (h - 0.5) * 0.12;
    float r0 = mix(0.09, 0.15, h2.x);
    float pop = smoothstep(0.0, 0.07, age);
    float wob = 1.0 + 0.22 * exp(-age * 12.0) * sin(age * 70.0);
    float fade = 1.0 - smoothstep(0.55, 1.0, life);
    float evap = mix(1.0, 0.55, smoothstep(0.15, 1.0, life));
    float r = r0 * (0.35 + 0.65 * pop) * wob * evap * mix(0.3, 1.0, fade);
    vec2 off = f - c;

    if (age < 0.35) {
        float R = r0 * (1.0 + age * 5.0);
        float w = r0 * 0.4;
        float len = length(off);
        float a = 1.0 - age / 0.35;
        float band = 1.0 - smoothstep(0.0, w, abs(len - R));
        ring = vec3(off / max(len, 1e-4), band * a * a);
    }

    Drop best = noDrop();
    if (fade > 0.02) {
        vec2 eOff;
        float d = blob2(off, r, h2, eOff);
        if (d < 1.2) {
            best = makeDrop(eOff, d, r, S);
            best.m *= smoothstep(0.0, 0.35, fade);
        }
    }
    float fly = smoothstep(0.0, 0.05, age);
    for (int i = 0; i < 5; i++) {
        float fi = float(i);
        vec2 hs = h22(id + k * 5.1 + fi * 13.7 + seed);
        if (hs.y < 0.3) continue;
        float a = hs.x * TAU;
        float dist = r0 * mix(1.5, 2.5, hs.y) * fly;
        vec2 sc = c + vec2(cos(a), sin(a)) * dist;
        float sr = r0 * mix(0.14, 0.28, fract(hs.x * 7.0 + hs.y)) * fly
            * (1.0 - smoothstep(0.1, 0.6, life + hs.y * 0.15));      // spray beads dry up first
        if (sr < 0.003) continue;
        vec2 so = f - sc;
        float sd = blob(so, sr, hs);
        if (sd < 1.2) {
            Drop sp = makeDrop(so, sd, sr, S);
            if (sp.m > best.m) best = sp;
        }
    }
    return best;
}

// Rain falling outside the window: thin slanted streaks at three depths.
float fallingRain(vec2 b, float t, float amount) {
    float acc = 0.0;
    for (int i = 0; i < 3; i++) {
        float fi = float(i);
        float depth = fi / 2.0;
        vec2 p = b;
        p.x += p.y * 0.14;
        float cols = mix(14.0, 34.0, depth);
        float rows = mix(1.4, 2.6, depth);
        float col = floor(p.x * cols);
        float ph = i == 0 ? uFallPh.x : (i == 1 ? uFallPh.y : uFallPh.z);
        vec2 q = vec2(p.x * cols, p.y * rows - ph + h11(col + fi * 31.0) * 10.0);
        vec2 id = floor(q);
        vec2 f = fract(q);
        id.y = mod(id.y, 4096.0);                // matches the CPU wrap, so it's seamless
        float h = h21(id + fi * 7.3);
        if (h > amount) continue;
        vec2 hh = h22(id + fi * 3.1);
        float x = 0.2 + 0.6 * hh.x;
        float len = mix(0.25, 0.55, hh.y);
        float y0 = (1.0 - len) * fract(h * 13.0);
        float px = abs(f.x - x) / cols * uRes.y;
        float wpx = mix(1.4, 0.8, depth);
        float line = 1.0 - smoothstep(wpx * 0.5, wpx * 0.5 + 1.0, px);
        float along = (f.y - y0) / len;
        float seg = step(0.0, along) * step(along, 1.0) * smoothstep(0.0, 0.7, along);
        acc += line * seg * mix(0.2, 0.09, depth);
    }
    return acc;
}

// Drips sliding down with a stick–slip motion. Trails are fixed to the glass and fade.
Drop sliding(vec2 b, float S, float t, float amount, float seed, out float trail, out Drop tdrop) {
    trail = 0.0;
    tdrop = noDrop();
    vec2 q = b * S;
    const float W = 0.34;
    float col = floor(q.x / W);
    float hc = h11(col * 7.13 + seed);
    if (hc > amount) return noDrop();
    float hc2 = h11(col * 3.71 + seed + 11.0);
    float hc3 = h11(col * 1.93 + seed + 23.0);
    float H = mix(1.9, 3.0, h11(col * 5.37 + seed + 41.0));
    float v = mix(0.25, 0.65, hc2);
    float rate = mix(0.15, 0.5, hc3);
    float P = v * (t + 0.9 * sin(TAU * rate * t + hc * TAU) / (TAU * rate)) + hc * 13.0;
    float yl = q.y - P;
    float cj = floor(yl / H);
    float fy = yl - cj * H;
    vec2 hj = h22(vec2(col, cj) + seed);
    if (h21(vec2(cj, col) + seed + 5.0) > 0.7) return noDrop();
    float r = mix(0.035, 0.06, hj.x);
    float yc = H * mix(0.6, 0.88, hj.y);
    float baseX = (col + 0.5) * W + (h11(cj * 2.9 + col + seed) - 0.5) * W * 0.48;
    float xc = baseX + 0.016 * sin(q.y * 7.0 + hc * TAU) + 0.008 * sin(q.y * 19.0 + hj.y * TAU);

    // teardrop: round bottom, tail tapering upward
    vec2 off = vec2(q.x - xc, fy - yc);
    float up = 1.0 - smoothstep(-r * 2.2, 0.0, off.y);           // 0 at centre, 1 high on the tail
    float wx = r * mix(1.0, 0.45, up);
    float wy = off.y < 0.0 ? r * 2.0 : r * 0.95;
    vec2 e = vec2(off.x / wx, off.y / wy);
    float d = length(e);
    Drop dr;
    dr.e = e;
    float aa = clamp(1.5 / max(r / S * uRes.y, 1.0), 0.03, 0.5);
    dr.m = 1.0 - smoothstep(1.0 - aa, 1.0, d);
    dr.r = r / S;

    // the wet trail above the drip
    float above = yc - fy;
    float L = mix(0.6, 1.4, hj.y);
    float tr = step(0.0, above) * exp(-above / L) * smoothstep(0.0, 0.3 * H, fy);
    float tw = r * mix(0.35, 0.65, tr);
    trail = tr * (1.0 - smoothstep(tw * 0.5, tw, abs(q.x - xc)));

    // tiny beads left in the trail
    const float TH = 0.075;
    float ty = q.y / TH;
    float tid = floor(ty);
    float tfy = fract(ty) - 0.5;
    float th2 = h21(vec2(tid, col) + seed + 9.0);
    float tjx = (h11(tid * 3.1 + col * 1.7 + seed) - 0.5) * r * 0.7;
    float tr2 = r * mix(0.18, 0.4, th2) * sqrt(tr) * step(0.35, th2) * step(r * 1.4, above);
    if (tr2 > 0.002) {
        vec2 toff = vec2(q.x - xc - tjx, tfy * TH);
        float td = blob(toff, tr2, h22(vec2(tid, col) + 3.0));
        tdrop = makeDrop(toff, td, tr2, S);
    }
    return dr;
}

void pick(inout Drop best, Drop d) {
    if (d.m > best.m) best = d;
}

// Glass blur: 0 = sharp, 0.5 = light blur, 1 = heavy blur.
vec3 glass(sampler2D tex, sampler2D mid, sampler2D fog, vec2 uv, float blur) {
    vec3 s = textureLod(tex, uv, 0.0).rgb;
    if (blur <= 0.002) return s;
    vec3 m = texture(mid, uv).rgb;
    if (blur < 0.5) return mix(s, m, blur * 2.0);
    return mix(m, texture(fog, uv).rgb, (blur - 0.5) * 2.0);
}

vec3 sampleImage(sampler2D tex, sampler2D mid, sampler2D fog, vec4 rect, vec4 cover, vec2 p, float blur) {
    vec2 uv = (p - rect.xy) / max(rect.zw - rect.xy, vec2(1e-5));
    float inside = step(0.0, uv.x) * step(0.0, uv.y) * step(uv.x, 1.0) * step(uv.y, 1.0);
    vec3 img = glass(tex, mid, fog, clamp(uv, 0.0, 1.0), blur);
    if (inside > 0.5) return img;
    vec2 cuv = clamp((p - cover.xy) / max(cover.zw - cover.xy, vec2(1e-5)), 0.0, 1.0);
    return texture(fog, cuv).rgb * 0.6;
}

vec3 applyFx(vec3 c, vec2 s, vec4 fx) {
    float g = dot(c, vec3(0.299, 0.587, 0.114));
    c = mix(c, vec3(g), fx.z);
    vec2 v = (s - 0.5) * 2.0;
    c *= 1.0 - fx.y * smoothstep(0.35, 1.5, length(v));
    return c * fx.x;
}

// ---------------------------------------------------------------- looks (work with or without rain)

// Slow zoom-and-pan behind the glass (Ken Burns). Always zoomed in a little, so no edges show.
vec2 drift(vec2 s, float on, float seed) {
    if (on < 0.5) return s;
    float z = 1.065 + 0.045 * sin(uDriftPh.x + seed * 6.0);
    vec2 pan = vec2(sin(uDriftPh.y + seed * 3.0), sin(uDriftPh.z + seed * 5.0)) * 0.5 * (1.0 - 1.0 / z);
    return 0.5 + (s - 0.5) / z + pan;
}

// Where the frost is: the whole screen, or soft strips at the top and/or bottom behind the widgets.
float frostMask(vec2 s, float top, float bottom) {
    if (top >= 0.999) return 1.0;
    float f = 0.035;
    float m = top > 0.001 ? 1.0 - smoothstep(top - f, top + f, s.y) : 0.0;
    if (bottom > 0.001) m = max(m, smoothstep(1.0 - bottom - f, 1.0 - bottom + f, s.y));
    return m;
}

// Vibrance (lifts dull colours more than bright ones) and a gentle S-curve.
vec3 popColor(vec3 c, float p) {
    float l = dot(c, vec3(0.299, 0.587, 0.114));
    float sat = max(c.r, max(c.g, c.b)) - min(c.r, min(c.g, c.b));
    c = clamp(mix(vec3(l), c, 1.0 + p * 0.75 * (1.0 - sat)), 0.0, 1.0);
    return mix(c, c * c * (3.0 - 2.0 * c), p * 0.45);
}

// Soft bokeh lights drifting slowly upward, tinted by the picture.
vec3 specks(vec2 s, float amt, float seed, vec3 tint) {
    float aspect = uRes.x / uRes.y;
    vec2 b = vec2(s.x * aspect, s.y);
    float acc = 0.0;
    for (int i = 0; i < 2; i++) {
        float fi = float(i);
        float S = mix(3.0, 5.2, fi);
        vec2 q = b * S + vec2(fi * 0.37, fi * 0.61);
        vec2 id = floor(q);
        vec2 f = fract(q);
        float n = h21(id + seed * 3.1 + fi * 13.0);
        if (n > 0.08 + amt * 0.85) continue;
        float rate = 0.05 + 0.05 * h21(id + 7.0 + fi + seed);
        float p = uClock * rate + n * 5.0;
        float k = floor(p);
        float life = p - k;
        vec2 h = h22(id + k * 3.1 + fi * 5.0 + seed);
        vec2 c = 0.3 + 0.4 * h;
        c.y -= (life - 0.5) * 0.22;                               // rises
        c.x += sin(life * TAU + h.x * 6.0) * 0.04;                 // sways
        float r = mix(0.1, 0.2, h.y) * (1.0 - fi * 0.35);
        float d = length(f - c);
        float disk = 1.0 - smoothstep(r * 0.8, r, d);
        float rim = smoothstep(r * 0.55, r * 0.95, d) * disk;
        float glow = exp(-d * d / (r * r * 1.8)) * 0.35;
        float a = sin(3.14159 * life);
        acc += (disk * 0.5 + rim * 0.3 + glow) * a * a * (0.65 + 0.35 * fi);
    }
    return acc * tint * 0.42;
}

// Cherry blossom petals or autumn leaves drifting down outside, tumbling as they fall.
// Returns premultiplied colour and coverage.
vec4 falling(vec2 s, float amt, float kind, float seed) {
    float aspect = uRes.x / uRes.y;
    vec2 b = vec2(s.x * aspect, s.y);
    vec4 acc = vec4(0.0);
    for (int i = 0; i < 2; i++) {
        float fi = float(i);
        float S = mix(4.6, 7.6, fi);
        float ph = i == 0 ? uPetalPh.x : uPetalPh.y;
        vec2 q = vec2(b.x * S + ph * 0.25 + fi * 0.5, b.y * S - ph + fi * 0.3);
        vec2 id = floor(q);
        vec2 f = fract(q) - 0.5;
        vec2 idm = vec2(mod(id.x, 1024.0), mod(id.y, 4096.0));   // matches the CPU wrap
        float n = h21(idm + seed * 5.0 + fi * 17.0);
        if (n > amt * 0.7) continue;
        vec2 h = h22(idm + fi * 3.0 + 1.7);
        vec2 c = (h - 0.5) * 0.2;
        c.x += sin(uSwayPh.x + h.y * TAU) * 0.1;                  // sways side to side
        vec2 o = f - c;
        float ang = (h.x > 0.5 ? uSwayPh.y : -uSwayPh.y) + h.x * TAU;
        float ca = cos(ang);
        float sa = sin(ang);
        o = vec2(ca * o.x - sa * o.y, sa * o.x + ca * o.y);
        o.x /= 0.3 + 0.7 * abs(cos(uSwayPh.x + h.y * 9.0));      // tumbles
        float r = mix(0.19, 0.27, h.y);
        float a;
        vec3 col;
        if (kind < 0.5) {
            // petal: a soft oval with the little notch at its tip
            float e = length(o / vec2(0.6, 1.0)) / r;
            float notch = length(o - vec2(0.0, -r * 1.02)) / (r * 0.3);
            a = (1.0 - smoothstep(0.82, 1.0, e)) * smoothstep(0.85, 1.15, notch);
            col = mix(vec3(1.0, 0.9, 0.93), vec3(0.96, 0.6, 0.72), smoothstep(0.1, 1.0, e));
        } else {
            // leaf: pointed at both ends, with a darker middle vein
            float y = o.y / r;
            float w = 0.5 * r * max(1.0 - y * y, 0.0);
            a = (1.0 - smoothstep(0.75, 1.0, abs(o.x) / max(w, 1e-4))) * step(abs(y), 1.0);
            vec3 c1 = h.x < 0.33 ? vec3(0.93, 0.48, 0.12) : (h.x < 0.66 ? vec3(0.78, 0.2, 0.09) : vec3(0.95, 0.73, 0.2));
            col = mix(c1, c1 * 0.55, (1.0 - smoothstep(0.0, 0.06 * r, abs(o.x))) * 0.6);
        }
        a *= 0.92 - fi * 0.3;                                     // the farther layer is lighter
        acc += vec4(col * a, a) * (1.0 - acc.a);
    }
    return acc;
}

// Fireflies wandering and blinking.
vec3 fireflies(vec2 s, float amt, float seed) {
    float aspect = uRes.x / uRes.y;
    vec2 b = vec2(s.x * aspect, s.y);
    vec3 acc = vec3(0.0);
    for (int i = 0; i < 2; i++) {
        float fi = float(i);
        vec2 q = b * mix(3.6, 5.8, fi) + fi * 0.43;
        vec2 id = floor(q);
        vec2 f = fract(q);
        if (h21(id + seed * 7.0 + 3.3 + fi * 11.0) > amt * 0.9) continue;
        vec2 h = h22(id + 9.1 + fi * 4.0);
        vec2 c = 0.5 + vec2(sin(uSwayPh.x + h.x * TAU), sin(2.0 * uSwayPh.y + h.y * TAU)) * 0.3;
        float d = length(f - c);
        float blink = pow(max(0.0, sin(3.0 * uSwayPh.y + h.x * 20.0)), 3.0);
        float g = exp(-d * d / 0.009) * 0.5 + exp(-d * d / 0.0007);
        acc += vec3(0.85, 1.0, 0.45) * g * (0.25 + 0.75 * blink) * (1.0 - fi * 0.35);
    }
    return acc * 0.85;
}

// Film colour grades.
vec3 grade(vec3 c, float g) {
    if (g < 0.5) return c;
    float l = dot(c, vec3(0.299, 0.587, 0.114));
    if (g < 1.5) {                       // warm film
        c = c * vec3(1.07, 1.0, 0.88) + vec3(0.025, 0.012, 0.0);
    } else if (g < 2.5) {                // teal & orange: teal shadows, orange highlights
        c += vec3(-0.04, 0.05, 0.08) * (1.0 - l) + vec3(0.09, 0.03, -0.07) * l;
        c = mix(vec3(l), c, 1.12);
    } else if (g < 3.5) {                // noir
        float m = smoothstep(0.03, 0.97, l);
        m = mix(m, m * m * (3.0 - 2.0 * m), 0.7);
        c = vec3(m) * vec3(1.0, 0.99, 0.96);
    } else {                             // faded
        c = mix(vec3(l), c, 0.75) * 0.86 + vec3(0.09, 0.085, 0.07);
    }
    return clamp(c, 0.0, 1.0);
}

// Soft warm light leaks drifting slowly along the edges.
vec3 leaks(vec2 s, float amt, float seed) {
    float aspect = uRes.x / uRes.y;
    vec2 b = vec2(s.x * aspect, s.y);
    vec2 p1 = vec2((0.02 + 0.12 * sin(uDriftPh.x + seed * 6.0)) * aspect, 0.18 + 0.22 * sin(uDriftPh.y + seed * 3.0));
    vec2 p2 = vec2((0.98 + 0.1 * sin(uDriftPh.z + 1.0)) * aspect, 0.78 + 0.18 * sin(uDriftPh.x + seed * 4.0 + 2.0));
    float a1 = exp(-dot(b - p1, b - p1) / 0.07);
    float a2 = exp(-dot(b - p2, b - p2) / 0.09);
    return (vec3(1.0, 0.45, 0.15) * a1 + vec3(1.0, 0.28, 0.38) * a2 * 0.8) * amt * 0.6;
}

vec3 shade(sampler2D tex, sampler2D mid, sampler2D fog, vec4 rect, vec4 cover, vec4 fx, vec4 look, vec4 shd, vec4 mv,
           vec4 film, vec4 amb, vec2 s, Drop best, vec2 disp, float clearAmt, vec2 ringDisp, float ringAmt, float fall) {
    float vis = fx.w;
    vec2 si = drift(s, mv.x, mv.z);                       // where the picture is seen behind the glass
    if (amb.w > 0.001) {
        // tilt parallax: the scene shifts a little behind the glass as the phone tilts
        float pz = 1.0 + 0.07 * amb.w;
        si = 0.5 + (si - 0.5) / pz + clamp(uTilt, -1.0, 1.0) * 0.03 * amb.w;
    }

    // Frosted glass scatters light: every point sees a slightly different spot of the scene, blurred
    // and a little milky. Water makes frosted glass see-through, so drops and their trails stay clear.
    float fmask = frostMask(s, look.y, look.z);
    float fr = look.x * fmask * (1.0 - clearAmt);
    float fe = pow(fr, 0.6);
    vec2 sp = si + ringDisp * vis;
    if (fr > 0.001) {
        vec2 px = floor(s * uRes);
        vec2 fine = h22(px * 1.37 + 11.0) - 0.5;              // per-pixel grit
        vec2 grain = h22(floor(s * uRes / 3.0) + 5.0) - 0.5;  // coarser etching
        sp += (fine * 0.55 + grain * 0.9) * (2.0 + 6.0 * fe) * fe / uRes;
    }
    // depth blur: the middle stays sharp, the top and bottom soften (tilt-shift)
    float dep = shd.w * smoothstep(0.1, 0.5, abs(s.y - 0.52));
    float blur = max(max(uFog * vis * (1.0 - clearAmt), fe * 0.85), dep * 0.9);
    vec2 spc = clamp(sp, vec2(0.0), vec2(1.0));
    vec3 base = sampleImage(tex, mid, fog, rect, cover, spc, blur);
    // pop, part 1: clarity (local contrast against the softened copy)
    if (look.w > 0.001 && blur < 0.6) {
        // wide radius (between the soft and foggy copies) lifts depth without edge halos
        vec3 soft = sampleImage(tex, mid, fog, rect, cover, spc, 0.75);
        vec3 d = base - soft;
        base = max(base + look.w * 0.5 * (1.0 - blur * 1.6) * d / (1.0 + 2.5 * abs(d)), 0.0);
    }
    if (fr > 0.001) {
        base = mix(base, base * 0.8 + vec3(0.15, 0.155, 0.165), fr * 0.6);      // milky, slightly cool
        base += (h21(floor(s * uRes) + 3.7) - 0.5) * 0.05 * fr;                 // frosty sparkle
    }
    // outside the window: falling petals/leaves and fireflies (frost softens them)
    if (amb.x > 0.001) {
        vec4 pl = falling(s + clamp(uTilt, -1.0, 1.0) * 0.012 * amb.w, amb.x, amb.y, mv.z);
        base = base * (1.0 - pl.a * (1.0 - fr * 0.6)) + pl.rgb * (1.0 - fr * 0.6);
    }
    if (amb.z > 0.001) base += fireflies(s, amb.z, mv.z) * (1.0 - fr * 0.5);
    if (look.x > 0.001 && look.y < 0.999) {
        // a faint bright edge where a frosted strip meets clear glass
        float ey = look.y > 0.001 ? exp(-pow((s.y - look.y) * uRes.y / 2.0, 2.0)) : 0.0;
        float eb = look.z > 0.001 ? exp(-pow((s.y - 1.0 + look.z) * uRes.y / 2.0, 2.0)) : 0.0;
        base += vec3(max(ey, eb) * 0.07 * look.x);
    }
    base += vec3(0.9, 0.93, 1.0) * fall * vis;
    base *= 1.0 + ringAmt * 0.12 * vis;
    float m = best.m * vis;
    if (m > 0.001) {
        // inside a drop the picture is sharp (it's a lens focused on the scene)
        vec3 refr = sampleImage(tex, mid, fog, rect, cover, clamp(si + disp, vec2(0.0), vec2(1.0)), 0.0);
        float nd = clamp(length(best.e), 0.0, 1.0);
        float hgt = sqrt(max(0.0, 1.0 - nd * nd));
        vec3 N = normalize(vec3(best.e * 1.25, hgt + 0.1));
        vec3 L = normalize(vec3(-0.3, -0.8, 0.9));                 // light from above (y points down)
        vec3 Hh = normalize(L + vec3(0.0, 0.0, 1.0));
        float spec = pow(max(dot(N, Hh), 0.0), 120.0);
        float rim = smoothstep(0.3, 1.0, nd);
        vec3 c = refr * (1.0 - rim * (0.62 + 0.2 * clamp(best.e.y + 0.3, 0.0, 1.0)));
        // light focused through the drop brightens its lower inside
        float caustic = (1.0 - smoothstep(0.0, 0.5, length(best.e - vec2(0.1, 0.45)))) * 0.12;
        c += refr * caustic;
        c += spec * 0.45;
        base = mix(base, c, m);
    }
    base = applyFx(base, s, fx);
    // pop, part 2: vibrance and contrast
    if (look.w > 0.001) base = popColor(base, look.w);
    if (mv.y > 0.001) {
        vec3 scene = sampleImage(tex, mid, fog, rect, cover, si, 1.0);
        vec3 tint = mix(vec3(1.0, 0.93, 0.8), scene * 1.4 + 0.3, 0.45);
        base += specks(s, mv.y, mv.z, tint) * (1.0 - fr * 0.5);
    }
    // time of day: warmer around sunset, cooler and dimmer at night
    if (film.w > 0.5) {
        float l = dot(base, vec3(0.299, 0.587, 0.114));
        base = mix(vec3(l), base, uDay.w) * uDay.rgb;
    }
    base = grade(base, film.x);
    if (film.z > 0.001) base = 1.0 - (1.0 - base) * (1.0 - leaks(s, film.z, mv.z));
    // widget shade: a soft darkening behind the clock and widgets at the top (and bottom)
    float gt = clamp(1.0 - s.y / max(shd.z, 0.02), 0.0, 1.0);
    float gb = clamp(1.0 - (1.0 - s.y) / max(shd.z * 0.8, 0.02), 0.0, 1.0);
    float dark = max(shd.x * gt * gt * (3.0 - 2.0 * gt), shd.y * gb * gb * (3.0 - 2.0 * gb));
    base *= 1.0 - 0.82 * dark;
    if (film.y > 0.001) {
        // film grain, strongest in the midtones (moves when the wallpaper animates)
        float l = dot(base, vec3(0.299, 0.587, 0.114));
        float g = h21(floor(s * uRes / 1.5) + floor(uClock * 24.0) * 7.31) - 0.5;
        base += g * 0.14 * film.y * (1.0 - abs(l - 0.5) * 1.3);
    }
    return base;
}

void main() {
    vec2 s = vec2(vUv.x, 1.0 - vUv.y);
    float aspect = uRes.x / uRes.y;
    vec2 b = vec2(s.x * aspect, s.y);   // screen-height units
    float t = uTime;
    float size = max(uSize, 0.2);

    Drop best = noDrop();
    float trail = 0.0;

    if (uRain > 0.001) {
        float tr1; float tr2;
        Drop td1; Drop td2;
        Drop d1 = sliding(b, 5.0 / size, t, uRain, 0.0, tr1, td1);
        Drop d2 = sliding(b + vec2(0.11, 0.0), 7.6 / size, t * 1.1, uRain * 0.85, 37.0, tr2, td2);
        trail = max(tr1, tr2);
        pick(best, td2);
        pick(best, td1);
        pick(best, d2);
        pick(best, d1);
    }
    vec3 ring = vec3(0.0);
    float SI = 12.0 / size;
    if (uImpact > 0.001) {
        Drop di = impacts(b, SI, t, uImpact, 51.0, ring);
        di.m *= 1.0 - smoothstep(0.02, 0.2, trail);
        pick(best, di);
    }
    if (uDrops > 0.001 && best.m < 0.5) {
        float wipe = 1.0 - smoothstep(0.02, 0.2, trail);
        Drop prev = best;
        best = noDrop();
        Drop s1 = droplets(b, 36.0 / size, 0.37, t, uDrops * 0.75, 1.0, 1.0);
        Drop s2 = droplets(b + vec2(0.013, 0.021), 58.0 / size, -0.61, t * 1.2, uDrops, 17.0, 0.6);
        Drop s3 = droplets(b + vec2(0.037, 0.005), 90.0 / size, 1.13, t * 1.4, uDrops, 29.0, 0.0);
        s1.m *= wipe;
        s2.m *= wipe;
        s3.m *= wipe;
        pick(best, s3);
        pick(best, s2);
        pick(best, s1);
        if (prev.m >= best.m) best = prev;
    }

    // a drop is a small lens: it shows a little, upside-down view of what's behind it
    float k = mix(0.8, 3.2, uRefr);
    vec2 offB = best.e * best.r;
    vec2 dispB = -offB * (1.0 + k * (0.7 + 0.3 * dot(best.e, best.e)));
    vec2 disp = vec2(dispB.x / aspect, dispB.y);

    float clearAmt = clamp(trail * uTrail * 1.3, 0.0, 1.0);
    vec2 rdB = ring.xy * ring.z * (0.35 / SI);
    vec2 ringDisp = vec2(rdB.x / aspect, rdB.y);
    float fall = uFall > 0.001 ? fallingRain(b, t, uFall) * (1.0 - best.m) : 0.0;

    vec3 col;
    if (uMix <= 0.001) {
        col = shade(uTexA, uMidA, uFogA, uRectA, uCoverA, uFxA, uLookA, uShadeA, uMoveA, uFilmA, uAmbA, s, best, disp, clearAmt, ringDisp, ring.z, fall);
    } else if (uMix >= 0.999) {
        col = shade(uTexB, uMidB, uFogB, uRectB, uCoverB, uFxB, uLookB, uShadeB, uMoveB, uFilmB, uAmbB, s, best, disp, clearAmt, ringDisp, ring.z, fall);
    } else {
        vec3 a = shade(uTexA, uMidA, uFogA, uRectA, uCoverA, uFxA, uLookA, uShadeA, uMoveA, uFilmA, uAmbA, s, best, disp, clearAmt, ringDisp, ring.z, fall);
        vec3 c = shade(uTexB, uMidB, uFogB, uRectB, uCoverB, uFxB, uLookB, uShadeB, uMoveB, uFilmB, uAmbB, s, best, disp, clearAmt, ringDisp, ring.z, fall);
        col = mix(a, c, smoothstep(0.0, 1.0, uMix));
    }
    fragColor = vec4(col, 1.0);
}
