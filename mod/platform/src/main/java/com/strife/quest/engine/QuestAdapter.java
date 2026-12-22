package com.strife.quest.engine;

import com.google.gson.JsonParser;
import com.strife.core.QuestProgress;
import com.strife.core.RewardBridges;
import com.strife.core.StrifeAttachmentTypes;
import com.strife.core.StrifeData;
import com.strife.quest.dsl.ConditionDsl;
import com.strife.quest.dsl.ConditionExpression;
import com.strife.realm.BreakthroughMath;
import com.strife.realm.RealmEvents;
import com.strife.realm.RealmTables;
import com.strife.realm.UnlockBits;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

/**
 * QuestEngine 的 realm 装配层（docs/07 §7 M3 事件订阅 + 进度入档）： 把登录 / 打坐 / 突破 / 击杀 / 拾取 /
 * 命令交互（talk/deliver）喂进 {@link QuestBook#report}，奖励经 {@link RewardSink} 落地，COLLECT 目标经库存对账（{@link
 * QuestBook#collectDeltas}）推进。
 *
 * <p>持久化：任务进度（已完成集合 + 目标进度 + H3 因果标记）随 {@link StrifeData} 玩家附件走（03 §3：玩家数据一律走附件， copyOnDeath
 * 让进度随角色生死）。装配层<b>无跨事件缓存</b>——每个事件入口从附件重建 {@link QuestState}，改动经 {@link #save()}
 * 整体写回；这条"读-改-写"链对玩家是串行的（服务端主线程），不存在并发写丢。
 *
 * <p>序章 #1（talk npc_qingshi_zhizhi）由世界 NPC 对话结束事件推进（tables/npcs.csv 摆位， NpcPlacementSpawner 生成）；其余
 * talk/deliver 节点除真实对话/交付外也保留 {@code /strife quest talk|deliver <npc>} 兜底交互。击杀口径：仅敌对生物 （{@link
 * Enemy}，含本模组妖兽），按精确实体 ID 与通用目标（null）各推进一次，击杀家畜不再算猎妖。
 *
 * <p>2026-11-06 起章簿不再只读序章：{@code strife_quests/*.json} 全部装载进 {@link QuestBooks}（序章固定第一，ch1 / ep1 /
 * ep2 按章 id 排序）。此前只有 {@code prologue.json} 被加载，其余章节的任务在游戏里既不推进也不上追踪条——产物与单测都在，运行时却是死的。
 */
public final class QuestAdapter implements RewardSink {

    private final ServerPlayer player;
    private final QuestState state;
    private final Set<String> activated;
    private final Set<String> h3Flags;

    /** 本会话绑定的玩家（effects 落地缝里 playSound/teleport 等需要实体上下文）。 */
    public ServerPlayer player() {
        return player;
    }

    private QuestAdapter(
            ServerPlayer player, QuestState state, Set<String> activated, Set<String> h3Flags) {
        this.player = player;
        this.state = state;
        this.activated = activated;
        this.h3Flags = h3Flags;
    }

    // ===== 事件入口（StrifeQuest 入口构造时注册；realm 事件经 RealmEvents 下游订阅） =====

    private static volatile List<ReachRegions.Region> reachRegionsCache;

    public static void register(net.neoforged.bus.api.IEventBus modEventBus) {
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(QuestAdapter::onRealmSit);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(
                QuestAdapter::onRealmBreakthrough);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(QuestAdapter::onPlayerJoin);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(QuestAdapter::onLivingDeath);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(QuestAdapter::onItemPickup);
        net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener(
                QuestAdapter::onPlayerTickReach);
    }

    private static void onRealmSit(RealmEvents.SitMeditated event) {
        if (!event.player().level().isClientSide) {
            adapter(event.player()).report(QuestBook.ObjectiveType.SIT, null, event.ticks());
        }
    }

