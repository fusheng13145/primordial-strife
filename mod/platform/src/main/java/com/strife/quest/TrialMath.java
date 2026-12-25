package com.strife.quest;

import net.minecraft.core.BlockPos;

/**
 * 心性试炼的纯数学（试炼台批）：坚守时长、离台判定、心魔来袭节奏——零世界访问，用例直钉。
 *
 * <p>默认坚守时长 {@value #TARGET_SECONDS} 秒（EP2 试炼），第一章试炼任务要求 180 秒时由会话按玩家当前可用 SURVIVE 目标动态取时长。
 */
public final class TrialMath {

    /** 默认坚守目标（无可用 SURVIVE 任务时的兜底时长）。 */
    public static final int TARGET_SECONDS = 120;

    /** 离台判定半径（方块）。 */
    public static final double RADIUS = 8.0;

    /** 心魔来袭间隔（秒）。 */
    public static final int WAVE_INTERVAL_SECONDS = 30;

    private TrialMath() {}

    /** 已坚守秒数（整秒向下取）。 */
    public static long secondsElapsed(long startGameTime, long nowGameTime) {
        return Math.max(0L, (nowGameTime - startGameTime) / 20L);
    }

    /** 离台判定：水平距离平方超过半径即败（高度不设限——跳起不算逃）。 */
    public static boolean leftPlatform(BlockPos altar, double x, double y, double z) {
        double dx = x - (altar.getX() + 0.5);
        double dz = z - (altar.getZ() + 0.5);
        return dx * dx + dz * dz > RADIUS * RADIUS;
    }

    /** 该秒是否为心魔来袭节拍（默认 120 秒口径，保留给既有调用与用例）。 */
    public static boolean isWaveTick(long elapsedSeconds) {
        return isWaveTick(elapsedSeconds, TARGET_SECONDS);
    }

    /** 该秒是否为心魔来袭节拍（按当前会话目标秒数 targetSeconds 判定圆满截止）。 */
    public static boolean isWaveTick(long elapsedSeconds, long targetSeconds) {
        return elapsedSeconds > 0
                && elapsedSeconds < Math.max(1L, targetSeconds)
                && elapsedSeconds % WAVE_INTERVAL_SECONDS == 0;
    }
}
