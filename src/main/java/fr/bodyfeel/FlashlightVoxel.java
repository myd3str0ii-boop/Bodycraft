package fr.bodyfeel;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.EffectInstance;
import net.minecraft.client.renderer.PostPass;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.slf4j.Logger;

/**
 * Lampe compatible shaderpacks : lancer de rayons dans les blocs réels du monde.
 *
 * Pour chaque pixel, le shader trace un rayon dans la grille de blocs (voir {@link Voxels}) : il trouve la surface
 * exacte, sa normale, calcule le projecteur (cône, distance, inclinaison), cherche l'ombre en traçant un second
 * rayon vers la lampe, et borne le faisceau visible dans l'air à la surface réellement touchée.
 * Rien n'est lu de la profondeur ni des tampons du shaderpack, et on dessine après sa chaîne de rendu,
 * juste avant l'interface. Le résultat est donc continu, sans facettes, sur n'importe quel shaderpack.
 */
final class FlashlightVoxel {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final float MAX_RANGE = 22F;   // la grille couvre 24 blocs autour du joueur

    private static PostPass pass;
    private static TextureTarget copy;
    private static int width, height;
    private static boolean failed, pending, firstLogged;

    private static final Matrix4f proj = new Matrix4f();
    private static final Matrix4f viewInv = new Matrix4f();   // espace vue -> axes du monde
    private static Vec3 camPos = Vec3.ZERO;
    private static float partial, lvl, amb;

    /** Fin du rendu du monde : on note la caméra et on rafraîchit la grille de blocs. */
    static void capture(RenderLevelStageEvent event, float level, float ambient) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        Camera cam = event.getCamera();
        camPos = cam.getPosition();
        proj.set(event.getProjectionMatrix());
        partial = event.getPartialTick();
        lvl = level;
        amb = ambient;

