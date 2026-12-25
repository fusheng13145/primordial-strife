package com.strife.combat;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

/**
 * 妖兽技能释放（docs/07 §7 M2"技能释放"，D5 占位：原版粒子，妖形专属技能属美术管线迭代）。
 *
 * <p>行为：索敌到中距目标（&gt;2.5 且 ≤ {@code range}，近战已覆盖近距）→ 短暂蓄力（{@code windup} 拍，P1-10 预警：全程 电火花前摇粒子 +
 * 对范围内玩家动作栏提示一次）→ 对自身周围 {@code aoeRadius} 内所有生物造成 {@code 攻击伤害 × damageMultiplier} 的 AOE 并播放占位粒子，
 * 然后进入冷却。突进感由蓄力粒子 + 瞬时 AOE 表达，不引入新实体/资产（与 04 §7 占位资产策略一致）。
 *
 * <p>与近战 {@code MeleeAttackGoal}（优先级 2）不冲突：本目标优先级 3，且仅在目标落于近战盲区时 {@code canUse}， 否则直接让近战接管。
 *
 * <p>时序全部委托 {@link BeastSkillTimeline}（P1-10）：冷却按绝对 tick 记账——修掉"冷却靠 tick 递减、释放后目标停转
 * 就永不再转"的一生一次缺陷；数值（12/80/半径/倍率）仍是 NUMBERS [拟] 口径的硬编码占位，改动随 G-5 批次。
 */
public class BeastSkillGoal extends Goal {

    private final StrifeMonster mob;
    private final double range;
    private final double aoeRadius;
    private final double damageMultiplier;
    private final BeastSkillTimeline timeline;

    /** 起手锁定的预警圈中心（目标脚下位置）：12 刻蓄力是给玩家走出圈的时间，爆发落在真实预警圈内而非灵宠脚下。 */
    private net.minecraft.world.phys.Vec3 skillCenter;

    public BeastSkillGoal(StrifeMonster mob) {
        this(mob, 80, 10.0, 2.5, 1.5);
    }

    public BeastSkillGoal(
            StrifeMonster mob,
            int cooldownTicks,
            double range,
            double aoeRadius,
            double damageMultiplier) {
        this.mob = mob;
        this.range = range;
        this.aoeRadius = aoeRadius;
        this.damageMultiplier = damageMultiplier;
        this.timeline = new BeastSkillTimeline(12, cooldownTicks);
    }

    @Override
    public boolean canUse() {
        LivingEntity target = mob.getTarget();
        if (target == null || !target.isAlive()) {
            return false;
        }
        double d = mob.distanceTo(target);
        // 近战覆盖 2.5 格内；本技能只填 2.5~range 的盲区。
        if (d > range || d <= 2.5) {
            return false;
        }
        return timeline.offCooldown(mob.tickCount);
    }

    @Override
    public void start() {
        if (!timeline.tryStart(mob.tickCount)) {
            return;
        }
        LivingEntity target = mob.getTarget();
        skillCenter = target != null ? target.position() : mob.position();
        if (target != null) {
            mob.getLookControl().setLookAt(target, 30.0f, 30.0f);
        }
        warnNearbyPlayers();
        spawnCastParticles();
    }

    @Override
    public void tick() {
        switch (timeline.tick(mob.tickCount)) {
            case CHARGING -> {
                spawnChargeParticles();
                spawnGroundTelegraph();
            }
            case RELEASE -> release();
            case IDLE -> {}
        }
    }

    @Override
    public boolean canContinueToUse() {
        return timeline.winding();
    }

    @Override
    public void stop() {
        // 蓄力被打断：不释放、不进冷却（可立即重试）——原语义，由时序机保证。
        timeline.abort();
        skillCenter = null;
    }

