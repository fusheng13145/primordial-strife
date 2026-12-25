package com.strife.realm;

import com.strife.core.MeditationState;
import com.strife.core.StrifeAttachmentTypes;
import com.strife.core.StrifeData;
import com.strife.core.StrifeTime;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

/**
 * 打坐服务（单一职责拆分，2026-11-11）：起止意图、时间片结算、打断惩罚、顿悟——修炼主链中 "打坐"这一件事的全部逻辑。会话结算入口由 {@link
 * CultivationHandler#tick} 编排调用；命令与意图 （sit 意图）走 {@link #toggleSit}。
 *
 * <p>顿悟（[拟]）是打坐域的内生事件：入定满 30 秒后每次结算 1/100 概率按当前速率瞬得 60 秒修为—— 一次性瞬得零新状态（不引入计时增益第二机制，与丹药增益共存不互斥）。
 */
public final class MeditationService {

    /** 每玩家的位移基准（判断"打坐中是否移动"）；纯瞬态，不入档。 */
    private static final Map<UUID, Position> POSITIONS = new ConcurrentHashMap<>();

    private record Position(double x, double y, double z) {}

    // 修仙世界感·顿悟参数（[拟]，随实机校准）
    private static final int ENLIGHTEN_ONE_IN = 100;
    private static final long ENLIGHTEN_MIN_MEDITATION_TICKS = 30L * StrifeTime.TICKS_PER_SECOND;
    private static final int ENLIGHTEN_SECONDS = 60;

    MeditationService() {}

    /** 打坐起止意图（03 §4）。处境不允许时给可读的原因，而不是静默失败。 */
    public static void toggleSit(ServerPlayer player) {
        RealmTables tables = RealmTables.getOrNull(player.server);
        if (tables == null) {
            return;
        }
        long now = player.server.getTickCount();
        StrifeData data = player.getData(StrifeAttachmentTypes.PLAYER_DATA);
        RealmTables.RealmEntry realm =
                tables.realm(Math.min(data.realmOrdinal(), tables.realmCount() - 1));
        MeditationState meditation = data.meditation();

        if (meditation.active()) {
            data = settle(player, data, realm, tables, now);
            CultivationHandler.write(player, data, d -> d.withMeditation(d.meditation().stop()));
            CultivationHandler.tell(player, Component.translatable("msg.strife.sit.stop"));
            RealmViewBuilder.pushTo(player);
            return;
        }
        if (meditation.onCooldown(now)) {
            CultivationHandler.tell(
                    player,
                    Component.translatable(
                            "msg.strife.sit.cooldown",
                            secondsOf(meditation.cooldownRemaining(now))));
            return;
        }
        if (!player.onGround() || player.isInWater() || player.isDeadOrDying()) {
            CultivationHandler.tell(player, Component.translatable("msg.strife.sit.blocked"));
            return;
        }
        CultivationHandler.write(player, data, d -> d.withMeditation(meditation.start(now)));
        CultivationHandler.tell(player, Component.translatable("msg.strife.sit.start"));
        RealmViewBuilder.pushTo(player);
    }

    /** 把会话结算到当前刻：只补发"应得 − 已发"的差额（时间片结算的核心，见 {@link MeditationMath}）。 */
    static StrifeData settle(
            ServerPlayer player,
            StrifeData data,
            RealmTables.RealmEntry realm,
            RealmTables tables,
            long now) {
        MeditationState meditation = data.meditation();
        double qiPerTick = CultivationHandler.qiPerTick(player, tables, realm, data);
        int earned = MeditationMath.earnedSince(meditation.startTick(), now, qiPerTick);
        int delta = MeditationMath.settlementDelta(earned, meditation.creditedQi());
        if (delta == 0) {
            return data;
        }
        MeditationMath.Applied applied = MeditationMath.apply(data.qi(), delta, realm.qiMax());
        int credited = meditation.creditedQi() + Math.max(0, applied.applied());
        // 修仙世界感·顿悟（[拟]）：入定满 30 秒后，每次结算 1/100 概率灵台清明——按当前速率瞬得 60 秒修为。
        // 一次性瞬得，零新状态（不引入计时增益的第二套机制，与丹药增益共存不互斥）。
        int bonusQi = 0;
        long meditatedTicks = now - meditation.startTick();
        if (meditatedTicks >= ENLIGHTEN_MIN_MEDITATION_TICKS
                && player.getRandom().nextInt(ENLIGHTEN_ONE_IN) == 0) {
            bonusQi =
                    (int)
                            Math.max(
                                    0L,
                                    Math.min(
                                            (long)
                                                    (qiPerTick
                                                            * ENLIGHTEN_SECONDS
                                                            * StrifeTime.TICKS_PER_SECOND),
                                            realm.qiMax() - applied.qi()));
        }
        if (bonusQi > 0) {
            CultivationHandler.tell(
                    player,
                    Component.translatable("msg.strife.enlightenment", bonusQi)
                            .withStyle(ChatFormatting.LIGHT_PURPLE));
            // 顿悟特效：金色粒子爆发（一次性，与修炼常规粒子区分）
            player.serverLevel()
                    .sendParticles(
                            net.minecraft.core.particles.ParticleTypes.END_ROD,
                            player.getX(),
                            player.getY() + 1.5,
                            player.getZ(),
                            20,
                            0.6,
                            0.8,
                            0.6,
                            0.08);
        }
        final int finalQi = applied.qi() + bonusQi;
        return CultivationHandler.write(
                player,
                data,
                d ->
                        CultivationHandler.withQiAndStage(d, finalQi, realm)
                                .withMeditation(meditation.withCreditedQi(credited)));
    }

