package com.strife.quest.dialog;

import com.strife.quest.dsl.ConditionExpression;
import java.util.ArrayList;
import java.util.List;

/**
 * 同一 NPC 跨章多棵对话树的确定性选树策略（纯函数，零世界状态依赖，便于用例直钉）。
 *
 * <p>优先级（高到低）：
 *
 * <ol>
 *   <li>玩家当前可推进的指向该 NPC 的目标（DELIVER 在前、TALK 在后）所属章；
 *   <li>当前即可见到可执行 {@code take_item} 交付选项的章（身上已带够交付物，避免被风味树截胡）；
 *   <li>玩家当前有任意可推进任务的最新章；
 *   <li>候选列表首项（调用方传入的确定性叙事章序：序章 → chN → epN）。
 * </ol>
 */
public final class DialogSelection {

    private DialogSelection() {}

    public static DialogBook select(
            List<DialogBook> candidatesInOrder,
            String npcId,
            List<String> objectiveChapters,
            List<String> activeChapters,
            ConditionExpression.Context context) {
        List<DialogBook> ordered = dedupeByChapter(candidatesInOrder);
        if (ordered.isEmpty()) {
            return null;
        }
        for (String chapter : objectiveChapters) {
            DialogBook hit = byChapter(ordered, chapter);
            if (hit != null) {
                return hit;
            }
        }
        for (DialogBook book : ordered) {
            if (hasVisibleTakeItemOption(book, npcId, context)) {
                return book;
            }
        }
        for (int i = activeChapters.size() - 1; i >= 0; i--) {
            DialogBook hit = byChapter(ordered, activeChapters.get(i));
            if (hit != null) {
                return hit;
            }
        }
        return ordered.get(0);
    }

    static boolean hasVisibleTakeItemOption(
            DialogBook book, String npcId, ConditionExpression.Context context) {
        DialogRunner.Session session = DialogRunner.open(book, npcId, context);
        if (session == null) {
            return false;
        }
        for (DialogBook.OptionSpec option : DialogRunner.visibleOptions(session, context)) {
            for (DialogBook.EffectSpec effect : option.effects()) {
                if (effect.type() == DialogBook.EffectType.TAKE_ITEM) {
                    return true;
                }
            }
        }
        return false;
    }

    private static List<DialogBook> dedupeByChapter(List<DialogBook> candidates) {
        List<DialogBook> result = new ArrayList<>();
        for (DialogBook book : candidates) {
            if (byChapter(result, book.chapter()) == null) {
                result.add(book);
            }
        }
        return result;
    }

    private static DialogBook byChapter(List<DialogBook> books, String chapter) {
        for (DialogBook book : books) {
            if (book.chapter().equals(chapter)) {
                return book;
            }
        }
        return null;
    }
}
