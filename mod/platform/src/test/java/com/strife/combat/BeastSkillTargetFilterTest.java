package com.strife.combat;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 妖兽预警圈爆发的友伤过滤契约（纯函数）：野生照常伤玩家，灵宠不伤主人/玩家与同主灵宠。 */
class BeastSkillTargetFilterTest {

    private static final UUID OWNER_A = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID OWNER_B = UUID.fromString("00000000-0000-0000-0000-0000000000b2");

    @Test
    @DisplayName("野生妖兽：圈内玩家、灵宠、野兽均受影响")
    void wildBeastAffectsEveryoneInRing() {
        assertTrue(BeastSkillGoal.isSkillTargetAffected(true, false, null, null));
        assertTrue(BeastSkillGoal.isSkillTargetAffected(false, false, null, OWNER_A));
        assertTrue(BeastSkillGoal.isSkillTargetAffected(false, false, null, null));
    }

    @Test
    @DisplayName("灵宠：不炸玩家、不炸同主灵宠，但仍炸敌方灵宠与野生妖兽")
    void tamedPetAvoidsFriendlyFire() {
        assertFalse(BeastSkillGoal.isSkillTargetAffected(true, true, OWNER_A, null));
        assertFalse(BeastSkillGoal.isSkillTargetAffected(false, true, OWNER_A, OWNER_A));
        assertTrue(BeastSkillGoal.isSkillTargetAffected(false, true, OWNER_A, OWNER_B));
        assertTrue(BeastSkillGoal.isSkillTargetAffected(false, true, OWNER_A, null));
    }
}
