package com.strife.combat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.strife.combat.SpellMath.Rejection;
import com.strife.combat.SpellTables.SpellSpec;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** 非弹道 AOE 法术（土壁术）效果契约：允许范围结算、无 AOE 仍拒绝、范围伤害与半径纯函数口径一致。 */
class SpellNonProjectileContractTest {

    private static final SpellTables.CombatRules RULES =
            new SpellTables.CombatRules(Map.of("fanren", 1.0, "zhuji", 2.0), 20.0);

    private static SpellSpec nonProjectile(double aoeRadius) {
        return new SpellSpec(
                "spell_prologue_tubi",
                "tu",
                null,
                6,
                1.0,
                "formula_basic",
                10.0,
                false,
                null,
                null,
                null,
                0,
                aoeRadius);
    }

    @Test
    @DisplayName("非弹道 + AOE>0：施放判定放行（不要求配弹道速度），且伤害按境界系数结算")
    void nonProjectileWithAoeIsAllowed() {
        SpellSpec tubi = nonProjectile(3.0);
        assertFalse(tubi.isProjectile());
        assertEquals(Optional.empty(), SpellMath.reject(tubi, true, null, 100, false));
        assertEquals(20.0, SpellMath.damage(tubi, RULES, "zhuji"), 1e-9);
    }

    @Test
    @DisplayName("非弹道 + AOE<=0 仍是空效果契约：reject 拒绝、damage 抛异常（不静默无效果）")
    void nonProjectileWithoutAoeStillRejected() {
        SpellSpec empty = nonProjectile(0.0);
        assertTrue(SpellMath.reject(empty, true, null, 100, false).isPresent());
        assertTrue(
                SpellMath.reject(empty, true, null, 100, false).get()
                        instanceof Rejection.NoEffectContract);
        assertThrows(
                IllegalArgumentException.class, () -> SpellMath.damage(empty, RULES, "fanren"));
    }

    @Test
    @DisplayName("AOE 半伤与球形半径判定：aoeDamage 统一 0.5 半伤，withinRadius 按球半径判界")
    void aoeMathHelpers() {
        assertEquals(50.0, SpellMath.aoeDamage(100.0), 1e-9);
        assertEquals(0.0, SpellMath.aoeDamage(-4.0), 1e-9);
        assertTrue(SpellMath.withinRadius(2.0, 1.0, 2.0, 3.0)); // sqrt(4+1+4)=3 恰好边界
        assertFalse(SpellMath.withinRadius(3.0, 0.1, 0.0, 3.0));
        assertFalse(SpellMath.withinRadius(0.0, 0.0, 0.0, 0.0));
    }
}