        // Rotation exacte de la vue (balancement de marche compris) ; repli sur la caméra si elle paraît incohérente
        Vector3f look = new Vector3f(cam.getLookVector());
        Matrix4f inv = new Matrix4f(event.getPoseStack().last().pose()).invert();
        Vector3f forward = inv.transformDirection(new Vector3f(0F, 0F, -1F));
        if (forward.lengthSquared() > 0.5F && forward.normalize().dot(look) > 0.9F) {
            viewInv.set(inv);
        } else {
            Vector3f right = new Vector3f(cam.getLeftVector()).negate();
            Vector3f up = new Vector3f(cam.getUpVector());
            viewInv.identity()
                    .setColumn(0, new Vector4f(right, 0F))
                    .setColumn(1, new Vector4f(up, 0F))
                    .setColumn(2, new Vector4f(-look.x, -look.y, -look.z, 0F));
        }
        Voxels.scan(mc.level, camPos);
        pending = true;
    }

    /** Avant l'interface : après le shaderpack, avant les éléments du HUD. */
    static void draw(Minecraft mc) {
        if (!pending) return;
        pending = false;
        if (failed || mc.player == null || mc.level == null) return;
        try {
            run(mc);
        } catch (Throwable t) {
            failed = true;
            LOGGER.error("[TACZ Body Feel] Erreur de rendu de la lampe, elle est désactivée jusqu'au redémarrage.", t);
            release();
            Flashlight.on = false;
        }
    }

    private static void run(Minecraft mc) throws Exception {
        boolean first = !firstLogged;
        RenderTarget main = mc.getMainRenderTarget();
        int w = main.width, h = main.height;
        if (w <= 0 || h <= 0) return;
        if (first) LOGGER.info("[TACZ Body Feel] Lampe VOXEL : premiere image ({}x{}), envoi de la grille de blocs", w, h);
        Voxels.upload();
        if (first) LOGGER.info("[TACZ Body Feel] Lampe VOXEL : grille envoyee (texture {}), erreur GL {}", Voxels.texture, GL11.glGetError());
        if (pass == null || w != width || h != height) {
            release();
            copy = new TextureTarget(w, h, false, Minecraft.ON_OSX);
            copy.setClearColor(0F, 0F, 0F, 0F);
            pass = new PostPass(mc.getResourceManager(), "bodyfeel_voxel", main, copy);
            pass.setOrthoMatrix(new Matrix4f().setOrtho(0F, (float) w, 0F, (float) h, 0.1F, 1000F));
            pass.addAuxAsset("VoxelSampler", () -> Voxels.texture, Voxels.TEX, Voxels.TEX);
            width = w;
            height = h;
            if (first) LOGGER.info("[TACZ Body Feel] Lampe VOXEL : shader charge et compile");
        }

        // Lampe : position et direction dans l'espace de la caméra, puis dans les axes du monde
        Vector3f lightPos = new Vector3f();
        Vector3f lightDir = new Vector3f();
        Flashlight.computeLight(mc.player, lightPos, lightDir);
        viewInv.transformDirection(lightPos);
        viewInv.transformDirection(lightDir);
        lightDir.normalize();

        // Tout est exprimé relativement au bloc de la caméra, pour garder des flottants exacts
        Vector3f camRel = new Vector3f((float) (camPos.x - Voxels.baseX), (float) (camPos.y - Voxels.baseY), (float) (camPos.z - Voxels.baseZ));
        lightPos.add(camRel);

        float inner = (float) Math.toRadians(Config.FLASH_INNER.get());
        float outer = (float) Math.toRadians(Math.max(Config.FLASH_OUTER.get(), Config.FLASH_INNER.get() + 1.0));
        float range = Math.min(Config.FLASH_RANGE.get().floatValue(), MAX_RANGE);
        int steps = Config.FLASH_STEPS.get();
        float time = (float) ((System.nanoTime() / 1.0e9) % 1000.0);

        EffectInstance fx = pass.getEffect();
        fx.safeGetUniform("InvProj").set(new Matrix4f(proj).invert());
        fx.safeGetUniform("ViewInv").set(viewInv);
        fx.safeGetUniform("CamRel").set(camRel.x, camRel.y, camRel.z);
        fx.safeGetUniform("BaseMod").set((float) Math.floorMod(Voxels.baseX, Voxels.G),
                (float) Math.floorMod(Voxels.baseY, Voxels.G), (float) Math.floorMod(Voxels.baseZ, Voxels.G));
        fx.safeGetUniform("BaseNoise").set((float) Math.floorMod(Voxels.baseX, 1024),
                (float) Math.floorMod(Voxels.baseY, 1024), (float) Math.floorMod(Voxels.baseZ, 1024));
        fx.safeGetUniform("LightPos").set(lightPos.x, lightPos.y, lightPos.z);
        fx.safeGetUniform("LightDir").set(lightDir.x, lightDir.y, lightDir.z);
        fx.safeGetUniform("LightColor").set(1.0F, 0.96F, 0.88F);
        fx.safeGetUniform("Cone").set(Mth.cos(inner), Mth.cos(outer));
        fx.safeGetUniform("Params").set(range,
                9F * Config.FLASH_INTENSITY.get().floatValue() * lvl,
                0.052F * Config.FLASH_BEAM.get().floatValue() * lvl,
                steps > 0 ? (float) Math.max(steps, 28) : 0F);
        fx.safeGetUniform("Extra").set(Config.FLASH_SHADOWS.get() ? 1F : 0F, amb, time, Config.FLASH_DUST.get().floatValue());
        fx.safeGetUniform("Grade").set(5F * Config.FLASH_SPOT.get().floatValue(), 0.06F * Config.FLASH_SPOT.get().floatValue());

        pass.process(partial);
        if (first) LOGGER.info("[TACZ Body Feel] Lampe VOXEL : passe de rendu terminee, erreur GL {}", GL11.glGetError());

        // Le résultat est recopié dans l'image principale
        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, copy.frameBufferId);
        GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, main.frameBufferId);
        GL30.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
        main.bindWrite(true);
        RenderSystem.defaultBlendFunc();
        RenderSystem.enableBlend();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
        if (first) {
            firstLogged = true;
            LOGGER.info("[TACZ Body Feel] Lampe VOXEL : premiere image terminee sans erreur");
        }
    }

    private static void release() {
        if (pass != null) {
            pass.close();
            pass = null;
        }
        if (copy != null) {
            copy.destroyBuffers();
            copy = null;
        }
        width = height = 0;
    }
}
