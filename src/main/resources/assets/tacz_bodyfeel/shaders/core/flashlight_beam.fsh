#version 150

// Faisceau volumétrique calculé sans tampon de profondeur : il est borné par des rayons lancés côté jeu
// (un par secteur du cône), donc il s'arrête sur les murs sans rien lire de la scène. Il fonctionne
// ainsi après n'importe quel shaderpack.

uniform mat4 InvProj;
uniform vec3 LightPos;     // espace vue
uniform vec3 LightDir;
uniform vec3 LightU;       // base perpendiculaire à l'axe, même ordre que les secteurs
uniform vec3 LightV;
uniform vec3 LightColor;
uniform vec2 Cone;         // cos(angle interne), cos(angle externe)
uniform vec4 Params;       // portée, densité, nombre de pas, profondeur axiale au centre
uniform vec4 Extra;        // ambiance, tan(angle externe), temps, poussière
uniform vec3 CamPos;       // position monde (réduite) pour la poussière
uniform vec3 CamRight;
uniform vec3 CamUp;
uniform vec3 CamBack;
uniform vec4 Rim0;         // profondeur axiale de la surface touchée, 16 secteurs
uniform vec4 Rim1;
uniform vec4 Rim2;
uniform vec4 Rim3;

in vec2 ndc;
out vec4 fragColor;

float rimAt(int i) {
    int k = i & 15;
    vec4 r = k < 4 ? Rim0 : (k < 8 ? Rim1 : (k < 12 ? Rim2 : Rim3));
    int c = k & 3;
    return c == 0 ? r.x : (c == 1 ? r.y : (c == 2 ? r.z : r.w));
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

float falloff(float dist, float range) {
    float edge = clamp(1.0 - pow(dist / range, 4.0), 0.0, 1.0);
    return edge * edge / (1.0 + 0.12 * dist * dist);
}

void main() {
    vec4 vp = InvProj * vec4(ndc, 1.0, 1.0);
    vec3 rd = normalize(vp.xyz / vp.w);

    float range = Params.x;
    float density = Params.y;
    int steps = int(Params.z);
    float centerAx = Params.w;
    float ambient = Extra.x;
    float tanOut = Extra.y;
    float time = Extra.z;
    float dust = Extra.w;

    float tMax = range + length(LightPos);
    float jitter = gradientNoise(gl_FragCoord.xy);

    // Diffusion vers l'avant : le faisceau éblouit quand on le regarde de face
    float g = 0.55;
    float hg = (1.0 - g * g) / pow(1.0 + g * g - 2.0 * g * dot(rd, LightDir), 1.5);
    float phase = 0.35 + 0.65 * clamp(hg * 0.22, 0.0, 1.2);

    float scatter = 0.0;
    for (int i = 0; i < steps; i++) {
        // échantillons plus serrés près de la caméra, là où le faisceau est fin
        float u = (float(i) + jitter) / float(steps);
        float t = tMax * u * u;
        float dt = tMax * 2.0 * u / float(steps);

        vec3 S = rd * t;
        vec3 d = S - LightPos;
        float a = dot(d, LightDir);
        if (a <= 0.02) continue;
        float len = length(d);
        float cosAng = a / max(len, 0.0001);
        float cone = smoothstep(Cone.y, Cone.x, cosAng);
        if (cone <= 0.0) continue;

        // Le faisceau s'arrête sur la surface réellement touchée (interpolée entre le centre et le bord)
        vec3 p = d - a * LightDir;
        float rho = clamp(length(p) / (a * tanOut), 0.0, 1.0);
        float s = (atan(dot(p, LightV), dot(p, LightU) + 0.000001) + 3.14159265) / 6.2831853 * 16.0;
        int i0 = int(floor(s));
        float rim = mix(rimAt(i0), rimAt(i0 + 1), s - float(i0));
        float surf = mix(centerAx, rim, rho);
        float vis = 1.0 - smoothstep(surf - 0.6 - 0.04 * surf, surf + 0.02, a);
        if (vis <= 0.0) continue;

        // Cœur plus lumineux que le bord
        float w = cone * (0.45 + 0.55 * pow(smoothstep(Cone.y, 1.0, cosAng), 2.0));

        // Poussière en suspension, fixe dans le monde et qui dérive lentement
        vec3 W = CamPos + CamRight * S.x + CamUp * S.y + CamBack * S.z;
        float n = vnoise(W * 0.9 + vec3(0.0, time * 0.05, time * 0.03)) * 0.65
                + vnoise(W * 2.3 - vec3(time * 0.04, 0.0, 0.0)) * 0.35;
        float dens = max(1.0 + dust * (n * 2.0 - 1.0) * 1.6, 0.2);

        scatter += w * falloff(len, range) * vis * dens * dt;
    }
    scatter = min(scatter * density * phase * (1.0 - 0.9 * ambient), 2.5);

    fragColor = vec4(vec3(1.0) - exp(-LightColor * scatter), 0.0);
}
