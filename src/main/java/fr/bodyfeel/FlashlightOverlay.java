package fr.bodyfeel;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexSorting;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;

/**
 * Faisceau de lampe compatible shaderpacks (Oculus/Iris).
 *
 * Un shaderpack remplace toute la chaîne de rendu : la profondeur et l'image finale du framebuffer principal
 * ne sont fiables qu'après lui. Ce mode ne lit donc rien de la scène. Il lance des rayons côté jeu
 * (un au centre, deux anneaux de 16 sur le cône) pour savoir où la lumière touche, puis dessine après les shaders :
 *  - un faisceau volumétrique (shader plein écran) borné par ces impacts ;
 *  - une tache de lumière qui épouse les surfaces touchées (maillage construit sur les impacts).
 */
final class FlashlightOverlay {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final int N = 16;
    private static final float[] COLOR = {1.0F, 0.96F, 0.88F};

    static ShaderInstance beam, spotMul, spotAdd;

    private static boolean pending, failed;
    private static final Matrix4f proj = new Matrix4f();
    private static final Vector3f right = new Vector3f(), up = new Vector3f(), look = new Vector3f();
    private static Vec3 camPos = Vec3.ZERO;
    private static float lvl, amb;

    private static final class Hit {
        double dist;
        Vec3 pos = Vec3.ZERO;
        Vec3 normal = Vec3.ZERO;
        boolean surface;
    }

    // ---------------------------------------------------------------- capture (fin du rendu du monde)

    static void capture(RenderLevelStageEvent event, float level, float ambient) {
        Camera cam = event.getCamera();
        camPos = cam.getPosition();
        look.set(cam.getLookVector());
        up.set(cam.getUpVector());
        right.set(cam.getLeftVector()).negate();
        proj.set(event.getProjectionMatrix());
        lvl = level;
        amb = ambient;
        pending = true;
    }

    // ---------------------------------------------------------------- dessin (après les shaders)

    static void draw(Minecraft mc) {
        if (!pending) return;
        pending = false;
        if (failed || mc.player == null || mc.level == null) return;
        if (beam == null || spotMul == null || spotAdd == null) return;

        Matrix4f savedProj = new Matrix4f(RenderSystem.getProjectionMatrix());
        VertexSorting savedSorting = RenderSystem.getVertexSorting();
        PoseStack modelView = RenderSystem.getModelViewStack();
        modelView.pushPose();
        modelView.setIdentity();
        RenderSystem.applyModelViewMatrix();
        RenderSystem.setProjectionMatrix(new Matrix4f(proj), VertexSorting.DISTANCE_TO_ORIGIN);
        RenderSystem.disableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.disableCull();
        RenderSystem.enableBlend();
        try {
            drawOverlay(mc);
        } catch (Throwable t) {
            failed = true;
            LOGGER.error("[TACZ Body Feel] Erreur de rendu du faisceau, il est désactivé jusqu'au redémarrage.", t);
            Flashlight.on = false;
        } finally {
            modelView.popPose();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.setProjectionMatrix(savedProj, savedSorting);
            RenderSystem.defaultBlendFunc();
            RenderSystem.enableBlend();
            RenderSystem.enableDepthTest();
            RenderSystem.depthMask(true);
            RenderSystem.enableCull();
        }
    }

    private static void drawOverlay(Minecraft mc) {
        LocalPlayer player = mc.player;
        Level world = mc.level;

        Vector3f o = new Vector3f();
        Vector3f d = new Vector3f();
        Flashlight.computeLight(player, o, d);

        float range = Config.FLASH_RANGE.get().floatValue();
        double innerDeg = Config.FLASH_INNER.get();
        double outerDeg = Math.max(Config.FLASH_OUTER.get(), innerDeg + 1.0);
        float inner = (float) Math.toRadians(innerDeg);
        float outer = (float) Math.toRadians(outerDeg);

        // Base perpendiculaire à l'axe : les secteurs tournent autour de l'axe dans cet ordre
        Vector3f ref = Math.abs(d.y) < 0.95F ? new Vector3f(0F, 1F, 0F) : new Vector3f(1F, 0F, 0F);
        Vector3f u = new Vector3f(d).cross(ref).normalize();
        Vector3f v = new Vector3f(d).cross(u).normalize();

        // ---- Où la lumière touche-t-elle ? (rayons dans le monde)
        Vec3 start = camPos.add(toWorld(o));
        Vec3 axis = toWorld(d).normalize();
        Hit center = cast(world, player, start, axis, range);

        Vec3[] dirIn = new Vec3[N], dirOut = new Vec3[N];
        Hit[] hitIn = new Hit[N], hitOut = new Hit[N];
        for (int k = 0; k < N; k++) {
            dirIn[k] = ringDir(d, u, v, inner, k);
            dirOut[k] = ringDir(d, u, v, outer, k);
            hitIn[k] = cast(world, player, start, dirIn[k], range);
            hitOut[k] = cast(world, player, start, dirOut[k], range);
        }

        // ---- Faisceau dans l'air
        int steps = Config.FLASH_STEPS.get();
        double beamVis = Config.FLASH_BEAM.get();
        if (steps > 0 && beamVis > 0.0) {
            drawBeam(o, d, u, v, inner, outer, range, steps, (float) beamVis, center, hitOut);
        }

        // ---- Tache de lumière sur les surfaces
        drawSpot(world, player, start, axis, range, center, hitIn, hitOut, dirIn, dirOut);
    }