    private static void onRealmBreakthrough(RealmEvents.Breakthrough event) {
        // 只有成功的突破才算任务进度：事件现在显式携带 success（旧口径"收到事件=突破成功"会把失败也记成完成）。
        if (!event.player().level().isClientSide && event.success()) {
            adapter(event.player())
                    .report(QuestBook.ObjectiveType.BREAKTHROUGH, event.breakthroughKey(), 1);
        }
    }

    private static void onPlayerJoin(
            net.neoforged.neoforge.event.entity.player.PlayerEvent.PlayerLoggedInEvent event) {
        if (event.getEntity() instanceof ServerPlayer player && !player.level().isClientSide) {
            onLogin(player);
        }
    }

    /**
     * 击杀推进：只认敌对生物（含 {@code StrifeMonster} 继承的 Monster/Enemy 链），击杀家畜不再冒充猎妖。 同时上报精确实体 ID 与通用目标
     * null——{@code targetsMatch} 对单条目标严格等值匹配，因此同一目标不会被重复计两次。
     */
    private static void onLivingDeath(
            net.neoforged.neoforge.event.entity.living.LivingDeathEvent event) {
        if (!(event.getSource().getEntity() instanceof ServerPlayer player)
                || player.level().isClientSide) {
            return;
        }
        LivingEntity victim = event.getEntity();
        if (!(victim instanceof Enemy)) {
            return;
        }
        String entityKey = BuiltInRegistries.ENTITY_TYPE.getKey(victim.getType()).toString();
        QuestAdapter instance = adapter(player);
        instance.reportAndSync(QuestBook.ObjectiveType.KILL, entityKey, 1);
        instance.reportAndSync(QuestBook.ObjectiveType.KILL, null, 1);
    }

    /** REACH 推进：每秒检测玩家是否进入地点产物（strife_places）的水平半径，幂等推进可用 REACH 目标。 */
    private static void onPlayerTickReach(
            net.neoforged.neoforge.event.tick.PlayerTickEvent.Post event) {
        if (!(event.getEntity() instanceof ServerPlayer player)
                || player.level().isClientSide
                || player.tickCount % 20 != 0) {
            return;
        }
        List<ReachRegions.Region> regions = reachRegionsCache;
        if (regions == null) {
            regions = ReachRegions.load(player.server.getResourceManager());
            reachRegionsCache = regions;
        }
        String dim = player.level().dimension().location().toString();
        QuestAdapter instance = adapter(player);
        for (String placeId :
                ReachRegions.matchingIds(regions, dim, player.getX(), player.getZ())) {
            instance.reportIfProgressable(QuestBook.ObjectiveType.REACH, placeId, 1L);
        }
    }

    /**
     * 拾取推进（COLLECT 的即时反馈；Post = 拾取已成功，计数不虚报。与 {@link #syncCollect} 对账互补 不重复——report
     * 先记拾取量，对账补的是持有量与已记进度的差值）。
     */
    private static void onItemPickup(
            net.neoforged.neoforge.event.entity.player.ItemEntityPickupEvent.Post event) {
        if (!(event.getPlayer() instanceof ServerPlayer player) || player.level().isClientSide) {
            return;
        }
        ResourceLocation itemId = BuiltInRegistries.ITEM.getKey(event.getCurrentStack().getItem());
        if ("strife".equals(itemId.getNamespace())) {
            adapter(player)
                    .reportAndSync(
                            QuestBook.ObjectiveType.COLLECT,
                            itemId.getPath(),
                            event.getCurrentStack().getCount());
        }
    }

    static void onLogin(ServerPlayer player) {
        // 登录只对账一轮：离线间拿到/被奖励的物品可能正好补齐 COLLECT 目标。
        // 任务节点不再由登录代推进——#1 由玩家与石执事的真实对话触发。
        adapter(player).syncCollect();
    }

