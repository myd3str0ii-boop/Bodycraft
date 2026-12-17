package fr.bodyfeel;

import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.client.gameplay.IClientPlayerGunOperator;
import com.tacz.guns.api.item.IGun;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/** Toute la simulation : mise à jour une fois par image, côté client uniquement. */
final class Motion {
    // Visée libre : écart en degrés entre la direction de tir et le centre de la caméra
    static float offYaw, offPitch;
    // Inertie de l'arme (rotation en degrés, position en unités de vue)
    static final Spring yaw = new Spring(), pitch = new Spring(), roll = new Spring();
    static final Spring px = new Spring(), py = new Spring(), pz = new Spring();
    // Momentum de la visée : retard en degrés sur la souris
    static final Spring lagYaw = new Spring(), lagPitch = new Spring();
    // Correction appliquée à la visée pendant cette image (pour la caméra)
    static float shiftYaw, shiftPitch;
    // Caméra
    static final Spring camDip = new Spring(), camRoll = new Spring();
    static float camBobPitch, camBobRoll;
    static float bobX, bobY, breath, retract;
    static boolean active;
    static float aimingProgress;

    private static boolean initialized, wasOnGround;
    private static float lastYaw, lastPitch, lastFallSpeed, walkPhase, walkAmount, time, mass = 1F;
    private static Vec3 smoothVel = Vec3.ZERO;
    private static long lastNanos;

