#version 150

uniform sampler2D DiffuseSampler;
uniform sampler2D DepthSampler;

uniform mat4 InvProj;
uniform mat4 WorldProj;
uniform vec3 LightPos;    // espace vue, origine de la lampe
uniform vec3 LightDir;    // espace vue, direction du faisceau (normalisée)
uniform vec3 LightColor;
uniform vec2 Cone;        // cos(angle interne), cos(angle externe)
uniform vec4 Params;      // portée, intensité, densité du faisceau, pas du ray marching
uniform vec2 Extra;       // ombres (0/1), luminosité ambiante (0 = noir, 1 = plein jour)

in vec2 texCoord;
out vec4 fragColor;

vec3 viewPosAt(vec2 uv, float depth) {
    vec4 v = InvProj * vec4(uv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
    return v.xyz / v.w;
}

float luma(vec3 c) {
    return dot(c, vec3(0.2126, 0.7152, 0.0722));
}

float gradientNoise(vec2 p) {
    return fract(52.9829189 * fract(dot(p, vec2(0.06711056, 0.00583715))));
}

// Inverse du carré de la distance, coupée en douceur à la portée maximale
float falloff(float dist, float range) {
    float edge = clamp(1.0 - pow(dist / range, 4.0), 0.0, 1.0);
    return edge * edge / (1.0 + 0.12 * dist * dist);
}

// Ombres : on suit un rayon depuis la surface jusqu'à la lampe dans le tampon de profondeur
float shadowFactor(vec3 P, float jitter) {
    const int SAMPLES = 16;
    for (int i = 0; i < SAMPLES; i++) {
        float t = 0.02 + 0.96 * (float(i) + jitter) / float(SAMPLES);
        vec3 Q = mix(P, LightPos, t);
        vec4 clip = WorldProj * vec4(Q, 1.0);
        if (clip.w <= 0.0) break;
        vec2 uv = clip.xy / clip.w * 0.5 + 0.5;
        if (uv.x < 0.0 || uv.x > 1.0 || uv.y < 0.0 || uv.y > 1.0) break;
        float d = texture(DepthSampler, uv).r;
        if (d > 0.99999) continue;
        float diff = viewPosAt(uv, d).z - Q.z;           // > 0 : un obstacle est plus près de la caméra
        float thickness = min(0.4 + 0.25 * abs(Q.z), 6.0);
        if (diff > 0.06 + 0.01 * abs(Q.z) && diff < thickness) return 0.0;
    }
    return 1.0;
}

void main() {
    vec4 scene = texture(DiffuseSampler, texCoord);
    float depth = texture(DepthSampler, texCoord).r;
    bool sky = depth > 0.99999;
    vec3 P = viewPosAt(texCoord, sky ? 0.99 : depth);

    // Les dérivées doivent être calculées en dehors de tout branchement
    vec3 dx = dFdx(P);
    vec3 dy = dFdy(P);

    float range = Params.x;
    float intensity = Params.y;
    float ambient = Extra.y;
    float jitter = gradientNoise(gl_FragCoord.xy);
    vec3 color = scene.rgb;

    // --- Éclairage des surfaces ---
    if (!sky) {
        vec3 toLight = LightPos - P;
        float dist = length(toLight);
        vec3 l = toLight / dist;
        float cone = smoothstep(Cone.y, Cone.x, dot(-l, LightDir));
        if (cone > 0.0 && dist < range) {
            vec3 N = normalize(cross(dx, dy));
            if (dot(N, -P) < 0.0) N = -N;
            float ndl = max(dot(N, l), 0.0);
            float shadow = Extra.x > 0.5 ? shadowFactor(P, jitter) : 1.0;

            // On retrouve la teinte de la surface depuis la couleur déjà éclairée par le jeu
            float maxc = max(scene.r, max(scene.g, scene.b));
            vec3 hue = maxc > 0.003 ? scene.rgb / maxc : vec3(0.6);
            vec3 albedo = hue * (0.45 + 0.55 * clamp(maxc * 14.0, 0.0, 1.0));

            float shade = intensity * cone * falloff(dist, range) * (0.2 + 0.8 * ndl) * shadow;
            vec3 lit = vec3(1.0) - exp(-albedo * LightColor * shade);
            // Presque invisible en plein jour, comme une vraie lampe
            float darkness = 1.0 - 0.85 * smoothstep(0.1, 0.7, luma(scene.rgb));
            color += lit * darkness;
        }
    }

    // --- Faisceau visible dans l'air ---
    int steps = int(Params.w);
    float density = Params.z;
    if (steps > 0 && density > 0.0) {
        vec3 rd = normalize(viewPosAt(texCoord, 0.99));
        float tEnd = sky ? range : min(length(P), range);
        float stepLen = tEnd / float(steps);
        float scatter = 0.0;
        for (int i = 0; i < steps; i++) {
            vec3 S = rd * ((float(i) + jitter) * stepLen);
            vec3 d = S - LightPos;
            float dist = max(length(d), 0.001);
            float cone = smoothstep(Cone.y, Cone.x, dot(d / dist, LightDir));
            scatter += cone * falloff(dist, range);
        }
        scatter *= stepLen * density * (1.0 - 0.9 * ambient);
        color += LightColor * scatter;
    }

    fragColor = vec4(color, scene.a);
}