    /** 装配层入口（对话适配层等兄弟装配层复用 RewardSink 能力的唯一途径）。 */
    public static QuestAdapter adapter(ServerPlayer player) {
        QuestProgress progress = player.getData(StrifeAttachmentTypes.PLAYER_DATA).quests();
        QuestState state =
                QuestState.of(
                        progress.completed(), progress.objectiveProgress(), progress.activated());
        return new QuestAdapter(
                player,
                state,
                new HashSet<>(progress.activated()),
                new HashSet<>(progress.flags()));
    }

    /** start_quest 意图落点（对话树 effects）：激活 + 立即落盘（调用点不在 report 保存链上）。 */
    public void startQuest(String questId) {
        state.activate(questId);
        activated.add(questId);
        save();
    }

    /**
     * {@code /strife quest talk|deliver} 的兜底落地：一次面向目标 NPC 的交互事件。仅当确实存在可推进目标时才推进并写档，
     * 返回是否发生了有效推进（避免命令对无关目标假报成功）。
     */
    public static boolean interact(
            ServerPlayer player, QuestBook.ObjectiveType type, String target) {
        return adapter(player).reportIfProgressable(type, target, 1L);
    }

    private boolean reportIfProgressable(QuestBook.ObjectiveType type, String target, long amount) {
        ConditionExpression.Context ctx = dslContext();
        for (QuestBook book : books(player.server).books()) {
            if (book.hasProgressableObjective(type, target, state, ctx)) {
                reportAndSync(type, target, amount);
                return true;
            }
        }
        return false;
    }

    /** 玩家当前可用 SURVIVE 目标的最大持续秒数；无可用 SURVIVE 任务时回落到默认时长。 */
    public static long activeSurviveTarget(ServerPlayer player, long fallbackSeconds) {
        QuestAdapter instance = adapter(player);
        ConditionExpression.Context ctx = instance.dslContext();
        long max = 0L;
        for (QuestBook book : books(player.server).books()) {
            for (QuestBook.ObjectiveTarget t :
                    book.availableObjectives(
                            QuestBook.ObjectiveType.SURVIVE, instance.state, ctx)) {
                max = Math.max(max, t.count());
            }
        }
        return max > 0 ? max : fallbackSeconds;
    }

    /** 某类目标（如指向某 NPC 的 TALK/DELIVER）当前可推进的章节列表（按序章优先、章号排序去重）。 */
    public static List<String> activeObjectiveChapters(
            ServerPlayer player, QuestBook.ObjectiveType type, String target) {
        QuestAdapter instance = adapter(player);
        ConditionExpression.Context ctx = instance.dslContext();
        List<String> chapters = new ArrayList<>();
        for (QuestBook book : books(player.server).books()) {
            if (book.hasProgressableObjective(type, target, instance.state, ctx)
                    && !chapters.contains(book.chapter())) {
                chapters.add(book.chapter());
            }
        }
        return chapters;
    }

    /** 当前存在任意可推进任务的章节列表（按优先级顺序：序章优先、其余按章 id 字典序）。 */
    public static List<String> activeChapters(ServerPlayer player) {
        QuestAdapter instance = adapter(player);
        ConditionExpression.Context ctx = instance.dslContext();
        List<String> chapters = new ArrayList<>();
        for (QuestBook book : books(player.server).books()) {
            if (!book.availableQuests(instance.state, ctx).isEmpty()) {
                chapters.add(book.chapter());
            }
        }
        return chapters;
    }

    /** {@code /strife quest status} 的落地：任务一览（状态 + 目标进度），供命令与后续面板消费。 */
    public static String status(ServerPlayer player) {
        QuestAdapter instance = adapter(player);
        return books(player.server).describe(instance.state, instance.dslContext());
    }

    /** 追踪条的数据源：当前可接取任务的必做目标视图（与引擎共用同一可用性判定）。 */
    public static Optional<QuestBook.QuestView> trackable(ServerPlayer player) {
        QuestAdapter instance = adapter(player);
        return books(player.server).trackable(instance.state, instance.dslContext());
    }

