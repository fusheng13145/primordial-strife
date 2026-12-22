package com.strife.realm;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 境界 unlocks 累计闭环：到境即补位、只加不清、占位词跳过不炸、既有任务奖励位保留。 */
class RealmUnlockAccumulationTest {

    private static RealmTables.RealmEntry entry(String id, int ordinal, List<String> unlocks) {
        return new RealmTables.RealmEntry(id, ordinal, 100, 10, 100, 1.0, null, false, unlocks);
    }

    @Test
    @DisplayName("UnlockBits.isKnown 只认 15 词表内键，占位词与 null 一律为假")
    void knownFilterExcludesPlaceholders() {
        assertTrue(UnlockBits.isKnown("pill_crafting"));
        assertTrue(UnlockBits.isKnown("artifact_slot"));
        assertFalse(UnlockBits.isKnown("unlock_placeholder_1"));
        assertFalse(UnlockBits.isKnown(null));
    }

    @Test
    @DisplayName("累计到指定序数：金丹境拿到 artifact_slot，超序境界不提前给，占位词不触发异常，任务奖励位保留")
    void accumulateUnlocksThroughRealm() {
        List<RealmTables.RealmEntry> entries =
                List.of(
                        entry("fanren", 0, List.of("meditation")),
                        entry("qili", 1, List.of("cultivation_panel")),
                        entry("zhuji", 2, List.of("pill_crafting", "technique_equip")),
                        entry("jindan", 4, List.of("artifact_slot", "item_refine")),
                        entry("lianxu", 6, List.of("unlock_placeholder_1")));

        long base = UnlockBits.with(0L, "spell_cast");
        long atZhuji = RealmTables.accumulateUnlockFlags(entries, 2, base);
        assertTrue(UnlockBits.has(atZhuji, "meditation"));
        assertTrue(UnlockBits.has(atZhuji, "pill_crafting"));
        assertTrue(UnlockBits.has(atZhuji, "spell_cast"), "既有任务奖励位不得被累计覆盖清除");
        assertFalse(UnlockBits.has(atZhuji, "artifact_slot"), "未到金丹序数不应提前给法宝槽解锁");

        long atJindan = RealmTables.accumulateUnlockFlags(entries, 4, atZhuji);
        assertTrue(UnlockBits.has(atJindan, "artifact_slot"));
        assertTrue(UnlockBits.has(atJindan, "item_refine"));

        long atLianxu = RealmTables.accumulateUnlockFlags(entries, 6, atJindan);
        assertFalse(UnlockBits.isKnown("unlock_placeholder_1"), "占位词不入词表、累计时被跳过");
        assertTrue(UnlockBits.has(atLianxu, "artifact_slot"), "后续境界累计只加不清");
    }
}
