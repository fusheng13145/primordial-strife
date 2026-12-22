package com.strife.combat;

import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * 法术弹道实体（docs/07 §7 M2"法术弹道系统"，M2 准出"法术延迟 &lt;100ms"）：施法意图当刻生成、
 * 参数全部来自法术产物（speed/gravity/range/pierce_count/aoe），服务端权威——客户端只看位置同步。
 *
 * <p>生命周期契约（docs/07 §7"实体对象池 ≤64 同屏、超距回收"的 MC 语义落地）：
 *
 * <ul>
 *   <li>飞满产物射程即 {@code discard()}（超距回收）；存档不持久化弹道（{@link #shouldBeSaved()} false）——
 *       一次性实体跨存档保留只会留下"存档里的幽灵弹"；
 *   <li>同屏上限 64 由施法入口 {@code Spells#cast} 强制（超过即拒绝施法并说明原因），本实体不做池化复用—— MC 实体复用会撞
 *       entityId/同步状态，丢弃重建才是引擎内正确的"池"；
 *   <li>命中：直击实体结算伤害并按 pierce_count 穿透；AOE（aoe_radius_blocks &gt; 0）在消散点对半径内实体
 *       一次性结算（半伤）。伤害源挂施法者，击杀进标准击杀事件链（妖兽/任务 kill 共用）。
 * </ul>
 */
public class SpellProjectile extends Projectile
        implements net.minecraft.world.entity.projectile.ItemSupplier {

    /** 同屏上限（docs/07 §7"≤64 同屏"——施法入口强制）。 */
    public static final int MAX_ALIVE = 64;

    private double damage;
    private double maxRange;
    private int pierceLeft;
    private float aoeRadius;
    private double gravityPerTick;
    private Vec3 origin = Vec3.ZERO;
    private String spellId = "";
    private String element = "";

    /** 已结算过直击的目标 UUID：穿透飞行期间不会每刻重复打同一个目标，消散 AOE 也不再对已直击目标重复半伤。 */
    private final java.util.Set<java.util.UUID> hitEntities = new java.util.HashSet<>();

    public SpellProjectile(EntityType<? extends SpellProjectile> type, Level level) {
        super(type, level);
    }

    /** 施法入口在生成后立即调用的完整初始化（同一 tick 内完成——M2 延迟契约路径）。 */
    public void setup(
            String spellId,
            LivingEntity owner,
            Vec3 direction,
            double damage,
            double speed,
            double gravity,
            double maxRange,
            int pierceCount,
            float aoeRadius,
            String element) {
        this.spellId = spellId;
        this.element = element == null ? "" : element;
        this.setOwner(owner);
        this.damage = damage;
        this.maxRange = maxRange;
        this.pierceLeft = pierceCount;
        this.aoeRadius = aoeRadius;
        this.gravityPerTick = gravity;
        this.origin = owner.getEyePosition();
        this.setPos(origin.x, origin.y, origin.z);
        this.setDeltaMovement(direction.normalize().scale(speed));
        this.hasImpulse = true;
    }

    public String spellId() {
        return spellId;
    }

    @Override
    public void tick() {
        super.tick();
        HitResult hit = ProjectileUtil.getHitResultOnMoveVector(this, this::canHitEntity);
        if (hit.getType() != HitResult.Type.MISS) {
            this.onHit(hit);
        }
        if (this.isRemoved()) {
            return;
        }
        Vec3 motion = this.getDeltaMovement();
        // gravity 来自产物（每刻下坠系数），终端速度钳到 -2 防无限加速
        double vy = Math.max(-2.0, motion.y - gravityPerTick);
        this.setDeltaMovement(motion.x, vy, motion.z);
        if (this.origin.distanceTo(this.position()) >= maxRange) {
            detonate(this.position());
            return;
        }
        this.setPos(this.position().add(this.getDeltaMovement()));
    }

    @Override
    protected boolean canHitEntity(Entity entity) {
        return super.canHitEntity(entity) && !hitEntities.contains(entity.getUUID());
    }

    @Override
    protected void onHitEntity(EntityHitResult result) {
        super.onHitEntity(result);
        Entity target = result.getEntity();
        hitEntities.add(target.getUUID());
        boolean damaged = target.hurt(damageSource(), (float) damage);
        if (!damaged) {
            return; // 无敌帧/免疫未掉血：穿过该目标但不消耗穿透次数、不炸点
        }
        feedback(target.position(), 0.5f, 4);
        if (pierceLeft > 0) {
            pierceLeft--;
            return;
        }
        detonate(this.position());
    }

    /** 方块碰撞收口：撞上地形立即在命中点消散结算 AOE 并回收，不再穿墙继续飞。 */
    @Override
    protected void onHitBlock(BlockHitResult result) {
        super.onHitBlock(result);
        detonate(result.getLocation());
    }

    /** 消散结算：AOE 半伤（半径 &gt; 0），排除施法者与本次已直击目标，粒子反馈，回收自身。 */
    private void detonate(Vec3 center) {
        if (aoeRadius > 0 && this.level() instanceof ServerLevel server) {
            AABB box = new AABB(center, center).inflate(aoeRadius);
            for (Entity target :
                    server.getEntitiesOfClass(
                            LivingEntity.class,
                            box,
                            e -> e != this.getOwner() && this.canHitEntity(e))) {
                target.hurt(damageSource(), (float) SpellMath.aoeDamage(damage));
            }
        }
        feedback(center, 1.0f, 8);
        this.discard();
    }

    /**
     * P1-09 命中反馈：元素粒子 + 命中音效（vanilla 常量，缺库不崩——见 {@link SpellImpactFeedback}）。
     * 直击音量低（0.5），消散音量足（1.0）；粒子数直击少、消散多。
     */
    private void feedback(Vec3 center, float volumeScale, int particleCount) {
        feedback(this.level(), element, center, volumeScale, particleCount);
    }

    static void feedback(
            net.minecraft.world.level.Level level,
            String element,
            Vec3 center,
            float volumeScale,
            int particleCount) {
        if (level instanceof ServerLevel server) {
            SpellImpactFeedback.Impact impact = SpellImpactFeedback.forElement(element);
            server.sendParticles(
                    impact.particle(),
                    center.x,
                    center.y,
                    center.z,
                    particleCount,
                    0.2,
                    0.2,
                    0.2,
                    0.05);
            server.sendParticles(
                    ParticleTypes.CRIT, center.x, center.y, center.z, 4, 0.2, 0.2, 0.2, 0.05);
            server.playSound(
                    null,
                    center.x,
                    center.y,
                    center.z,
                    impact.sound(),
                    SoundSource.NEUTRAL,
                    impact.volume() * volumeScale,
                    impact.pitch());
        }
    }

    private DamageSource damageSource() {
        LivingEntity owner = this.getOwner() instanceof LivingEntity living ? living : null;
        return this.level().damageSources().mobProjectile(this, owner);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        // 弹道无同步自定义数据：位置由 Projectile 基类同步，参数只在服务端。
    }

    @Override
    protected void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        // 弹道不持久化（shouldBeSaved false），此分支仅为编译完整性。
    }

    @Override
    protected void addAdditionalSaveData(CompoundTag tag) {
        // 同上。
    }

    @Override
    public boolean shouldBeSaved() {
        return false;
    }

    /** 弹道的客户端渲染物：原版火焰弹（04 §7 占位资产策略——借原版贴图，火球术视觉；per-法术贴图 属美术管线迭代）。只影响显示，不影响服务端判定。 */
    @Override
    public net.minecraft.world.item.ItemStack getItem() {
        return new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.FIRE_CHARGE);
    }
}
