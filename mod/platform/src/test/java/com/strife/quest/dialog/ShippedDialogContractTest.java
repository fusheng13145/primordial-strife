package com.strife.quest.dialog;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.strife.quest.dsl.ConditionExpression;
import com.strife.testing.ShippedProducts;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 真实 DataGen 对话产物 → {@link DialogBook#parse} 契约测试。
 *
 * <p>历史上 {@code DialogBookTest} 只喂手写 JSON（文件 id 等于 tree.id、effects 为数组），而真实产物的文件 id 是入口 root 节点
 * id（§4.7）、选项 effects 曾被透传为 DSL 字符串——结果真机所有章簿加载即炸、选项效果全被静默跳过， 测试却一路绿灯。本类只拿随 jar 分发的真实产物当输入。
 */
class ShippedDialogContractTest {

    private static ConditionExpression.Context herbalistContext() {
        return new ConditionExpression.Context() {
            @Override
            public int realm() {
                return 0;
            }

            @Override
            public boolean flag(String key) {
                return true; // 允许进入 gate_task（flag(fac_qingshi:prologue:accepted_herb)）
            }

            @Override
            public int itemCount(String itemId) {
                return "item_ningxu".equals(itemId) ? 6 : 0;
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

    private static DialogBook findBookWithTree(String treeId) {
        for (JsonObject product : ShippedProducts.allDialogTrees()) {
            DialogBook book = DialogBook.parse(product);
            if (book.treeById(treeId) != null) {
                return book;
            }
        }
        throw new AssertionError("no shipped dialog book contains tree " + treeId);
    }

    private static List<DialogBook.OptionSpec> allOptions(JsonObject rawProduct, DialogBook book) {
        List<DialogBook.OptionSpec> result = new ArrayList<>();
        for (var element : rawProduct.getAsJsonArray("trees")) {
            String id = element.getAsJsonObject().get("id").getAsString();
            DialogBook.TreeSpec tree = book.treeById(id);
            assertNotNull(tree, "parsed book must expose tree " + id);
            for (DialogBook.NodeSpec node : tree.nodesById().values()) {
                if (node.options() != null) {
                    result.addAll(node.options());
                }
            }
        }
        return result;
    }

    @Test
    @DisplayName("全部随包真实对话章簿均可被运行时 DialogBook.parse 加载，所有声明的 options 与 effects 数量一一对应")
    void allShippedDialogProductsParseCleanly() {
        List<JsonObject> products = ShippedProducts.allDialogTrees();
        assertTrue(products.size() >= 4, "expected prologue/ch1/ep1/ep2 dialog products");
        for (JsonObject product : products) {
            DialogBook book = DialogBook.parse(product);
            String firstTreeId =
                    product.getAsJsonArray("trees")
                            .get(0)
                            .getAsJsonObject()
                            .get("id")
                            .getAsString();
            assertNotNull(book.treeById(firstTreeId));
            int expectedOptionCount = 0;
            for (var t : product.getAsJsonArray("trees")) {
                for (var n : t.getAsJsonObject().getAsJsonArray("nodes")) {
                    var opts = n.getAsJsonObject().get("options");
                    if (opts != null && opts.isJsonArray()) {
                        expectedOptionCount += opts.getAsJsonArray().size();
                    }
                }
            }
            assertEquals(expectedOptionCount, allOptions(product, book).size());
        }
    }

    @Test
    @DisplayName("真实产物选项级 effects 解析为 EffectSpec 且玩家可见：交付树含 take_item，ch1 含声望与物品奖励")
    void shippedOptionEffectsSurviveParsingAndAreVisible() {
        DialogBook prologue = findBookWithTree("dlg_prologue_herbalist");
        DialogBook.TreeSpec herbalistTree = prologue.treeByNpc("npc_yaonong_su");
        boolean foundTakeItem = false;
        for (var node : herbalistTree.nodesById().values()) {
            for (DialogBook.OptionSpec option :
                    node.options() == null ? List.<DialogBook.OptionSpec>of() : node.options()) {
                for (DialogBook.EffectSpec effect : option.effects()) {
                    if (effect.type() == DialogBook.EffectType.TAKE_ITEM) {
                        foundTakeItem = true;
                        assertEquals("item_ningxu:6", effect.args());
                    }
                }
            }
        }
        assertTrue(foundTakeItem, "prologue herbalist delivery option must parse take_item effect");

        DialogRunner.Session session =
                DialogRunner.open(prologue, "npc_yaonong_su", herbalistContext());
        assertNotNull(session);
        List<DialogBook.OptionSpec> visible =
                DialogRunner.visibleOptions(session, herbalistContext());
        assertTrue(
                visible.stream()
                        .anyMatch(
                                o ->
                                        o.effects().stream()
                                                .anyMatch(
                                                        e ->
                                                                e.type()
                                                                        == DialogBook.EffectType
                                                                                .TAKE_ITEM)),
                "with 6 ningxu herbs and flag set, the take_item option must be visible to player");

        DialogBook ch1 = findBookWithTree("dlg_ch1_offer");
        List<DialogBook.EffectType> ch1Types =
                ch1.treeById("dlg_ch1_offer").nodesById().values().stream()
                        .filter(n -> n.options() != null)
                        .flatMap(n -> n.options().stream())
                        .flatMap(o -> o.effects().stream())
                        .map(DialogBook.EffectSpec::type)
                        .toList();
        assertTrue(
                ch1Types.contains(DialogBook.EffectType.REPUTATION),
                "ch1 offer reward reputation parsed");
        assertTrue(
                ch1Types.contains(DialogBook.EffectType.GIVE_ITEM),
                "ch1 offer reward give_item parsed");

        DialogBook ch1Debt = findBookWithTree("dlg_ch1_debt");
        assertTrue(
                ch1Debt.treeByNpc("npc_yaonong_su").nodesById().values().stream()
                        .filter(n -> n.options() != null)
                        .flatMap(n -> n.options().stream())
                        .flatMap(o -> o.effects().stream())
                        .anyMatch(
                                e ->
                                        e.type() == DialogBook.EffectType.SET_FLAG
                                                && "fac_qingshi:ch1:debt_told".equals(e.args())),
                "debt option set_flag must parse from DataGen CSV via unwrapped array");
    }

    @Test
    @DisplayName("选项 effects 若为未解包字符串（非数组）必须 fail-fast，绝不静默丢弃交付效果")
    void stringEffectsAreRejectedFailFast() {
        String json =
                """
                {
                  "id": "nd_root",
                  "chapter": "prologue",
                  "trees": [{
                    "id": "dlg_x", "npc": "npc_x", "root": "nd_root", "max_depth_levels": 8,
                    "nodes": [
                      {"id": "nd_root", "text_key": "t", "options": [
                        {"text_key": "t.opt", "effects": "((type=set_flag;args=a:b))"}
                      ]}
                    ]
                  }]
                }
                """;
        assertThrows(
                IllegalStateException.class,
                () -> DialogBook.parse(JsonParser.parseString(json).getAsJsonObject()));
    }

    @Test
    @DisplayName("择宗门门节点引用 STORY.md 二段 flag prologue:ready_to_zhuji 时按原键求值，不误判非法")
    void prologueChapterLocalFlagConditionEvaluatesAgainstSameKey() {
        DialogBook prologue = findBookWithTree("dlg_prologue_taishang");
        DialogBook.NodeSpec gate =
                prologue.treeById("dlg_prologue_taishang").nodesById().get("nd_sect_gate_ready");
        assertNotNull(gate.conditions(), "sect gate node must carry its parsed conditions AST");
        assertTrue(
                gate.conditions()
                        .evaluate(
                                readyToZhujiContext(true), new ConditionExpression.StepCounter()));
        assertTrue(
                !gate.conditions()
                        .evaluate(
                                readyToZhujiContext(false), new ConditionExpression.StepCounter()));
    }

    private static ConditionExpression.Context readyToZhujiContext(boolean hasFlag) {
        return new ConditionExpression.Context() {
            @Override
            public int realm() {
                return 0;
            }

            @Override
            public boolean flag(String key) {
                return hasFlag && "prologue:ready_to_zhuji".equals(key);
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
                return 0;
            }

            @Override
            public int luck() {
                return 0;
            }
        };
    }
}