    static void update(float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;
        long now = System.nanoTime();
        float elapsed = (now - lastNanos) / 1.0e9F;
        lastNanos = now;
        shiftYaw = shiftPitch = 0F;

        if (player == null || !Config.ENABLED.get() || !mc.options.getCameraType().isFirstPerson()
                || player.isPassenger() || elapsed > 0.5F) {
            reset();
            return;
        }
        if (mc.isPaused()) return;
        float dt = Math.min(elapsed, 0.05F);
        time += dt;

        float rawYaw = player.getYRot();
        float rawPitch = player.getXRot();
        Vec3 vel = player.getDeltaMovement(); // blocs par tick
        if (!initialized) {
            lastYaw = rawYaw;
            lastPitch = rawPitch;
            smoothVel = vel;
            wasOnGround = player.onGround();
            initialized = true;
        }
        // Mouvement demandé par la souris (et le recul) depuis la dernière image
        float inputYaw = Mth.wrapDegrees(rawYaw - lastYaw);
        float inputPitch = rawPitch - lastPitch;
        if (Math.abs(inputYaw) > 120F || Math.abs(inputPitch) > 90F) { // téléportation
            lagYaw.reset();
            lagPitch.reset();
            inputYaw = inputPitch = offYaw = offPitch = 0F;
        }
        lastYaw = rawYaw;
        lastPitch = rawPitch;

        ItemStack stack = player.getMainHandItem();
        IGun gun = IGun.getIGunOrNull(stack);
        active = gun != null;
        if (!active) {
            // Arme rangée : plus de momentum, la caméra revient en douceur sur le regard
            lagYaw.reset();
            lagPitch.reset();
            float decay = (float) Math.exp(-10F * dt);
            offYaw *= decay;
            offPitch *= decay;
            camBobPitch *= decay;
            camBobRoll *= decay;
            camDip.step(dt, 14F, 0.6F);
            camRoll.step(dt, 14F, 0.6F);
            return;
        }

        mass = TimelessAPI.getClientGunIndex(gun.getGunId(stack))
                .map(index -> massOf(index.getType())).orElse(1F);
        float aiming = IClientPlayerGunOperator.fromLocalPlayer(player).getClientAimingProgress(partialTick);
        aimingProgress = aiming;
        float zoom = Math.max(1F, gun.getAimingZoom(stack));

        // 0. Momentum : la visée suit la souris avec du retard et dépasse à l'arrêt
        lagYaw.x -= inputYaw;
        lagPitch.x -= inputPitch;
        float beforeYaw = lagYaw.x;
        float beforePitch = lagPitch.x;
        float momentum = Config.MOMENTUM.get().floatValue();
        if (momentum > 0.01F) {
            float response = 8F / (Mth.sqrt(mass) * momentum) * Mth.lerp(aiming, 1F, 1.8F);
            float damping = Mth.lerp(aiming, 0.52F, 0.75F);
            lagYaw.step(dt, response, damping);
            lagPitch.step(dt, response, damping);
        } else {
            lagYaw.reset();
            lagPitch.reset();
        }
        float dYaw = lagYaw.x - beforeYaw;
        float dPitch = lagPitch.x - beforePitch;
        shiftYaw = dYaw - inputYaw;
        float newPitch = rawPitch + dPitch - inputPitch;
        if (Math.abs(newPitch) > 90F) {
            newPitch = Mth.clamp(newPitch, -90F, 90F);
            lagPitch.reset();
        }
        shiftPitch = newPitch - rawPitch;
        player.setYRot(rawYaw + shiftYaw);
        player.setXRot(newPitch);
        player.yRotO += shiftYaw;
        player.xRotO += shiftPitch;
        lastYaw = rawYaw + shiftYaw;
        lastPitch = newPitch;
        float aimYaw = lastYaw;

        // 1. Visée libre : l'arme bouge d'abord, la caméra suit une fois le bord atteint
        offYaw += dYaw;
        offPitch += dPitch;
        float keep = (float) Math.exp(-Config.RECENTER.get().floatValue() * dt);
        offYaw *= keep;
        offPitch *= keep;
        float zoneScale = Mth.lerp(aiming, 1F, Config.ZONE_AIM.get().floatValue() / zoom);
        float zx = Config.ZONE_YAW.get().floatValue() * zoneScale;
        float zy = Config.ZONE_PITCH.get().floatValue() * zoneScale;
        if (zx < 0.001F || zy < 0.001F) {
            offYaw = offPitch = 0F;
        } else {
            float norm = Mth.sqrt(Mth.square(offYaw / zx) + Mth.square(offPitch / zy));
            if (norm > 1F) {
                offYaw /= norm;
                offPitch /= norm;
            }
        }

        // 2. Roulis de l'arme dans les virages
        float gain = 9F * Config.INERTIA.get().floatValue() * (1F - 0.85F * aiming) / zoom;
        roll.v -= Mth.clamp(dYaw, -30F, 30F) * gain;

        // 3. Accélérations du corps (vitesse lissée, car le jeu la calcule à 20 Hz)
        Vec3 previous = smoothVel;
        smoothVel = previous.add(vel.subtract(previous).scale(1D - Math.exp(-14D * dt)));
        Vec3 dv = smoothVel.subtract(previous);
        float rad = aimYaw * Mth.DEG_TO_RAD;
        Vec3 right = new Vec3(-Mth.cos(rad), 0, -Mth.sin(rad));
        Vec3 forward = new Vec3(-Mth.sin(rad), 0, Mth.cos(rad));
        float body = 8F * Config.INERTIA.get().floatValue() * (1F - 0.7F * aiming);
        px.v -= (float) dv.dot(right) * body;
        py.v -= (float) dv.y * body;
        pz.v += (float) dv.dot(forward) * body;

        boolean onGround = player.onGround();
        if (onGround && !wasOnGround) {
            camDip.v += Math.min(lastFallSpeed, 1F) * 70F * Config.CAMERA_BOB.get().floatValue();
        }
        wasOnGround = onGround;
        lastFallSpeed = (float) Math.max(0, -vel.y);

        // 4. Pas, respiration, inclinaison latérale
        float speed = (float) Math.sqrt(smoothVel.x * smoothVel.x + smoothVel.z * smoothVel.z);
        float target = onGround ? Mth.clamp(speed / 0.22F, 0F, 1.4F) : 0F;
        walkAmount += (target - walkAmount) * (1F - (float) Math.exp(-8F * dt));
        walkPhase += speed * 20F * dt * 2.8F;
        float steady = 1F - 0.8F * aiming;
        bobX = Mth.sin(walkPhase) * 0.012F * walkAmount * steady;
        bobY = -Math.abs(Mth.cos(walkPhase)) * 0.010F * walkAmount * steady;
        breath = Mth.sin(time * 1.7F) * steady;

        float cam = Config.CAMERA_BOB.get().floatValue() * (1F - 0.7F * aiming);
        float side = (float) smoothVel.dot(right) / 0.22F;
        camBobPitch = Math.abs(Mth.sin(walkPhase)) * 0.55F * walkAmount * cam;
        camBobRoll = (Mth.sin(walkPhase) * 0.6F * walkAmount + side * 1.2F) * cam;

        // 5. L'arme se rétracte près d'un mur
        HitResult hit = player.pick(1.2D, partialTick, false);
        float wall = 0F;
        if (hit.getType() == HitResult.Type.BLOCK) {
            double distance = hit.getLocation().distanceTo(player.getEyePosition(partialTick));
            wall = Mth.clamp((float) (1.2D - distance) / 0.8F, 0F, 1F) * (1F - aiming);
        }
        retract += (wall - retract) * (1F - (float) Math.exp(-10F * dt));

        float freq = 9F / Mth.sqrt(mass);
        yaw.step(dt, freq, 0.62F);
        pitch.step(dt, freq, 0.62F);
        roll.step(dt, freq * 0.85F, 0.5F);
        px.step(dt, freq, 0.45F);
        py.step(dt, freq, 0.45F);
        pz.step(dt, freq * 1.3F, 0.7F);
        camDip.step(dt, 14F, 0.6F);
        camRoll.step(dt, 14F, 0.6F);
    }

    /** Impulsion de tir, purement visuelle (le recul de TACZ reste actif). */
    static void fire() {
        if (!active) return;
        float k = Config.FIRE_KICK.get().floatValue() / Mth.sqrt(mass);
        float random = (float) Math.random() * 2F - 1F;
        pz.v += 0.9F * k;
        pitch.v -= 45F * k;
        yaw.v += 25F * k * random;
        roll.v += 50F * k * random;
        camRoll.v += 14F * k * random;
    }

    private static float massOf(String type) {
        return switch (type) {
            case "pistol" -> 0.6F;
            case "smg" -> 0.8F;
            case "shotgun" -> 1.15F;
            case "sniper" -> 1.35F;
            case "mg", "rpg" -> 1.7F;
            default -> 1F;
        };
    }

    private static void reset() {
        initialized = false;
        active = false;
        aimingProgress = 0F;
        lagYaw.reset();
        lagPitch.reset();
        offYaw = offPitch = camBobPitch = camBobRoll = bobX = bobY = breath = retract = 0F;
        yaw.reset();
        pitch.reset();
        roll.reset();
        px.reset();
        py.reset();
        pz.reset();
        camDip.reset();
        camRoll.reset();
    }
}
