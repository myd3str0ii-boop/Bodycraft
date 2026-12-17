package fr.bodyfeel;

import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderGuiEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid = BodyFeel.ID, value = Dist.CLIENT)
public final class FlashlightEvents {
    @SubscribeEvent
    public static void onTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        while (FlashlightKeys.TOGGLE.consumeClick()) {
            Flashlight.toggle();
        }
    }

    @SubscribeEvent
    public static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_LEVEL) {
            Flashlight.render(event);
        }
    }

    /** Mode overlay : le faisceau est dessiné une fois la chaîne de shaders terminée, juste avant l'interface. */
    @SubscribeEvent
    public static void onGuiPre(RenderGuiEvent.Pre event) {
        FlashlightOverlay.draw(Minecraft.getInstance());
    }

    /** Interface masquée (F1) : l'événement ci-dessus n'a pas lieu, on dessine en fin d'image. */
    @SubscribeEvent
    public static void onRenderTick(TickEvent.RenderTickEvent event) {
        Minecraft mc = Minecraft.getInstance();
        if (event.phase == TickEvent.Phase.END && mc.screen == null) {
            FlashlightOverlay.draw(mc);
        }
    }
}
