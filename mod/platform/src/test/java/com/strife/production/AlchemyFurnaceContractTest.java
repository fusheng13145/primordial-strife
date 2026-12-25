package com.strife.production;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 丹炉品质上限（quality_cap）与双产（double_output）契约：确保死字段在炉升级与丹方门槛上真生效。 */
class AlchemyFurnaceContractTest {

    private static final List<AlchemyRecipe.Output> FAN_ONLY =
            List.of(new AlchemyRecipe.Output("pill_juqi", 1, 0.9, "fan"));
    private static final List<AlchemyRecipe.Output> DI_MIX =
            List.of(
                    new AlchemyRecipe.Output("pill_xisui", 1, 0.55, "di"),
                    new AlchemyRecipe.Output("pill_peiyuan", 1, 0.25, "fan"));
    private static final List<AlchemyRecipe.Output> TIAN_MIX =
            List.of(
                    new AlchemyRecipe.Output("pill_xisui", 1, 0.55, "tian"),
                    new AlchemyRecipe.Output("pill_peiyuan", 1, 0.45, "di"));

    @Test
    @DisplayName("品质上限：青石炉（di）可炼丹品及以下丹方，炼不了含天品产出的丹方")
    void qualityCapGatesTianRecipes() {
        assertTrue(AlchemyRecipe.qualityCapAllows(FAN_ONLY, "fan"));
        assertTrue(AlchemyRecipe.qualityCapAllows(DI_MIX, "di"));
        assertFalse(AlchemyRecipe.qualityCapAllows(TIAN_MIX, "di"));
        assertTrue(AlchemyRecipe.qualityCapAllows(TIAN_MIX, "tian"));
    }

    @Test
    @DisplayName("品质上限兜底：空 cap/未知 cap 不设卡，未知品质 fail-soft；空产出永远不可炼")
    void qualityCapFailSoftAndEmptyOutputs() {
        assertTrue(AlchemyRecipe.qualityCapAllows(TIAN_MIX, null));
        assertTrue(AlchemyRecipe.qualityCapAllows(TIAN_MIX, ""));
        assertTrue(AlchemyRecipe.qualityCapAllows(TIAN_MIX, "mystery"));
        assertFalse(AlchemyRecipe.qualityCapAllows(List.of(), "tian"));
        assertFalse(AlchemyRecipe.qualityCapAllows(null, "tian"));
    }

    @Test
    @DisplayName("双产：doubleChance=0 永不翻倍，doubleChance=1 必翻倍，按 roll 严格小于概率翻倍")
    void doubleOutputRollsDeterministically() {
        assertEquals(3, AlchemyRecipe.applyDoubleOutput(3, 0.0, 0.0));
        assertEquals(6, AlchemyRecipe.applyDoubleOutput(3, 1.0, 0.999));
        assertEquals(2, AlchemyRecipe.applyDoubleOutput(1, 0.10, 0.099));
        assertEquals(1, AlchemyRecipe.applyDoubleOutput(1, 0.10, 0.10));
        assertEquals(0, AlchemyRecipe.applyDoubleOutput(-2, 1.0, 0.0));
    }

    @Test
    @DisplayName("丹药解锁后还要走炉上限：缺省品质上限常量与青石炉一致（di）")
    void defaultQualityCapMatchesStoneFurnace() {
        assertEquals("di", AlchemyRecipe.DEFAULT_QUALITY_CAP);
        assertFalse(AlchemyRecipe.qualityCapAllows(TIAN_MIX, AlchemyRecipe.DEFAULT_QUALITY_CAP));
    }
}
