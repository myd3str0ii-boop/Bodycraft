package fr.bodyfeel;

import com.tacz.guns.entity.EntityKineticBullet;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/** Supprime toute dispersion des balles tirées par un joueur (chevrotines comprises). Agit côté serveur. */
@Mod.EventBusSubscriber(modid = BodyFeel.ID)
public final class NoSpread {
    @SubscribeEvent
    public static void onBulletSpawn(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide() || event.loadedFromDisk()
                || !(event.getEntity() instanceof EntityKineticBullet bullet)
                || !(bullet.getOwner() instanceof Player shooter)) {
            return;
        }
        // TACZ ajoute l'élan du tireur à la balle : on l'isole pour garder la vitesse d'origine
        Vec3 motion = shooter.getDeltaMovement();
        Vec3 inherited = new Vec3(motion.x, shooter.onGround() ? 0 : motion.y, motion.z);
        double speed = bullet.getDeltaMovement().subtract(inherited).length();

        Vec3 aim = Vec3.directionFromRotation(shooter.getXRot(), shooter.getYRot());
        bullet.setDeltaMovement(aim.scale(speed));
        bullet.setYRot((float) Mth.atan2(aim.x, aim.z) * Mth.RAD_TO_DEG);
        bullet.setXRot((float) Mth.atan2(aim.y, aim.horizontalDistance()) * Mth.RAD_TO_DEG);
        bullet.yRotO = bullet.getYRot();
        bullet.xRotO = bullet.getXRot();
    }
}