    /**
     * 预警圈爆发：在起手锁定的 skillCenter 按 aoeRadius 结算 AOE（修复原先中距 2.5~10 格触发却在自身 2.5 格自爆、
     * 远程目标根本吃不到伤害的问题）。灵宠爆发不伤玩家与同主灵宠，避免帮倒忙。
     */
    private void release() {
        net.minecraft.world.phys.Vec3 center = skillCenter != null ? skillCenter : mob.position();
        double dmg = mob.getAttributeValue(Attributes.ATTACK_DAMAGE) * damageMultiplier;
        AABB box = new AABB(center, center).inflate(aoeRadius);
        boolean tamed = mob.isTamed();
        java.util.UUID ownerId = mob.ownerUuid();
        if (mob.level() instanceof ServerLevel server) {
            for (LivingEntity e : server.getEntitiesOfClass(LivingEntity.class, box)) {
                java.util.UUID targetOwner =
                        e instanceof StrifeMonster other ? other.ownerUuid() : null;
                if (e != mob
                        && e.isAlive()
                        && isSkillTargetAffected(
                                e instanceof Player, tamed, ownerId, targetOwner)) {
                    e.hurt(mob.damageSources().mobAttack(mob), (float) dmg);
                }
            }
            server.sendParticles(
                    ParticleTypes.CLOUD,
                    center.x,
                    center.y + 0.4,
                    center.z,
                    14,
                    aoeRadius * 0.5,
                    0.3,
                    aoeRadius * 0.5,
                    0.05);
        }
        skillCenter = null;
        timeline.commitCooldown(mob.tickCount);
    }

    /** 纯函数友伤过滤：灵宠不炸玩家、不炸同主灵宠；野生妖兽照常炸圈内的玩家与敌对阵营。 */
    static boolean isSkillTargetAffected(
            boolean targetIsPlayer,
            boolean mobTamed,
            java.util.UUID mobOwner,
            java.util.UUID targetOwner) {
        if (targetIsPlayer) {
            return !mobTamed;
        }
        return !mobTamed
                || mobOwner == null
                || targetOwner == null
                || !mobOwner.equals(targetOwner);
    }

    /** P1-10 预警：起手时对真实预警圈内的玩家动作栏提示一次（圈外玩家不被误导刷屏）。 */
    private void warnNearbyPlayers() {
        if (mob.level() instanceof ServerLevel server) {
            net.minecraft.world.phys.Vec3 center =
                    skillCenter != null ? skillCenter : mob.position();
            for (Player p :
                    server.getEntitiesOfClass(
                            Player.class, new AABB(center, center).inflate(aoeRadius))) {
                p.displayClientMessage(
                        Component.translatable("gui.strife.combat.beast_windup"), true);
            }
        }
    }

    /** 起手瞬间的蓄力迸发（D5 占位粒子）。 */
    private void spawnCastParticles() {
        if (mob.level() instanceof ServerLevel server) {
            server.sendParticles(
                    ParticleTypes.CLOUD,
                    mob.getX(),
                    mob.getY(0.6),
                    mob.getZ(),
                    6,
                    0.3,
                    0.4,
                    0.3,
                    0.02);
        }
    }

    /** P1-10 预警：整个前摇期持续电火花（每拍一小撮，12 拍 = 可读的"要炸了"窗口）。 */
    /** 预警期在预警圈地面洒电光点，让玩家看得见要炸的范围（不只是怪身上发光）。 */
    private void spawnGroundTelegraph() {
        if (mob.level() instanceof ServerLevel server && skillCenter != null) {
            server.sendParticles(
                    ParticleTypes.ELECTRIC_SPARK,
                    skillCenter.x,
                    skillCenter.y + 0.15,
                    skillCenter.z,
                    4,
                    aoeRadius * 0.85,
                    0.02,
                    aoeRadius * 0.85,
                    0.0);
        }
    }

    private void spawnChargeParticles() {
        if (mob.level() instanceof ServerLevel server) {
            server.sendParticles(
                    ParticleTypes.ELECTRIC_SPARK,
                    mob.getX(),
                    mob.getY(0.9),
                    mob.getZ(),
                    2,
                    0.4,
                    0.2,
                    0.4,
                    0.01);
        }
    }
}
