#version 150

// Lampe par lancer de rayons dans les blocs du monde (grille 48^3 stockée dans VoxelSampler).
// Rien n'est lu de la profondeur : la scène est reconstruite à partir des blocs, donc ça marche après
// n'importe quel shaderpack. Tout est calculé en coordonnées monde relatives au bloc de la caméra.

uniform sampler2D DiffuseSampler;   // image déjà rendue (shaderpack compris)
uniform sampler2D VoxelSampler;     // blocs pleins, 48 tranches rangées sur 7 colonnes

uniform mat4 InvProj;
uniform mat4 ViewInv;     // espace vue -> axes du monde
uniform vec3 CamRel;      // caméra, relative au bloc de base
uniform vec3 BaseMod;     // coordonnées du bloc de base modulo 48
uniform vec3 BaseNoise;   // idem modulo 1024 (poussière)
uniform vec3 LightPos;    // origine de la lampe, relative au bloc de base
uniform vec3 LightDir;    // direction du faisceau, axes du monde
uniform vec3 LightColor;
uniform vec2 Cone;        // cos(angle interne), cos(angle externe)
uniform vec4 Params;      // portée, intensité, densité du faisceau, pas
uniform vec4 Extra;       // ombres (0/1), ambiance (0 = noir, 1 = jour), temps, poussière
uniform vec2 Grade;       // gain multiplicatif, ajout plat

in vec2 texCoord;
out vec4 fragColor;

const int G = 48;

bool solidAt(ivec3 cell) {
    ivec3 c = (cell + ivec3(BaseMod) + 2 * G) % G;   // cell reste dans [-30, 30] : toujours positif
    return texelFetch(VoxelSampler, ivec2(c.x + G * (c.z % 7), c.y + G * (c.z / 7)), 0).r > 0.5;
}

// Parcours de grille (Amanatides-Woo) : distance du premier bloc plein, ou -1. n = normale de la face touchée.
float trace(vec3 ro, vec3 rd, float maxT, out vec3 n) {
    n = vec3(0.0, 1.0, 0.0);
    ivec3 cell = ivec3(floor(ro));
    vec3 sgn = vec3(rd.x >= 0.0 ? 1.0 : -1.0, rd.y >= 0.0 ? 1.0 : -1.0, rd.z >= 0.0 ? 1.0 : -1.0);
    vec3 tD = 1.0 / max(abs(rd), vec3(1.0e-5));
    vec3 nextB = vec3(cell) + (sgn + 1.0) * 0.5;
    vec3 tM = (nextB - ro) * sgn * tD;
    ivec3 stp = ivec3(sgn);
    for (int i = 0; i < 90; i++) {
        float t;
        if (tM.x < tM.y && tM.x < tM.z) {
            t = tM.x; cell.x += stp.x; tM.x += tD.x; n = vec3(-sgn.x, 0.0, 0.0);
        } else if (tM.y < tM.z) {
            t = tM.y; cell.y += stp.y; tM.y += tD.y; n = vec3(0.0, -sgn.y, 0.0);
        } else {
            t = tM.z; cell.z += stp.z; tM.z += tD.z; n = vec3(0.0, 0.0, -sgn.z);
        }
        if (t > maxT) return -1.0;
        if (solidAt(cell)) return t;
    }
    return -1.0;
}

float falloff(float dist, float range) {
    float edge = clamp(1.0 - pow(dist / range, 4.0), 0.0, 1.0);
    return edge * edge / (1.0 + 0.12 * dist * dist);
}

float gradientNoise(vec2 p) {
    return fract(52.9829189 * fract(dot(p, vec2(0.06711056, 0.00583715))));
}

float hash31(vec3 p) {
    p = fract(p * 0.3183099 + 0.1);
    p *= 17.0;
    return fract(p.x * p.y * p.z * (p.x + p.y + p.z));
}

