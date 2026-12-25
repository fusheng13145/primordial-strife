package com.strife.quest.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** REACH 目标区域判定（纯函数）：水平圆包含、维度隔离、半径边界与匹配列表去重排序。 */
class ReachRegionsTest {

    @Test
    @DisplayName("水平圆包含：圆心/边界含、超半径不含、维度不同或半径非正不含")
    void regionHorizontalCircleSemantics() {
        var region =
                new ReachRegions.Region("place_qingshi", "minecraft:overworld", 100.0, -50.0, 10.0);
        assertTrue(region.contains("minecraft:overworld", 100.0, -50.0));
        assertTrue(region.contains("minecraft:overworld", 106.0, -58.0)); // 6-8-10 斜边恰在边界
        assertFalse(region.contains("minecraft:overworld", 100.01, -40.0)); // 略超 10 格
        assertFalse(region.contains("minecraft:the_nether", 100.0, -50.0)); // 维度隔离
        assertFalse(
                new ReachRegions.Region("r0", "minecraft:overworld", 0, 0, 0)
                        .contains("minecraft:overworld", 0, 0));
    }

    @Test
    @DisplayName("fromJson 与 matchingIds：从产物 JSON 读字段，命中 ID 去重且升序")
    void fromJsonAndMatchingIds() {
        var a =
                ReachRegions.fromJson(
                        JsonParser.parseString(
                                        "{\"id\":\"b_place\",\"dimension\":\"minecraft:overworld\",\"x\":0,\"z\":0,\"radius\":20}")
                                .getAsJsonObject());
        var b =
                ReachRegions.fromJson(
                        JsonParser.parseString(
                                        "{\"id\":\"a_place\",\"dimension\":\"minecraft:overworld\",\"x\":5,\"z\":0,\"radius\":20}")
                                .getAsJsonObject());
        assertEquals("b_place", a.id());
        assertEquals(
                List.of("a_place", "b_place"),
                ReachRegions.matchingIds(List.of(a, b, a), "minecraft:overworld", 0.0, 0.0));
        assertTrue(ReachRegions.matchingIds(List.of(a), "minecraft:the_end", 0.0, 0.0).isEmpty());
    }
}
