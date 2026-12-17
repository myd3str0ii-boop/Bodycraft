package fr.bodyfeel;

import net.minecraftforge.common.ForgeConfigSpec;

public final class Config {
    public static final ForgeConfigSpec SPEC;
    public static final ForgeConfigSpec.BooleanValue ENABLED, HIDE_CROSSHAIR;
    public static final ForgeConfigSpec.DoubleValue ZONE_YAW, ZONE_PITCH, ZONE_AIM, RECENTER,
            INERTIA, CAMERA_BOB, FIRE_KICK;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();
        ENABLED = b.define("enabled", true);
        HIDE_CROSSHAIR = b.comment("Masque le viseur central (et le hitmarker)").define("hideCrosshair", true);
        ZONE_YAW = b.comment("Zone de visee libre horizontale (degres)").defineInRange("zoneYaw", 9.0, 0, 30);
        ZONE_PITCH = b.comment("Zone de visee libre verticale (degres)").defineInRange("zonePitch", 6.0, 0, 30);
        ZONE_AIM = b.comment("Part de la zone conservee en visant").defineInRange("zoneWhileAiming", 0.12, 0, 1);
        RECENTER = b.comment("Vitesse de recentrage (0 = jamais)").defineInRange("recenter", 0.0, 0, 10);
        INERTIA = b.defineInRange("inertia", 1.0, 0, 3);
        CAMERA_BOB = b.defineInRange("cameraBob", 1.0, 0, 3);
        FIRE_KICK = b.defineInRange("fireKick", 1.0, 0, 3);
        SPEC = b.build();
    }
}