    /**
     * 只读可用性查询（试炼台等世界钩子用）：任务在当前进度下是否可接 = 前置完成（或已 start_quest 激活）+ conditions 通过。
     *
     * <p>为什么不用 {@code activated()}：激活集只由对话树 {@code start_quest} 填充，当前内容没有任何
     * start_quest——拿激活集当门槛等于永远拒绝。可用性才是表里 {@code prerequisites} 表达的真实门槛。
     */
    public static boolean isAvailable(ServerPlayer player, String questId) {
        QuestAdapter instance = adapter(player);
        return books(player.server).isAvailable(instance.state, questId, instance.dslContext());
    }

    private void report(QuestBook.ObjectiveType type, String target, long amount) {
        List<QuestBook.AppliedReward> applied =
                books(player.server).report(type, target, amount, state, this, dslContext());
        save();
        announceCompleted(applied);
    }

    /** 事件入口统一走"推进 + 对账"：奖励发放可能解锁下一环采集（如 #3 奖励的灵石进背包）。 */
    private void reportAndSync(QuestBook.ObjectiveType type, String target, long amount) {
        report(type, target, amount);
        syncCollect();
    }

    /** COLLECT 对账循环：补报直到收敛（级联上限给足链长，正常两三轮即空）。 */
    private void syncCollect() {
        QuestBooks books = books(player.server);
        for (int guard = 0; guard < 16; guard++) {
            List<QuestBook.CollectDelta> deltas =
                    books.collectDeltas(state, dslContext(), itemId -> countOwned(player, itemId));
            if (deltas.isEmpty()) {
                return;
            }
            for (QuestBook.CollectDelta delta : deltas) {
                report(QuestBook.ObjectiveType.COLLECT, delta.target(), delta.amount());
            }
        }
    }

    private void announceCompleted(List<QuestBook.AppliedReward> applied) {
        java.util.LinkedHashSet<String> questIds = new java.util.LinkedHashSet<>();
        applied.forEach(reward -> questIds.add(reward.questId()));
        for (String questId : questIds) {
            player.displayClientMessage(
                    net.minecraft.network.chat.Component.literal("✦ 任务完成：")
                            .withStyle(net.minecraft.ChatFormatting.GOLD)
                            .append(
                                    net.minecraft.network.chat.Component.literal(questId)
                                            .withStyle(net.minecraft.ChatFormatting.YELLOW)),
                    false);
        }
    }

    /** 任务目标里物品的持有量：主背包 + 末影箱（03 §8"任务物品支持末影箱内交付"的计数口径）。物品未注册 按 0（未进 jar 的热更内容不炸运行时）。 */
    private static int countOwned(ServerPlayer player, String itemId) {
        Item item =
                BuiltInRegistries.ITEM
                        .getOptional(ResourceLocation.fromNamespaceAndPath("strife", itemId))
                        .orElse(null);
        if (item == null) {
            return 0;
        }
        return countIn(player.getInventory(), item)
                + countIn(player.getEnderChestInventory(), item);
    }

    private static int countIn(net.minecraft.world.Container container, Item item) {
        int count = 0;
        for (int i = 0; i < container.getContainerSize(); i++) {
            ItemStack stack = container.getItem(i);
            if (stack.getItem() == item) {
                count += stack.getCount();
            }
        }
        return count;
    }

    /** 全部章簿由 quest 模块自己从 datapack 加载（realm 不反向依赖 quest）；{@code /reload} 不刷新，重启生效。 */
    private static QuestBooks books(MinecraftServer server) {
        QuestBooks loaded = BOOKS;
        if (loaded == null) {
            synchronized (QuestAdapter.class) {
                loaded = BOOKS;
                if (loaded == null) {
                    BOOKS = loaded = loadBooks(server);
                }
            }
        }
        return loaded;
    }

