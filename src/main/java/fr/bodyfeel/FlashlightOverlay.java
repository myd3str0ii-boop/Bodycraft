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
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
        BlockPos block;
        Direction face;
    }

    private record FaceKey(long pos, int dir) {}

    private static final class Face {
        final BlockPos pos;
        final Direction dir;
        final double plane;

        Face(BlockPos pos, Direction dir, double plane) {
            this.pos = pos;
            this.dir = dir;
            this.plane = plane;
        }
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

        Hit[] hitOut = new Hit[N];
        for (int k = 0; k < N; k++) {
            hitOut[k] = cast(world, player, start, ringDir(d, u, v, outer, k, N, 0F), range);
        }

        // ---- Faisceau dans l'air
        int steps = Config.FLASH_STEPS.get();
        double beamVis = Config.FLASH_BEAM.get();
        if (steps > 0 && beamVis > 0.0) {
            drawBeam(o, d, u, v, inner, outer, range, steps, (float) beamVis, center, hitOut);
        }

        // ---- Tache de lumière sur les surfaces
        drawSpot(world, player, start, axis, range, d, u, v, inner, outer, center, hitOut);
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
        s.safeGetUniform("Params").set(range, 0.052F * beamVis * lvl, (float) Math.max(steps, 28), (float) center.dist);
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

    /**
     * Tache de lumière calculée face de bloc par face de bloc : chaque face touchée par un rayon (et ses voisines
     * coplanaires) est découpée en 4x4 cases dont les coins reçoivent l'éclairement exact du projecteur.
     * Rien ne relie deux surfaces éloignées, donc pas de nappes dans l'air, et pas de trous non plus.
     */
    private static void drawSpot(Level world, Entity e, Vec3 start, Vec3 axis, float range,
                                 Vector3f d, Vector3f u, Vector3f v, float inner, float outer, Hit center, Hit[] hitOut) {
        float intensity = 9F * Config.FLASH_INTENSITY.get().floatValue() * lvl;
        float spot = Config.FLASH_SPOT.get().floatValue();
        if (intensity <= 0F || spot <= 0F) return;
        float dark = 1F - 0.85F * amb;   // presque invisible en plein jour, comme une vraie lampe

        // ---- 1) Quelles faces sont touchées ?
        Map<FaceKey, Face> faces = new LinkedHashMap<>();
        addFace(faces, center);
        for (Hit h : hitOut) addFace(faces, h);
        for (int ring = 1; ring <= 4; ring++) {
            int n = 6 * ring;
            float theta = outer * ring / 5F;
            for (int k = 0; k < n; k++) {
                addFace(faces, cast(world, e, start, ringDir(d, u, v, theta, k, n, ring * 0.5F), range));
            }
        }

        // ---- 2) Suit toute la surface de la grotte autour des impacts : même plan, coins rentrants, arêtes, marches.
        //         Aucune limite de plan ni de bloc : seule la portée et le cône bornent la tache.
        ArrayDeque<Face> queue = new ArrayDeque<>(faces.values());
        while (!queue.isEmpty() && faces.size() < 600) {
            Face f = queue.poll();
            if (!isFull(world, f.pos)) continue;   // blocs partiels (marches, plantes) : pas de propagation
            for (Direction side : Direction.values()) {
                if (side.getAxis() == f.dir.getAxis()) continue;
                BlockPos sidePos = f.pos.relative(side);
                Face nf;
                if (isFull(world, sidePos)) {
                    BlockPos beside = sidePos.relative(f.dir);
                    // coin rentrant (le mur voisin monte) ou même plan
                    nf = isFull(world, beside) ? faceOf(beside, side.getOpposite()) : faceOf(sidePos, f.dir);
                } else {
                    // arête sortante : la surface tourne autour du bloc
                    nf = faceOf(f.pos, side);
                }
                FaceKey key = new FaceKey(nf.pos.asLong(), nf.dir.ordinal());
                if (faces.containsKey(key)) continue;
                Vec3 toNew = faceCenter(nf).subtract(start);
                double nd = toNew.length();
                if (nd < 0.1 || nd > range + 1.0) continue;
                double ang = Math.acos(Mth.clamp((float) (toNew.scale(1.0 / nd).dot(axis)), -1F, 1F));
                if (ang > outer + Math.atan2(1.1, Math.max(nd, 1.1))) continue;
                faces.put(key, nf);
                queue.add(nf);
            }
        }

        // ---- 3) Éclairement exact aux coins de chaque case
        float cosIn = Mth.cos(inner), cosOut = Mth.cos(outer);
        List<float[]> tris = new ArrayList<>();
        for (Face f : faces.values()) {
            int n = f.dir.getAxis().ordinal();
            int t1 = (n + 1) % 3, t2 = (n + 2) % 3;
            double[] org = {f.pos.getX(), f.pos.getY(), f.pos.getZ()};
            org[n] = f.plane;
            Vec3 normal = new Vec3(f.dir.getStepX(), f.dir.getStepY(), f.dir.getStepZ());

            double[] mid = org.clone();
            mid[t1] += 0.5;
            mid[t2] += 0.5;
            Vec3 c = new Vec3(mid[0], mid[1], mid[2]);
            Vec3 toFace = c.subtract(start);
            double dist = toFace.length();
            if (dist < 0.1 || dist > range + 1.0) continue;
            Vec3 ld = toFace.scale(1.0 / dist);
            if (normal.dot(ld) >= 0.0) continue;   // face tournée à l'opposé de la lampe
            // hors du cône (avec la marge d'une demi-diagonale de face)
            double angle = Math.acos(Mth.clamp((float) ld.dot(axis), -1F, 1F));
            if (angle > outer + Math.atan2(0.9, Math.max(dist, 0.9))) continue;

            Vec3 above = c.add(normal.scale(0.03));
            if (!clear(world, e, start, above) || !clear(world, e, camPos, above)) continue;

            float[][] b = new float[5][5];
            Vector3f[][] p = new Vector3f[5][5];
            boolean any = false;
            for (int i = 0; i < 5; i++) {
                for (int j = 0; j < 5; j++) {
                    double[] q = org.clone();
                    q[t1] += i * 0.25;
                    q[t2] += j * 0.25;
                    Vec3 P = new Vec3(q[0], q[1], q[2]);
                    b[i][j] = shadeAt(P, normal, start, axis, cosIn, cosOut, intensity, range);
                    p[i][j] = toView(P.subtract(camPos));
                    if (b[i][j] > 0.002F) any = true;
                }
            }
            if (!any) continue;
            for (int i = 0; i < 4; i++) {
                for (int j = 0; j < 4; j++) {
                    if (b[i][j] <= 0.002F && b[i + 1][j] <= 0.002F && b[i][j + 1] <= 0.002F && b[i + 1][j + 1] <= 0.002F) continue;
                    tris.add(tri(p[i][j], b[i][j], p[i + 1][j], b[i + 1][j], p[i + 1][j + 1], b[i + 1][j + 1]));
                    tris.add(tri(p[i][j], b[i][j], p[i + 1][j + 1], b[i + 1][j + 1], p[i][j + 1], b[i][j + 1]));
                }
            }
        }
        if (tris.isEmpty()) return;

        // 1) multiplicatif : fait ressortir la texture de la surface, quel que soit le shaderpack (répété pour la force)
        emit(tris, spotMul, GlStateManager.SourceFactor.DST_COLOR, 0.85F * spot * dark, 3);
        // 2) additif très léger : un gris plat sur toute une face se voit comme un rectangle, donc on le garde minime
        emit(tris, spotAdd, GlStateManager.SourceFactor.ONE, 0.05F * spot * dark, 1);
    }

    private static float[] tri(Vector3f a, float ba, Vector3f b, float bb, Vector3f c, float bc) {
        return new float[]{a.x, a.y, a.z, ba, b.x, b.y, b.z, bb, c.x, c.y, c.z, bc};
    }

    private static void addFace(Map<FaceKey, Face> faces, Hit h) {
        if (!h.surface || h.block == null) return;
        double plane = h.pos.get(h.face.getAxis());
        faces.putIfAbsent(new FaceKey(h.block.asLong(), h.face.ordinal()), new Face(h.block, h.face, plane));
    }

    /** Face {@code dir} du bloc {@code bp}, dans le plan de la frontière du bloc. */
    private static Face faceOf(BlockPos bp, Direction dir) {
        double plane = dir.getAxisDirection() == Direction.AxisDirection.POSITIVE
                ? bp.get(dir.getAxis()) + 1 : bp.get(dir.getAxis());
        return new Face(bp, dir, plane);
    }

    private static Vec3 faceCenter(Face f) {
        int n = f.dir.getAxis().ordinal();
        double[] m = {f.pos.getX(), f.pos.getY(), f.pos.getZ()};
        m[n] = f.plane;
        m[(n + 1) % 3] += 0.5;
        m[(n + 2) % 3] += 0.5;
        return new Vec3(m[0], m[1], m[2]);
    }

    private static boolean isFull(Level world, BlockPos p) {
        return world.getBlockState(p).isCollisionShapeFullBlock(world, p);
    }

    /** Projecteur exact en un point d'une surface : cône, distance et inclinaison. */
    private static float shadeAt(Vec3 P, Vec3 normal, Vec3 start, Vec3 axis, float cosIn, float cosOut, float intensity, float range) {
        Vec3 L = P.subtract(start);
        double dist = L.length();
        if (dist < 0.05 || dist > range) return 0F;
        Vec3 ld = L.scale(1.0 / dist);
        float x = Mth.clamp(((float) ld.dot(axis) - cosOut) / (cosIn - cosOut), 0F, 1F);
        float cone = x * x * (3F - 2F * x);
        if (cone <= 0F) return 0F;
        float ndl = (float) Math.max(0.0, -normal.dot(ld));
        float shade = intensity * cone * falloff((float) dist, range) * (0.2F + 0.8F * ndl);
        return shade / (1F + shade);
    }

    /** Rien de solide entre les deux points (avec une tolérance pour les creux et les coins). */
    private static boolean clear(Level world, Entity e, Vec3 from, Vec3 to) {
        BlockHitResult r = world.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, e));
        return r.getType() == HitResult.Type.MISS || r.getLocation().distanceTo(to) < 0.4;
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

    // ---------------------------------------------------------------- rayons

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
            h.block = r.getBlockPos();
            h.face = r.getDirection();
        }
        return h;
    }

    private static float falloff(float dist, float range) {
        float edge = Mth.clamp(1F - (float) Math.pow(dist / range, 4.0), 0F, 1F);
        return edge * edge / (1F + 0.12F * dist * dist);
    }

    // ---------------------------------------------------------------- repères

    private static Vec3 ringDir(Vector3f axis, Vector3f u, Vector3f v, float theta, int k, int count, float phase) {
        float phi = (float) ((k + phase) * (Math.PI * 2.0 / count) - Math.PI);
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

    /** Vecteur relatif à la caméra (monde) vers l'espace vue. */
    private static Vector3f toView(Vec3 w) {
        return new Vector3f(
                (float) (w.x * right.x + w.y * right.y + w.z * right.z),
                (float) (w.x * up.x + w.y * up.y + w.z * up.z),
                -(float) (w.x * look.x + w.y * look.y + w.z * look.z));
    }
}
