package fr.bodyfeel;

import net.minecraftforge.common.ForgeConfigSpec;

public final class Config {
    public static final ForgeConfigSpec SPEC;
    public static final ForgeConfigSpec.BooleanValue ENABLED, HIDE_CROSSHAIR;
    public static final ForgeConfigSpec.DoubleValue ZONE_YAW, ZONE_PITCH, ZONE_AIM, RECENTER,
            MOMENTUM, INERTIA, CAMERA_BOB, FIRE_KICK,
            FLASH_RANGE, FLASH_INNER, FLASH_OUTER, FLASH_INTENSITY, FLASH_BEAM, FLASH_DUST, FLASH_SPOT;
    public static final ForgeConfigSpec.BooleanValue FLASH_ENABLED, FLASH_NEEDS_LASER, FLASH_SHADOWS;
    public static final ForgeConfigSpec.IntValue FLASH_STEPS;
    public static final ForgeConfigSpec.EnumValue<FlashMode> FLASH_MODE;

    public enum FlashMode { AUTO, PIXEL, OVERLAY }

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();
        ENABLED = b.define("enabled", true);
        HIDE_CROSSHAIR = b.comment("Masque le viseur central (et le hitmarker)").define("hideCrosshair", true);
        ZONE_YAW = b.comment("Zone de visee libre horizontale (degres)").defineInRange("zoneYaw", 22.0, 0, 40);
        ZONE_PITCH = b.comment("Zone de visee libre verticale (degres)").defineInRange("zonePitch", 14.0, 0, 30);
        ZONE_AIM = b.comment("Part de la zone conservee en visant").defineInRange("zoneWhileAiming", 0.25, 0, 1);
        RECENTER = b.comment("Vitesse de recentrage (0 = jamais)").defineInRange("recenter", 0.0, 0, 10);
        MOMENTUM = b.comment("Poids de la visee (0 = aucun)").defineInRange("momentum", 1.0, 0, 3);
        INERTIA = b.defineInRange("inertia", 1.0, 0, 3);
        CAMERA_BOB = b.defineInRange("cameraBob", 1.0, 0, 3);
        FIRE_KICK = b.defineInRange("fireKick", 1.0, 0, 3);
        b.push("flashlight");
        FLASH_ENABLED = b.define("enabled", true);
        FLASH_NEEDS_LASER = b.comment("La lampe n'existe que si un accessoire laser est monte").define("requireLaserAttachment", true);
        FLASH_RANGE = b.comment("Portee en blocs").defineInRange("range", 48.0, 5, 128);
        FLASH_INNER = b.comment("Demi-angle du coeur du faisceau (degres)").defineInRange("innerAngle", 6.0, 1, 40);
        FLASH_OUTER = b.comment("Demi-angle du halo exterieur (degres)").defineInRange("outerAngle", 20.0, 2, 60);
        FLASH_INTENSITY = b.defineInRange("intensity", 1.0, 0, 4);
        FLASH_BEAM = b.comment("Visibilite du faisceau dans l'air (0 = invisible)").defineInRange("beamVisibility", 1.0, 0, 5);
        FLASH_SHADOWS = b.comment("Ombres projetees (un peu plus lourd)").define("shadows", true);
        FLASH_STEPS = b.comment("Qualite du faisceau (0 = pas de faisceau visible)").defineInRange("beamSteps", 20, 0, 48);
        FLASH_MODE = b.comment("AUTO : eclairage par pixel sans shaderpack, mode OVERLAY des qu'un shaderpack est actif.",
                "PIXEL : toujours par pixel (invisible sous shaderpack). OVERLAY : toujours le faisceau compatible shaders.").defineEnum("mode", FlashMode.AUTO);
        FLASH_DUST = b.comment("Poussiere en suspension dans le faisceau (mode OVERLAY)").defineInRange("dust", 0.35, 0, 1);
        FLASH_SPOT = b.comment("Force de la tache de lumiere sur les surfaces (mode OVERLAY)").defineInRange("spotStrength", 1.0, 0, 3);
        b.pop();
        SPEC = b.build();
    }
}
