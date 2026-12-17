package fr.bodyfeel;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.logging.LogUtils;
import com.tacz.guns.api.DefaultAssets;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.api.item.attachment.AttachmentType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.EffectInstance;
import net.minecraft.client.renderer.PostPass;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import org.slf4j.Logger;

import java.lang.reflect.Method;

/**
 * Lampe d'arme : un projecteur calculé par pixel, sur l'image déjà rendue.
 * Une passe plein écran lit la couleur et la profondeur de la scène, reconstruit la position
 * de chaque pixel, puis ajoute la lumière du cône, ses ombres et le faisceau visible dans l'air.
 */
final class Flashlight {
    private static final Logger LOGGER = LogUtils.getLogger();

    static boolean on;
    static float level;     // 0 = éteinte, 1 = allumée (transition douce)
    static float ambient = 1F;
    private static long lastNanos;

    private static PostPass pass;
    private static TextureTarget copy;
    private static int width, height;
    private static boolean failed;
    private static Method irisInstance, irisInUse;
    private static boolean irisChecked;

    // ---------------------------------------------------------------- état

    static boolean available(LocalPlayer player) {
        ItemStack stack = player.getMainHandItem();
        IGun gun = IGun.getIGunOrNull(stack);
        if (gun == null) return false;
        if (!Config.FLASH_NEEDS_LASER.get()) return true;
        return hasLaser(gun, stack);
    }

    private static boolean hasLaser(IGun gun, ItemStack stack) {
        return !DefaultAssets.isEmptyAttachmentId(gun.getAttachmentId(stack, AttachmentType.LASER))
                || !DefaultAssets.isEmptyAttachmentId(gun.getBuiltInAttachmentId(stack, AttachmentType.LASER));
    }

    static void toggle() {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (player == null || !Config.FLASH_ENABLED.get() || IGun.getIGunOrNull(player.getMainHandItem()) == null) {
            return;
        }
        if (!available(player)) {
            player.displayClientMessage(Component.translatable("message.tacz_bodyfeel.no_laser"), true);
            return;
        }
        if (!on && Config.FLASH_MODE.get() == Config.FlashMode.PIXEL && shaderPackActive()) {
            player.displayClientMessage(Component.translatable("message.tacz_bodyfeel.shaderpack"), true);
            return;
        }
        on = !on;
    }

    // ---------------------------------------------------------------- rendu

    static void render(RenderLevelStageEvent event) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        if (failed || player == null || mc.level == null) return;

        long now = System.nanoTime();
        float dt = Math.min((now - lastNanos) / 1.0e9F, 0.1F);
        lastNanos = now;

        if (on && (!Config.FLASH_ENABLED.get() || !available(player))) on = false;
        boolean visible = on && Motion.active && mc.options.getCameraType().isFirstPerson();
        level += ((visible ? 1F : 0F) - level) * (1F - (float) Math.exp(-18F * dt));
        float brightness = mc.level.getMaxLocalRawBrightness(player.blockPosition()) / 15F;
        ambient += (brightness - ambient) * (1F - (float) Math.exp(-3F * dt));
        if (level < 0.01F) return;