    private static QuestBooks loadBooks(MinecraftServer server) {
        List<QuestBook> parsed = new java.util.ArrayList<>();
        var resources =
                server.getResourceManager()
                        .listResources(
                                "strife_quests",
                                id ->
                                        id.getNamespace().equals("strife")
                                                && id.getPath().endsWith(".json"));
        for (ResourceLocation id : resources.keySet()) {
            try (var stream = resources.get(id).open();
                    var reader =
                            new java.io.InputStreamReader(
                                    stream, java.nio.charset.StandardCharsets.UTF_8)) {
                parsed.add(QuestBook.parse(JsonParser.parseReader(reader).getAsJsonObject()));
            } catch (Exception e) {
                throw new IllegalStateException("cannot load quest book " + id, e);
            }
        }
        if (parsed.isEmpty()) {
            throw new IllegalStateException(
                    "strife_quests 目录为空：DataGen 未产出任务簿（quests_*.csv 被清空或产物未进 jar）");
        }
        return QuestBooks.of(parsed);
    }

    private static volatile QuestBooks BOOKS;

    private void save() {
        StrifeData data = player.getData(StrifeAttachmentTypes.PLAYER_DATA);
        player.setData(
                StrifeAttachmentTypes.PLAYER_DATA,
                data.withQuests(
                        new QuestProgress(
                                state.completedIds(), state.progressMap(), activated, h3Flags)));
    }

    /** 条件 DSL 的玩家侧上下文：realm/灵根亲和/flag 全部读玩家附件，物品走库存实时计数。 */
    /** 把本次内存改动落盘（对话 effects 等不走 report 保存链的调用点的收尾动作）。 */
    public void flush() {
        save();
    }

    /** 条件 DSL 的玩家侧上下文（对话树 conditions 与任务同一解释器、同一取数）。 */
    public ConditionExpression.Context dslContext() {
        StrifeData data = player.getData(StrifeAttachmentTypes.PLAYER_DATA);
        QuestState questState = state;
        Set<String> flags = h3Flags;
        StrifeData immutable = data;
        return new ConditionExpression.Context() {
            @Override
            public int realm() {
                return immutable.realmOrdinal();
            }

            @Override
            public boolean flag(String key) {
                return flags.contains(key);
            }

            @Override
            public int itemCount(String itemId) {
                return countOwned(player, itemId);
            }

            @Override
            public int reputation(String factionId) {
                return immutable.reputation().getOrDefault(factionId, 0);
            }

            @Override
            public boolean questDone(String questId) {
                return questState.completed(questId);
            }

            @Override
            public boolean affinity(String element) {
                return switch (element) {
                    case "jin" -> (immutable.spiritrootElements() & 1) != 0;
                    case "mu" -> (immutable.spiritrootElements() & 2) != 0;
                    case "shui" -> (immutable.spiritrootElements() & 4) != 0;
                    case "huo" -> (immutable.spiritrootElements() & 8) != 0;
                    case "tu" -> (immutable.spiritrootElements() & 16) != 0;
                    default -> false;
                };
            }

            @Override
            public int realmOrdinal(String realmId) {
                RealmTables.RealmEntry entry = RealmTables.get(player.server).realmById(realmId);
                if (entry == null) {
                    throw new ConditionDsl.EvaluationException(
                            "unknown realm id '" + realmId + "'");
                }
                return entry.ordinal();
            }

            @Override
            public int subStage() {
                return immutable.stage();
            }

            @Override
            public int luck() {
                return 0; // H6 预留，本期恒 0
            }
        };
    }

    // ===== RewardSink（引擎算"该给什么"，这里落地） =====

    @Override
    public void giveItem(String itemId, long count) {
        // 注册名 = 内容 ID 全名（strife:item_ningxu），与任务表 target / lang key / 丹方 materials 同一口径
        Item item =
                BuiltInRegistries.ITEM
                        .getOptional(ResourceLocation.fromNamespaceAndPath("strife", itemId))
                        .orElse(null);
        if (item == null) {
            player.displayClientMessage(
                    net.minecraft.network.chat.Component.literal(
                            "（奖励 " + itemId + " 的物品尚未注册，production 物品注册后补发）"),
                    false);
            return;
        }
        player.getInventory().add(new ItemStack(item, (int) Math.min(count, Integer.MAX_VALUE)));
    }

