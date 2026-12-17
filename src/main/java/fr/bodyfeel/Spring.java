package fr.bodyfeel;

/** Ressort amorti : x = écart au repos, v = vitesse. */
final class Spring {
    float x, v;

    void step(float dt, float freq, float damping) {
        // Sous-pas fixes pour rester stable quel que soit le nombre d'images par seconde
        int n = Math.max(1, (int) Math.ceil(dt / 0.004F));
        float h = dt / n;
        for (int i = 0; i < n; i++) {
            v += (-freq * freq * x - 2F * damping * freq * v) * h;
            x += v * h;
        }
    }

    void reset() {
        x = v = 0F;
    }
}
