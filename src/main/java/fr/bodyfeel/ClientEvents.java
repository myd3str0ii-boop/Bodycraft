package fr.bodyfeel;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.tacz.guns.api.client.event.BeforeRenderHandEvent;
import com.tacz.guns.api.event.common.GunFireEvent;
import com.tacz.guns.client.event.CameraSetupEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderGuiOverlayEvent;
import net.minecraftforge.client.event.ViewportEvent;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid = BodyFeel.ID, value = Dist.CLIENT)
public final class ClientEvents {
    private static boolean crosshairPushed;

    /** La caméra est décalée par rapport à la direction de tir (celle du joueur). */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onCamera(ViewportEvent.ComputeCameraAngles event) {
        Motion.update((float) event.getPartialTick());
        event.setYaw(event.getYaw() + Motion.shiftYaw - Motion.offYaw);
        event.setPitch(Mth.clamp(event.getPitch() + Motion.shiftPitch - Motion.offPitch + Motion.camBobPitch + Motion.camDip.x,
                -90F, 90F));
        event.setRoll(event.getRoll() + Motion.camBobRoll + Motion.camRoll.x);
    }

    /** Transformations de l'arme. Aucune simulation ici : ce code peut tourner deux fois par image. */
    @SubscribeEvent
    public static void onHand(BeforeRenderHandEvent event) {
        if (!Motion.active || Minecraft.getInstance().player == null) return;
        PoseStack pose = event.getPoseStack();

        // La main et le monde n'ont pas le même FOV : on compense pour que le canon reste juste
        double hand = CameraSetupEvent.ITEM_MODEL_FOV_DYNAMICS.get();
        double world = CameraSetupEvent.WORLD_FOV_DYNAMICS.get();
        float k = 1F;
        if (hand > 1 && world > 1) {
            k = (float) (Math.tan(Math.toRadians(hand) / 2) / Math.tan(Math.toRadians(world) / 2));
        }
        float cos = Mth.cos(Minecraft.getInstance().player.getXRot() * Mth.DEG_TO_RAD);
        pose.mulPose(Axis.YP.rotationDegrees(-Motion.offYaw * cos * k));
        pose.mulPose(Axis.XP.rotationDegrees(-Motion.offPitch * k));

        float r = Motion.retract;
        pose.translate(
                Mth.clamp(Motion.px.x, -0.2F, 0.2F) + Motion.bobX,
                Mth.clamp(Motion.py.x, -0.22F, 0.22F) + Motion.bobY + Motion.breath * 0.003F,
                Mth.clamp(Motion.pz.x, -0.15F, 0.2F) + 0.18F * r);

        // Rotation d'inertie autour de la poignée, et non autour de l'oeil
        pose.translate(0.15F, -0.2F, -0.35F);
        pose.mulPose(Axis.YP.rotationDegrees(-Mth.clamp(Motion.yaw.x, -12F, 12F)));
        pose.mulPose(Axis.XP.rotationDegrees(
                -Mth.clamp(Motion.pitch.x, -10F, 10F) + Motion.breath * 0.25F + 25F * r));
        pose.mulPose(Axis.ZP.rotationDegrees(Mth.clamp(Motion.roll.x, -22F, 22F)));
        pose.translate(-0.15F, 0.2F, 0.35F);
    }

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void onFire(GunFireEvent event) {
        if (event.getLogicalSide().isClient() && event.getShooter() == Minecraft.getInstance().player) {
            Motion.fire();
        }
    }

    // TACZ dessine son viseur même si l'événement est annulé : on le pousse hors de l'écran
    @SubscribeEvent(priority = EventPriority.HIGHEST, receiveCanceled = true)
    public static void beforeCrosshair(RenderGuiOverlayEvent.Pre event) {
        if (Motion.active && Config.HIDE_CROSSHAIR.get()
                && event.getOverlay().id().equals(VanillaGuiOverlay.CROSSHAIR.id())) {
            event.getGuiGraphics().pose().pushPose();
            event.getGuiGraphics().pose().translate(100000F, 0F, 0F);
            crosshairPushed = true;
        }
    }

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void afterCrosshair(RenderGuiOverlayEvent.Pre event) {
        if (crosshairPushed && event.getOverlay().id().equals(VanillaGuiOverlay.CROSSHAIR.id())) {
            event.getGuiGraphics().pose().popPose();
            crosshairPushed = false;
        }
    }
}
