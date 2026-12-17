package fr.bodyfeel;

import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterShadersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.io.IOException;

/** Shaders « core » du mode overlay (faisceau et tache de lumière). */
@Mod.EventBusSubscriber(modid = BodyFeel.ID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class FlashlightShaders {
    @SubscribeEvent
    public static void register(RegisterShadersEvent event) throws IOException {
        event.registerShader(new ShaderInstance(event.getResourceProvider(),
                new ResourceLocation(BodyFeel.ID, "flashlight_beam"), DefaultVertexFormat.POSITION),
                shader -> FlashlightOverlay.beam = shader);
        event.registerShader(new ShaderInstance(event.getResourceProvider(),
                new ResourceLocation(BodyFeel.ID, "flashlight_spot_mul"), DefaultVertexFormat.POSITION_COLOR),
                shader -> FlashlightOverlay.spotMul = shader);
        event.registerShader(new ShaderInstance(event.getResourceProvider(),
                new ResourceLocation(BodyFeel.ID, "flashlight_spot_add"), DefaultVertexFormat.POSITION_COLOR),
                shader -> FlashlightOverlay.spotAdd = shader);
    }
}