float vnoise(vec3 x) {
    vec3 i = floor(x);
    vec3 f = fract(x);
    f = f * f * (3.0 - 2.0 * f);
    return mix(mix(mix(hash31(i), hash31(i + vec3(1, 0, 0)), f.x),
                   mix(hash31(i + vec3(0, 1, 0)), hash31(i + vec3(1, 1, 0)), f.x), f.y),
               mix(mix(hash31(i + vec3(0, 0, 1)), hash31(i + vec3(1, 0, 1)), f.x),
                   mix(hash31(i + vec3(0, 1, 1)), hash31(i + vec3(1, 1, 1)), f.x), f.y), f.z);
}

void main() {
    vec3 scene = texture(DiffuseSampler, texCoord).rgb;

    // Rayon de ce pixel, dans les axes du monde
    vec4 vp = InvProj * vec4(texCoord * 2.0 - 1.0, 1.0, 1.0);
    vec3 rd = normalize(mat3(ViewInv) * normalize(vp.xyz / vp.w));

    float range = Params.x;
    float jitter = gradientNoise(gl_FragCoord.xy);

    // ---- Surface vue par ce pixel
    vec3 n;
    float ts = trace(CamRel, rd, range, n);

    float lit = 0.0;
    if (ts > 0.0) {
        vec3 P = CamRel + rd * ts;
        vec3 fromL = P - LightPos;
        float dist = length(fromL);
        vec3 ld = fromL / max(dist, 0.0001);
        float cone = smoothstep(Cone.y, Cone.x, dot(ld, LightDir));
        float ndl = max(dot(n, -ld), 0.0);
        if (cone > 0.0 && ndl > 0.0 && dist < range) {
            float shadow = 1.0;
            if (Extra.x > 0.5) {
                // Ombre exacte : un rayon de la surface vers la lampe, dans les vrais blocs
                vec3 o = P + n * 0.02;
                vec3 toL = LightPos - o;
                float dl = length(toL);
                vec3 sn;
                if (dl > 0.1 && trace(o, toL / dl, dl - 0.05, sn) > 0.0) shadow = 0.0;
            }
            float shade = Params.y * cone * falloff(dist, range) * (0.2 + 0.8 * ndl) * shadow;
            lit = shade / (1.0 + shade);
        }
    }
    lit *= 1.0 - 0.85 * Extra.y;

    // ---- Faisceau visible dans l'air, borné à la surface touchée
    float scatter = 0.0;
    int steps = int(Params.w);
    if (steps > 0 && Params.z > 0.0) {
        float tEnd = ts > 0.0 ? ts : range;
        float g = 0.55;
        float hg = (1.0 - g * g) / pow(1.0 + g * g - 2.0 * g * dot(rd, LightDir), 1.5);
        float phase = 0.35 + 0.65 * clamp(hg * 0.22, 0.0, 1.6);
        for (int i = 0; i < steps; i++) {
            float u = (float(i) + jitter) / float(steps);
            float t = tEnd * u * u;
            float dt = tEnd * 2.0 * u / float(steps);
            vec3 S = CamRel + rd * t;
            vec3 d = S - LightPos;
            float a = dot(d, LightDir);
            if (a <= 0.02) continue;
            float len = length(d);
            float cosAng = a / max(len, 0.0001);
            float cone = smoothstep(Cone.y, Cone.x, cosAng);
            if (cone <= 0.0) continue;
            float w = cone * (0.45 + 0.55 * pow(smoothstep(Cone.y, 1.0, cosAng), 2.0));
            vec3 W = S + BaseNoise;
            float nz = vnoise(W * 0.9 + vec3(0.0, Extra.z * 0.05, Extra.z * 0.03)) * 0.65
                     + vnoise(W * 2.3 - vec3(Extra.z * 0.04, 0.0, 0.0)) * 0.35;
            float dens = max(1.0 + Extra.w * (nz * 2.0 - 1.0) * 1.6, 0.2);
            scatter += w * falloff(len, range) * dens * dt;
        }
        scatter = min(scatter * Params.z * phase * (1.0 - 0.9 * Extra.y), 2.5);
    }

    // La lumière éclaire ce que le shaderpack a déjà dessiné (elle révèle sa texture), plus un léger ajout
    vec3 col = scene * (1.0 + Grade.x * lit * LightColor) + LightColor * (Grade.y * lit);
    col += vec3(1.0) - exp(-LightColor * scatter);
    fragColor = vec4(col, 1.0);
}
