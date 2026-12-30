package com.custom.zombieoverhaul;

import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.monster.Zombie;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;

/**
 * ИИ класса «Прыгун» (Leaper):
 * когда цель находится на дистанции 3.5–11 блоков в прямой видимости,
 * зомби делает резкий прыжок-рывок по дуге прямо на цель.
 */
public class ZombieLeapAtTargetGoal extends Goal {
    private static final double MIN_LEAP_DIST_SQR = 3.5D * 3.5D;
    private static final double MAX_LEAP_DIST_SQR = 11.0D * 11.0D;

    private final Zombie zombie;
    private int cooldownTicks = 20;

    public ZombieLeapAtTargetGoal(Zombie zombie) {
        this.zombie = zombie;
        this.setFlags(EnumSet.of(Flag.JUMP, Flag.MOVE));
    }

    @Override
    public boolean canUse() {
        if (this.cooldownTicks > 0) {
            --this.cooldownTicks;
            return false;
        }
        if (!this.zombie.onGround() || this.zombie.isInWater()) {
            return false;
        }

        LivingEntity target = this.zombie.getTarget();
        if (target == null || !target.isAlive()) {
            return false;
        }

        double distSqr = this.zombie.distanceToSqr(target);
        if (distSqr < MIN_LEAP_DIST_SQR || distSqr > MAX_LEAP_DIST_SQR) {
            return false;
        }

        // Не прыгаем сквозь стены — нужна прямая видимость
        return this.zombie.getSensing().hasLineOfSight(target);
    }

    @Override
    public boolean canContinueToUse() {
        return false;
    }

    @Override
    public void start() {
        LivingEntity target = this.zombie.getTarget();
        if (target == null) return;

        Vec3 from = this.zombie.position();
        Vec3 to = target.position();
        double dx = to.x - from.x;
        double dy = to.y - from.y;
        double dz = to.z - from.z;
        double horiz = Math.sqrt(dx * dx + dz * dz);
        if (horiz < 0.01D) return;

        // Расчёт скорости прыжка в зависимости от дистанции и перепада высот
        double horizSpeed = Math.min(1.05D, 0.52D + horiz * 0.055D);
        double vy = 0.48D + Math.max(0.0D, Math.min(0.28D, dy * 0.09D));

        Vec3 currentVel = this.zombie.getDeltaMovement();
        this.zombie.setDeltaMovement(
                (dx / horiz) * horizSpeed + currentVel.x * 0.2D,
                vy,
                (dz / horiz) * horizSpeed + currentVel.z * 0.2D
        );
        this.zombie.hasImpulse = true;
        this.zombie.getLookControl().setLookAt(target, 30.0F, 30.0F);

        this.zombie.level().playSound(
                null,
                this.zombie.blockPosition(),
                SoundEvents.ZOMBIE_AMBIENT,
                SoundSource.HOSTILE,
                1.0F,
                1.35F + this.zombie.getRandom().nextFloat() * 0.2F
        );

        // Перезарядка прыжка: 3.5 – 5 секунд
        this.cooldownTicks = 70 + this.zombie.getRandom().nextInt(30);
    }
}