        // Sous shaderpack, le rendu par pixel est écrasé par la chaîne de shaders : on passe par le faisceau « overlay »
        if (overlayMode()) {
            FlashlightOverlay.capture(event, level, ambient);
            return;
        }
        try {
            draw(event, mc);
        } catch (Throwable t) {
            failed = true;
            LOGGER.error("[TACZ Body Feel] Erreur de rendu de la lampe, elle est désactivée jusqu'au redémarrage.", t);
            release();
            on = false;
        }
    }

    private static void draw(RenderLevelStageEvent event, Minecraft mc) throws Exception {
        RenderTarget main = mc.getMainRenderTarget();
        int w = main.width;
        int h = main.height;
        if (w <= 0 || h <= 0) return;
        if (pass == null || w != width || h != height) {
            release();
            copy = new TextureTarget(w, h, false, Minecraft.ON_OSX);
            copy.setClearColor(0F, 0F, 0F, 0F);
            pass = new PostPass(mc.getResourceManager(), "bodyfeel_flashlight", main, copy);
            pass.setOrthoMatrix(new Matrix4f().setOrtho(0F, (float) w, 0F, (float) h, 0.1F, 1000F));
            pass.addAuxAsset("DepthSampler", main::getDepthTextureId, w, h);
            width = w;
            height = h;
        }

        // Position et direction de la lampe, dans l'espace de la caméra
        Vector3f origin = new Vector3f();
        Vector3f direction = new Vector3f();
        computeLight(mc.player, origin, direction);

        Matrix4f projection = event.getProjectionMatrix();
        EffectInstance fx = pass.getEffect();
        fx.safeGetUniform("InvProj").set(new Matrix4f(projection).invert());
        fx.safeGetUniform("WorldProj").set(projection);
        fx.safeGetUniform("LightPos").set(origin.x, origin.y, origin.z);
        fx.safeGetUniform("LightDir").set(direction.x, direction.y, direction.z);
        fx.safeGetUniform("LightColor").set(1.0F, 0.96F, 0.88F);
        float inner = (float) Math.toRadians(Config.FLASH_INNER.get());
        float outer = (float) Math.toRadians(Math.max(Config.FLASH_OUTER.get(), Config.FLASH_INNER.get() + 1.0));
        fx.safeGetUniform("Cone").set(Mth.cos(inner), Mth.cos(outer));
        fx.safeGetUniform("Params").set(
                Config.FLASH_RANGE.get().floatValue(),
                9F * Config.FLASH_INTENSITY.get().floatValue() * level,
                0.06F * Config.FLASH_BEAM.get().floatValue() * level,
                (float) Config.FLASH_STEPS.get().intValue());
        fx.safeGetUniform("Extra").set(Config.FLASH_SHADOWS.get() ? 1F : 0F, ambient);

        pass.process(event.getPartialTick());

        // On recopie le résultat dans l'image principale, sans toucher à sa profondeur
        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, copy.frameBufferId);
        GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, main.frameBufferId);
        GL30.glBlitFramebuffer(0, 0, w, h, 0, 0, w, h, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);
        main.bindWrite(true);
        RenderSystem.disableBlend();
        RenderSystem.enableDepthTest();
        RenderSystem.depthMask(true);
    }

    /**
     * Même transformation que celle appliquée au modèle de l'arme (voir ClientEvents.onHand) :
     * le faisceau suit donc la visée libre, l'inertie et le recul exactement comme l'arme.
     */
    static void computeLight(LocalPlayer player, Vector3f origin, Vector3f direction) {
        double hand = com.tacz.guns.client.event.CameraSetupEvent.ITEM_MODEL_FOV_DYNAMICS.get();
        double world = com.tacz.guns.client.event.CameraSetupEvent.WORLD_FOV_DYNAMICS.get();
        float k = 1F;
        if (hand > 1 && world > 1) {
            k = (float) (Math.tan(Math.toRadians(hand) / 2) / Math.tan(Math.toRadians(world) / 2));
        }
        float cos = Mth.cos(player.getXRot() * Mth.DEG_TO_RAD);
        float r = Motion.retract;

        Matrix4f m = new Matrix4f();
        m.rotateY(-Motion.offYaw * cos * k * Mth.DEG_TO_RAD);
        m.rotateX(-Motion.offPitch * k * Mth.DEG_TO_RAD);
        m.translate(
                Mth.clamp(Motion.px.x, -0.2F, 0.2F) + Motion.bobX,
                Mth.clamp(Motion.py.x, -0.22F, 0.22F) + Motion.bobY + Motion.breath * 0.003F,
                Mth.clamp(Motion.pz.x, -0.15F, 0.2F) + 0.18F * r);
        m.translate(0.15F, -0.2F, -0.35F);
        m.rotateY(-Mth.clamp(Motion.yaw.x, -12F, 12F) * Mth.DEG_TO_RAD);
        m.rotateX((-Mth.clamp(Motion.pitch.x, -10F, 10F) + Motion.breath * 0.25F + 25F * r) * Mth.DEG_TO_RAD);
        m.rotateZ(Mth.clamp(Motion.roll.x, -22F, 22F) * Mth.DEG_TO_RAD);
        m.translate(-0.15F, 0.2F, 0.35F);

        // Point de montage de la lampe : sous le canon, à droite en tir à la hanche, au centre en visée
        float a = Motion.aimingProgress;
        Vector3f mount = new Vector3f(Mth.lerp(a, 0.17F, 0.0F), Mth.lerp(a, -0.20F, -0.09F), -0.60F);
        m.transformPosition(mount);
        m.transformDirection(direction.set(0F, 0F, -1F));

        // Le modèle de la main a son propre champ de vision : on le convertit en champ de vision du monde
        origin.set(mount.x / k, mount.y / k, mount.z);
        direction.set(direction.x / k, direction.y / k, direction.z).normalize();
    }

    // ---------------------------------------------------------------- utilitaires

    static boolean overlayMode() {
        Config.FlashMode mode = Config.FLASH_MODE.get();
        return mode == Config.FlashMode.OVERLAY || (mode == Config.FlashMode.AUTO && shaderPackActive());
    }

    static boolean shaderPackActive() {
        if (!irisChecked) {
            irisChecked = true;
            for (String name : new String[]{"net.irisshaders.iris.api.v0.IrisApi", "net.coderbot.iris.api.v0.IrisApi"}) {
                try {
                    Class<?> api = Class.forName(name);
                    irisInstance = api.getMethod("getInstance");
                    irisInUse = api.getMethod("isShaderPackInUse");
                    break;
                } catch (Throwable ignored) {
                    // Oculus / Iris absent : rendu vanilla
                }
            }
        }
        if (irisInstance == null) return false;
        try {
            return (boolean) irisInUse.invoke(irisInstance.invoke(null));
        } catch (Throwable t) {
            return false;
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
