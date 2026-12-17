package fr.bodyfeel;

import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.config.ModConfig;

@Mod(BodyFeel.ID)
public class BodyFeel {
    public static final String ID = "tacz_bodyfeel";

    public BodyFeel() {
        ModLoadingContext.get().registerConfig(ModConfig.Type.CLIENT, Config.SPEC,
                "tacz_bodyfeel-v2-client.toml");
    }
}
