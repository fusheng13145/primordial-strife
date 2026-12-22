package com.strife.quest.dialog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.google.gson.JsonParser;
import com.strife.quest.dsl.ConditionExpression;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 跨章对话选树纯函数：目标章优先、可见 take_item 交付树次之、活跃最新章再次、确定性叙事章序兜底。 */
class DialogSelectionTest {

    private static final String NPC = "npc_yuelai_deng";

    private static DialogBook book(String id, String chapter, boolean withTakeItem) {
        String effects =
                withTakeItem
                        ? "\"effects\":[{\"type\":\"take_item\",\"args\":\"item_lingshi:5\"}],"
                        : "";
        String json =
                """
                {
                  "id": "%s",
                  "chapter": "%s",
                  "trees": [
                    {"id": "%s", "npc": "%s", "root": "n1", "max_depth_levels": 8,
                     "nodes": [
                       {"id": "n1", "speaker": "yuelai", "text_key": "dlg.test.open",
                        "options": [
                          {%s"text_key": "dlg.test.opt", "next": "n2"}
                        ]},
                       {"id": "n2", "speaker": "yuelai", "text_key": "dlg.test.bye"}
                     ]}
                  ]
                }
                """
                        .formatted(id, chapter, id, NPC, effects);
        return DialogBook.parse(JsonParser.parseString(json).getAsJsonObject());
    }

    private static ConditionExpression.Context emptyContext() {
        return new ConditionExpression.Context() {
            @Override
            public int realm() {
                return 0;
            }

            @Override
            public boolean flag(String key) {
                return false;
            }

            @Override
            public int itemCount(String itemId) {
                return 0;
            }

            @Override
            public int reputation(String factionId) {
                return 0;
            }

            @Override
            public boolean questDone(String questId) {
                return false;
            }

            @Override
            public boolean affinity(String element) {
                return false;
            }

            @Override
            public int realmOrdinal(String realmId) {
                return 0;
            }

            @Override
            public int subStage() {
                return 1;
            }

            @Override
            public int luck() {
                return 0;
            }
        };
    }

    @Test
    @DisplayName("空候选返回 null；无目标/无交付时回退到候选首项（叙事章序 prologue 在前）")
    void fallbackPicksFirstNarrativeCandidate() {
        assertNull(DialogSelection.select(List.of(), NPC, List.of(), List.of(), emptyContext()));
        DialogBook prologue = book("dlg_prologue_deng", "prologue", false);
        DialogBook ch1 = book("dlg_ch1_offer", "ch1", false);
        assertEquals(
                "dlg_prologue_deng",
                DialogSelection.select(
                                List.of(prologue, ch1), NPC, List.of(), List.of(), emptyContext())
                        .entryTreeId());
    }

    @Test
    @DisplayName("目标章优先于风味树：身上有指向 ch1 的 TALK/DELIVER 目标就选 ch1 树")
    void objectiveChapterBeatsPrologueFlavor() {
        DialogBook prologue = book("dlg_prologue_deng", "prologue", false);
        DialogBook ch1 = book("dlg_ch1_offer", "ch1", false);
        assertEquals(
                "dlg_ch1_offer",
                DialogSelection.select(
                                List.of(prologue, ch1),
                                NPC,
                                List.of("ch1"),
                                List.of("prologue"),
                                emptyContext())
                        .entryTreeId());
        assertEquals(
                "dlg_prologue_deng",
                DialogSelection.select(
                                List.of(prologue, ch1),
                                NPC,
                                List.of("prologue"),
                                List.of("ch1"),
                                emptyContext())
                        .entryTreeId());
    }

    @Test
    @DisplayName("交付树识别：身上已带交付物可见 take_item 时优先交付树；无目标章时最新活跃章优先")
    void takeItemTreeAndLatestActiveChapter() {
        DialogBook prologue = book("dlg_prologue_deng", "prologue", false);
        DialogBook ch1Deliver = book("dlg_ch1_debt", "ch1", true);
        assertEquals(
                "dlg_ch1_debt",
                DialogSelection.select(
                                List.of(prologue, ch1Deliver),
                                NPC,
                                List.of(),
                                List.of(),
                                emptyContext())
                        .entryTreeId());

        DialogBook ch1Plain = book("dlg_ch1_plain", "ch1", false);
        assertEquals(
                "dlg_ch1_plain",
                DialogSelection.select(
                                List.of(prologue, ch1Plain),
                                NPC,
                                List.of(),
                                List.of("prologue", "ch1"),
                                emptyContext())
                        .entryTreeId());
    }
}