    private static void drawBeam(Vector3f o, Vector3f d, Vector3f u, Vector3f v, float inner, float outer,
                                 float range, int steps, float beamVis, Hit center, Hit[] hitOut) {
        float[] rim = new float[N];
        float cosOuter = Mth.cos(outer);
        for (int k = 0; k < N; k++) rim[k] = (float) hitOut[k].dist * cosOuter;

        ShaderInstance s = beam;
        s.safeGetUniform("InvProj").set(new Matrix4f(proj).invert());
        s.safeGetUniform("LightPos").set(o.x, o.y, o.z);
        s.safeGetUniform("LightDir").set(d.x, d.y, d.z);
        s.safeGetUniform("LightU").set(u.x, u.y, u.z);
        s.safeGetUniform("LightV").set(v.x, v.y, v.z);
        s.safeGetUniform("LightColor").set(COLOR[0], COLOR[1], COLOR[2]);
        s.safeGetUniform("Cone").set(Mth.cos(inner), cosOuter);
        s.safeGetUniform("Params").set(range, 0.045F * beamVis * lvl, (float) Math.max(steps, 28), (float) center.dist);
        float time = (float) ((System.nanoTime() / 1.0e9) % 1000.0);
        s.safeGetUniform("Extra").set(amb, (float) Math.tan(outer), time, Config.FLASH_DUST.get().floatValue());
        s.safeGetUniform("CamPos").set((float) (camPos.x % 1024.0), (float) (camPos.y % 1024.0), (float) (camPos.z % 1024.0));
        s.safeGetUniform("CamRight").set(right.x, right.y, right.z);
        s.safeGetUniform("CamUp").set(up.x, up.y, up.z);
        s.safeGetUniform("CamBack").set(-look.x, -look.y, -look.z);
        s.safeGetUniform("Rim0").set(rim[0], rim[1], rim[2], rim[3]);
        s.safeGetUniform("Rim1").set(rim[4], rim[5], rim[6], rim[7]);
        s.safeGetUniform("Rim2").set(rim[8], rim[9], rim[10], rim[11]);
        s.safeGetUniform("Rim3").set(rim[12], rim[13], rim[14], rim[15]);

        RenderSystem.blendFunc(GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE);
        RenderSystem.setShader(() -> beam);
        BufferBuilder buf = Tesselator.getInstance().getBuilder();
        buf.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION);
        buf.vertex(-1.0, -1.0, 0.0).endVertex();
        buf.vertex(1.0, -1.0, 0.0).endVertex();
        buf.vertex(1.0, 1.0, 0.0).endVertex();
        buf.vertex(-1.0, 1.0, 0.0).endVertex();
        BufferUploader.drawWithShader(buf.end());
    }

    private static void drawSpot(Level world, Entity e, Vec3 start, Vec3 axis, float range,
                                 Hit center, Hit[] hitIn, Hit[] hitOut, Vec3[] dirIn, Vec3[] dirOut) {
        float intensity = 9F * Config.FLASH_INTENSITY.get().floatValue() * lvl;
        float spot = Config.FLASH_SPOT.get().floatValue();
        if (intensity <= 0F || spot <= 0F) return;
        float dark = 1F - 0.85F * amb;   // presque invisible en plein jour, comme une vraie lampe

        float bc = bright(world, e, center, axis, 1F, intensity, range);
        float[] bi = new float[N], bo = new float[N];
        for (int k = 0; k < N; k++) {
            bi[k] = bright(world, e, hitIn[k], dirIn[k], 1F, intensity, range);
            bo[k] = 0F;   // le bord du cône s'éteint doucement
        }
        for (int k = 0; k < N; k++) {
            boolean broken = !linked(center, hitIn[k])
                    || !linked(hitIn[k], hitIn[(k + 1) % N])
                    || !linked(hitIn[k], hitIn[(k + N - 1) % N]);
            if (broken) bi[k] *= 0.35F;   // évite un bord net là où la surface s'interrompt
        }

        List<float[]> tris = new ArrayList<>();
        for (int k = 0; k < N; k++) {
            int k2 = (k + 1) % N;
            addTri(tris, center, bc, hitIn[k], bi[k], hitIn[k2], bi[k2]);
            addTri(tris, hitIn[k], bi[k], hitOut[k], bo[k], hitOut[k2], bo[k2]);
            addTri(tris, hitIn[k], bi[k], hitOut[k2], bo[k2], hitIn[k2], bi[k2]);
        }
        if (tris.isEmpty()) return;

        // 1) multiplicatif : fait ressortir la texture de la surface, quel que soit le shaderpack (répété pour la force)
        emit(tris, spotMul, GlStateManager.SourceFactor.DST_COLOR, 0.6F * spot * dark, 2);
        // 2) additif léger : garantit une tache visible même dans le noir complet
        emit(tris, spotAdd, GlStateManager.SourceFactor.ONE, 0.10F * spot * dark, 1);
    }

    private static void addTri(List<float[]> out, Hit a, float ba, Hit b, float bb, Hit c, float bc) {
        if (ba <= 0F && bb <= 0F && bc <= 0F) return;
        if (!linked(a, b) || !linked(b, c) || !linked(a, c)) return;
        out.add(new float[]{
                vx(a), vy(a), vz(a), ba,
                vx(b), vy(b), vz(b), bb,
                vx(c), vy(c), vz(c), bc});
    }

    /** Deux impacts voisins appartiennent à la même surface s'ils sont à des distances proches (sinon bord d'obstacle). */
    private static boolean linked(Hit a, Hit b) {
        if (!a.surface || !b.surface) return false;
        // même face de bloc, même plan : toujours reliés, même vus de très près et en biais
        if (a.normal.equals(b.normal) && Math.abs(a.pos.subtract(b.pos).dot(a.normal)) < 0.02) return true;
        return Math.abs(a.dist - b.dist) <= 0.8 + 0.35 * Math.min(a.dist, b.dist);
    }

    private static void emit(List<float[]> tris, ShaderInstance shader, GlStateManager.SourceFactor src, float scale, int reps) {
        RenderSystem.blendFunc(src, GlStateManager.DestFactor.ONE);
        RenderSystem.setShader(() -> shader);
        BufferBuilder buf = Tesselator.getInstance().getBuilder();
        buf.begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
        for (int r = 0; r < reps; r++) {
            for (float[] t : tris) {
                for (int i = 0; i < 3; i++) {
                    int o = i * 4;
                    float b = Mth.clamp(t[o + 3] * scale, 0F, 1F);
                    buf.vertex(t[o], t[o + 1], t[o + 2]).color(COLOR[0] * b, COLOR[1] * b, COLOR[2] * b, 1F).endVertex();
                }
            }
        }
        BufferUploader.drawWithShader(buf.end());
    }

    // ---------------------------------------------------------------- éclairement et rayons

    private static float bright(Level world, Entity e, Hit h, Vec3 dir, float radial, float intensity, float range) {
        if (radial <= 0F || !h.surface || !visibleFromEye(world, e, h)) return 0F;
        float ndl = (float) Math.max(0.0, -h.normal.dot(dir));
        float shade = 0.5F * intensity * radial * falloff((float) h.dist, range) * (0.2F + 0.8F * ndl);
        return 1F - (float) Math.exp(-shade);
    }

    /** La tache est cachée si un bloc se trouve entre l'œil et le point éclairé. */
    private static boolean visibleFromEye(Level world, Entity e, Hit h) {
        Vec3 target = h.pos.add(h.normal.scale(0.03));
        BlockHitResult r = world.clip(new ClipContext(camPos, target, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, e));
        return r.getType() == HitResult.Type.MISS;
    }

    private static Hit cast(Level world, Entity e, Vec3 from, Vec3 dir, double range) {
        Vec3 to = from.add(dir.scale(range));
        BlockHitResult r = world.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, e));
        Hit h = new Hit();
        if (r.getType() == HitResult.Type.MISS) {
            h.dist = range;
            h.pos = to;
        } else {
            h.surface = true;
            h.pos = r.getLocation();
            h.dist = from.distanceTo(h.pos);
            h.normal = new Vec3(r.getDirection().getStepX(), r.getDirection().getStepY(), r.getDirection().getStepZ());
        }
        return h;
    }

    private static float falloff(float dist, float range) {
        float edge = Mth.clamp(1F - (float) Math.pow(dist / range, 4.0), 0F, 1F);
        return edge * edge / (1F + 0.12F * dist * dist);
    }

    // ---------------------------------------------------------------- repères

    private static Vec3 ringDir(Vector3f axis, Vector3f u, Vector3f v, float theta, int k) {
        float phi = (float) (k * (Math.PI * 2.0 / N) - Math.PI);
        float st = Mth.sin(theta);
        Vector3f r = new Vector3f(axis).mul(Mth.cos(theta)).fma(st * Mth.cos(phi), u).fma(st * Mth.sin(phi), v);
        return toWorld(r).normalize();
    }

    /** Vecteur de l'espace vue (x droite, y haut, -z devant) vers l'espace monde. */
    private static Vec3 toWorld(Vector3f p) {
        return new Vec3(
                right.x * p.x + up.x * p.y - look.x * p.z,
                right.y * p.x + up.y * p.y - look.y * p.z,
                right.z * p.x + up.z * p.y - look.z * p.z);
    }

    private static float vx(Hit h) {
        Vec3 w = h.pos.subtract(camPos);
        return (float) (w.x * right.x + w.y * right.y + w.z * right.z);
    }

    private static float vy(Hit h) {
        Vec3 w = h.pos.subtract(camPos);
        return (float) (w.x * up.x + w.y * up.y + w.z * up.z);
    }

    private static float vz(Hit h) {
        Vec3 w = h.pos.subtract(camPos);
        return -(float) (w.x * look.x + w.y * look.y + w.z * look.z);
    }
}