    @Override
    public void grantQi(long amount) {
        // 必须 wither 链：11 参兼容构造会把打坐/丹药/功法/任务四块状态静默清空——
        // 玩家正在打坐时交付任务奖励，修为涨了但整个打坐会话连同任务进度一起蒸发。
        StrifeData data = player.getData(StrifeAttachmentTypes.PLAYER_DATA);
        player.setData(
                StrifeAttachmentTypes.PLAYER_DATA,
                data.withQi((int) Math.min(Integer.MAX_VALUE, (long) data.qi() + amount)));
    }

    @Override
    public void advanceRealmStep() {
        // realm_step 奖励语义（JSON_SCHEMA §4.6 [拟] 草案）：小境界推进一档——修为直接置为
        // 下一档阈值（与 stageFor 同一等分口径）；满段时给到境界圆满（qi_max，获得押注突破资格，
        // 不自动突破）。境界/寿元/失败计数均不动（这不是突破，只是修行进度跳段）。
        StrifeData data = player.getData(StrifeAttachmentTypes.PLAYER_DATA);
        RealmTables.RealmEntry realm = RealmTables.get(player.server).realm(data.realmOrdinal());
        int nextQi = BreakthroughMath.stageStepQi(data.stage(), realm.qiMax(), realm.stageCount());
        player.setData(
                StrifeAttachmentTypes.PLAYER_DATA,
                data.withRealm(
                        data.realmOrdinal(),
                        BreakthroughMath.stageFor(nextQi, realm.qiMax(), realm.stageCount()),
                        nextQi,
                        data.lifespanTicks(),
                        data.breakthroughAttempts()));
        player.displayClientMessage(
                net.minecraft.network.chat.Component.literal(
                        "✦ 境界感悟：修行进度跃进（小境界 "
                                + data.stage()
                                + " → "
                                + BreakthroughMath.stageFor(
                                        nextQi, realm.qiMax(), realm.stageCount())
                                + "）"),
                false);
    }

    @Override
    public void grantSpell(String spellId) {
        // combat 领域（M2）落地前记日志，奖励缺口可见
        player.displayClientMessage(
                net.minecraft.network.chat.Component.literal("（法术 " + spellId + " 待 M2 战斗系统）"),
                false);
    }

    @Override
    public void grantTechnique(String techniqueId) {
        // 跨模块走 core 的奖励桥（quest 不能 import combat，03 §2）：没接上时明确说出来，不假装发过。
        if (!RewardBridges.grantTechnique(player, techniqueId)) {
            player.displayClientMessage(
                    Component.translatable(
                            RewardBridges.techniqueWired()
                                    ? "msg.strife.reward.technique_denied"
                                    : "msg.strife.reward.technique_unwired",
                            Component.translatable("technique.strife." + techniqueId)),
                    false);
        }
    }

    @Override
    public void setFlag(String key) {
        h3Flags.add(key);
    }

    @Override
    public void unlock(String unlockKey) {
        StrifeData data = player.getData(StrifeAttachmentTypes.PLAYER_DATA);
        player.setData(
                StrifeAttachmentTypes.PLAYER_DATA,
                data.withFlags(UnlockBits.with(data.flags(), unlockKey)));
    }

    @Override
    public void addReputation(String factionId, int delta) {
        StrifeData data = player.getData(StrifeAttachmentTypes.PLAYER_DATA);
        Map<String, Integer> reputation = new HashMap<>(data.reputation());
        reputation.merge(factionId, delta, Integer::sum);
        player.setData(
                StrifeAttachmentTypes.PLAYER_DATA, data.withReputation(Map.copyOf(reputation)));
    }

    // 旧的 ProgressSavedData（世界级 SavedData）已删除：任务进度是玩家数据，现在随 StrifeData 附件走
    // （03 §3 的 copyOnDeath 与"同一聚合对象"两条口径由此同时满足）。
}