    /** 打断：本次会话所得按 NUMBERS §5 比例保留（不足则收回已发部分），并写入再入定冷却。 */
    static StrifeData interrupt(
            ServerPlayer player,
            StrifeData data,
            RealmTables.RealmEntry realm,
            RealmTables tables,
            long now) {
        MeditationState meditation = data.meditation();
        double qiPerTick = CultivationHandler.qiPerTick(player, tables, realm, data);
        int keptEarned =
                MeditationMath.earnedAfterInterrupt(
                        meditation.startTick(),
                        now,
                        qiPerTick,
                        tables.rules().interruptProgressKeep());
        int delta = MeditationMath.settlementDelta(keptEarned, meditation.creditedQi());
        MeditationMath.Applied applied = MeditationMath.apply(data.qi(), delta, realm.qiMax());
        long cooldownTicks = tables.rules().interruptCooldownTicks();
        StrifeData updated =
                CultivationHandler.withQiAndStage(data, applied.qi(), realm)
                        .withMeditation(meditation.interrupt(now, cooldownTicks));
        CultivationHandler.write(player, data, d -> updated);
        CultivationHandler.tell(
                player,
                Component.translatable("msg.strife.sit.interrupted", secondsOf(cooldownTicks))
                        .withStyle(ChatFormatting.GRAY));
        RealmViewBuilder.pushTo(player);
        return updated;
    }

    /** 打断判定：离地/入水/垂死/受伤/位移超阈值，任一成立即打断。 */
    static boolean interrupted(ServerPlayer player, boolean moved) {
        return moved
                || !player.onGround()
                || player.isInWater()
                || player.isDeadOrDying()
                || player.hurtTime > 0;
    }

    /** 与上一刻的位置比较（首刻没有基准，视为未移动）。 */
    static boolean movedBeyond(ServerPlayer player, double thresholdSqr) {
        Position previous =
                POSITIONS.put(
                        player.getUUID(),
                        new Position(player.getX(), player.getY(), player.getZ()));
        if (previous == null) {
            return false;
        }
        double dx = player.getX() - previous.x();
        double dy = player.getY() - previous.y();
        double dz = player.getZ() - previous.z();
        return dx * dx + dy * dy + dz * dz > thresholdSqr;
    }

    /**
     * 修炼特效（修仙世界感批，[拟]）：打坐中每秒在身周放一撮灵气粒子（服务端 sendParticles）—— 粒子颜色随灵根首元素变化（金=白/木=绿/水=蓝/火=橙/土=棕）。
     * 打坐是修仙世界的核心动作，没有视觉反馈的话玩家分不清"在打坐"和"站着不动"。
     *
     * <p>位掩码取首元素（{@code spiritrootElements & 1 << elementBit}）——多灵根只展示第一关联元素的粒子。
     */
    static void meditationVisual(ServerPlayer player, StrifeData data, ServerLevel level) {
        // 五行元素 → 原版粒子（vanilla 粒子色即五元素色：红=火/绿=木/蓝=水/黄=金/棕=土——用 dust 调精确色）
        int mask = data.spiritrootElements();
        var particle = net.minecraft.core.particles.ParticleTypes.ENCHANTED_HIT;
        float r = 0.7f, g = 0.7f, b = 0.9f;
        if ((mask & 0x01) != 0) {
            particle = net.minecraft.core.particles.ParticleTypes.WAX_ON;
            r = 1.0f;
            g = 1.0f;
            b = 0.8f;
        } else if ((mask & 0x02) != 0) {
            particle = net.minecraft.core.particles.ParticleTypes.COMPOSTER;
            r = 0.3f;
            g = 0.9f;
            b = 0.3f;
        } else if ((mask & 0x04) != 0) {
            particle = net.minecraft.core.particles.ParticleTypes.BUBBLE_POP;
            r = 0.3f;
            g = 0.5f;
            b = 1.0f;
        } else if ((mask & 0x08) != 0) {
            particle = net.minecraft.core.particles.ParticleTypes.FLAME;
            r = 1.0f;
            g = 0.5f;
            b = 0.1f;
        } else if ((mask & 0x10) != 0) {
            particle = net.minecraft.core.particles.ParticleTypes.WHITE_SMOKE;
            r = 0.6f;
            g = 0.5f;
            b = 0.3f;
        }
        level.sendParticles(
                particle,
                player.getX(),
                player.getY() + 1.0,
                player.getZ(),
                6,
                0.5,
                0.8,
                0.5,
                0.02);
    }

    /** 登录收尾：残留会话停止（不结算不清冷却——离线不计修为），位移基准清空。 */
    static void clearSessionOnLogin(ServerPlayer player) {
        POSITIONS.remove(player.getUUID());
    }

    /** 登出：位移基准清空（结算由调用方完成）。 */
    static void clearSessionOnLogout(ServerPlayer player) {
        POSITIONS.remove(player.getUUID());
    }

    private static String secondsOf(long ticks) {
        return Long.toString(Math.max(0L, ticks) / StrifeTime.TICKS_PER_SECOND);
    }
}
