package io.github.rwx.debug;

import com.corrodinggames.rts.game.units.actions.AbstractUnitAction;
import com.corrodinggames.rts.game.units.custom.CustomUnit;
import com.corrodinggames.rts.game.units.custom.CustomUnitConfig;
import com.corrodinggames.rts.game.units.custom.logic.CustomAction;
import com.corrodinggames.rts.game.units.custom.logic.CustomActionDef;
import com.corrodinggames.rts.gameFramework.GameEngine;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * 回放调试性能采集：只做计时与聚合，不改变游戏逻辑、绘制流程和触发判定顺序。
 * 只在回放调试开启时工作；每帧只累加数字，生成文字仅在面板轮询快照时进行。
 */
public final class ReplayPerfTrace {

    private ReplayPerfTrace() {}

    private static final long WINDOW_NANOS = 1_000_000_000L;
    private static final long FPS30_WINDOW_NANOS = 30_000_000_000L;
    private static final long JANK_THRESHOLD_NANOS = 33_000_000L;
    private static final int FRAME_CAPACITY = 256;
    private static final int HOST_CAPACITY = 256;
    private static final int FPS30_CAPACITY = 4096;
    private static final int POLL_CAPACITY = 64;

    private static volatile boolean active;
    private static boolean pausedFrozen;

    // 当前游戏帧内的累加值（每帧清空）。
    private static long curLogicTotalNs;
    private static long curCustomUnitNs;
    private static long curAutoTriggerNs;
    private static long curConditionNs;
    private static long curActionNs;
    private static long curActionOperationNs;
    private static long curCollisionNs;
    private static long curPathfindingNs;
    private static long curAiFormationNs;
    private static long curEventsNs;
    private static long curDebugRecordNs;
    private static long curConditionChecks;
    private static long curActionExecs;
    private static long curActionOperationExecs;
    private static long curDebugRecordCount;
    private static long curDebugRecordMaxNs;
    // 事件/自动触发处理期间执行的根行动耗时，用于从事件/自动触发检查耗时中扣除，避免混算。
    private static long curAutoActionNs;
    private static long curEventActionNs;
    private static long autoActionBaseNs;
    private static long eventActionBaseNs;

    // 每帧样本环形缓冲。
    private static final long[] frameTimes = new long[FRAME_CAPACITY];
    private static final long[] frameLogicTotal = new long[FRAME_CAPACITY];
    private static final long[] frameCustomUnit = new long[FRAME_CAPACITY];
    private static final long[] frameAutoTrigger = new long[FRAME_CAPACITY];
    private static final long[] frameCondition = new long[FRAME_CAPACITY];
    private static final long[] frameAction = new long[FRAME_CAPACITY];
    private static final long[] frameActionOperation = new long[FRAME_CAPACITY];
    private static final long[] frameCollision = new long[FRAME_CAPACITY];
    private static final long[] framePathfinding = new long[FRAME_CAPACITY];
    private static final long[] frameAiFormation = new long[FRAME_CAPACITY];
    private static final long[] frameEvents = new long[FRAME_CAPACITY];
    private static final long[] frameOtherLogic = new long[FRAME_CAPACITY];
    private static final long[] frameConditionChecks = new long[FRAME_CAPACITY];
    private static final long[] frameActionExecs = new long[FRAME_CAPACITY];
    private static final long[] frameActionOperationExecs = new long[FRAME_CAPACITY];
    private static final long[] frameDebugRecord = new long[FRAME_CAPACITY];
    private static final long[] frameDebugRecordMax = new long[FRAME_CAPACITY];
    private static final long[] frameDebugRecordCount = new long[FRAME_CAPACITY];
    private static int frameCursor;
    private static int frameSampleCount;

    // 宿主帧（整帧耗时、画面提交耗时）环形缓冲。
    private static final long[] hostTimes = new long[HOST_CAPACITY];
    private static final long[] hostIntervals = new long[HOST_CAPACITY];
    private static final long[] hostFrameTotals = new long[HOST_CAPACITY];
    private static final long[] hostSubmits = new long[HOST_CAPACITY];
    private static int hostCursor;
    private static int hostSampleCount;
    private static long lastHostFrameNano;

    // 最近 30 秒有效回放帧时间戳，用于计算 30 秒平均帧率。
    private static final long[] fps30FrameTimes = new long[FPS30_CAPACITY];
    private static int fps30Cursor;
    private static int fps30SampleCount;

    // 回放调试轮询耗时环形缓冲。
    private static final long[] pollTimes = new long[POLL_CAPACITY];
    private static final long[] pollNanos = new long[POLL_CAPACITY];
    private static int pollCursor;
    private static int pollSampleCount;

    // 每秒热点归属：只在当前秒桶内累计，避免热路径生成字符串。
    private static long bucketEpochNanos = System.nanoTime();
    private static int bucketBase;
    private static int lastBucketId = Integer.MIN_VALUE;
    private static final ArrayList<CustomUnit> bucketUnits = new ArrayList<>();
    private static final IdentityHashMap<Object, long[]> actionTimes = new IdentityHashMap<>();

    private static ReplayPerfSnapshot lastSnapshot;

    public static boolean isActive() {
        return active;
    }

    public static void setActive(boolean value) {
        active = value;
    }

    public static void reset() {
        active = false;
        pausedFrozen = false;
        curLogicTotalNs = 0;
        curCustomUnitNs = 0;
        curAutoTriggerNs = 0;
        curConditionNs = 0;
        curActionNs = 0;
        curActionOperationNs = 0;
        curCollisionNs = 0;
        curPathfindingNs = 0;
        curAiFormationNs = 0;
        curEventsNs = 0;
        curDebugRecordNs = 0;
        curConditionChecks = 0;
        curActionExecs = 0;
        curActionOperationExecs = 0;
        curDebugRecordCount = 0;
        curDebugRecordMaxNs = 0;
        curAutoActionNs = 0;
        curEventActionNs = 0;
        autoActionBaseNs = 0;
        eventActionBaseNs = 0;
        frameCursor = 0;
        frameSampleCount = 0;
        hostCursor = 0;
        hostSampleCount = 0;
        lastHostFrameNano = 0;
        fps30Cursor = 0;
        fps30SampleCount = 0;
        pollCursor = 0;
        pollSampleCount = 0;
        bucketEpochNanos = System.nanoTime();
        bucketBase += 10000;
        lastBucketId = Integer.MIN_VALUE;
        bucketUnits.clear();
        actionTimes.clear();
        lastSnapshot = null;
    }

    private static int bucketFor(long nowNanos) {
        int id = bucketBase + (int) ((nowNanos - bucketEpochNanos) / 1_000_000_000L);
        if (id != lastBucketId) {
            lastBucketId = id;
            bucketUnits.clear();
            actionTimes.clear();
        }
        return id;
    }

    // ===== 原版帧边界（由 PerformanceProfiler 调用） =====

    private static boolean isReplayPausedNow() {
        if (!active) return false;
        try {
            GameEngine ge = GameEngine.getInstance();
            if (ge == null) return false;
            return ge.isPaused || ge.gameSpeed == 0.0f;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static void clearFrameAccumulators() {
        curLogicTotalNs = 0;
        curCustomUnitNs = 0;
        curAutoTriggerNs = 0;
        curConditionNs = 0;
        curActionNs = 0;
        curActionOperationNs = 0;
        curCollisionNs = 0;
        curPathfindingNs = 0;
        curAiFormationNs = 0;
        curEventsNs = 0;
        curDebugRecordNs = 0;
        curConditionChecks = 0;
        curActionExecs = 0;
        curActionOperationExecs = 0;
        curDebugRecordCount = 0;
        curDebugRecordMaxNs = 0;
    }

    private static void enterPaused() {
        if (pausedFrozen) return;
        pausedFrozen = true;
        clearFrameAccumulators();
        // 丢弃暂停瞬间尚未提交的半帧和当前热点桶，保留暂停前最后一次已提交快照。
        bucketBase += 10000;
        lastBucketId = Integer.MIN_VALUE;
        bucketUnits.clear();
        actionTimes.clear();
    }

    private static void leavePaused() {
        if (!pausedFrozen) return;
        pausedFrozen = false;
        clearFrameAccumulators();
        lastHostFrameNano = 0L;
        fps30Cursor = 0;
        fps30SampleCount = 0;
        bucketEpochNanos = System.nanoTime();
        bucketBase += 10000;
        lastBucketId = Integer.MIN_VALUE;
        bucketUnits.clear();
        actionTimes.clear();
    }

    public static void beginGameFrame() {
        if (!active) return;
        if (isReplayPausedNow()) {
            enterPaused();
            return;
        }
        if (pausedFrozen) leavePaused();
        clearFrameAccumulators();
    }

    public static void setLogicTotal(long nanos) {
        if (!active || pausedFrozen || nanos <= 0) return;
        curLogicTotalNs += nanos;
    }

    public static void commitGameFrame() {
        if (!active) return;
        if (isReplayPausedNow()) {
            enterPaused();
            return;
        }
        if (pausedFrozen) leavePaused();
        long now = System.nanoTime();
        long other = curLogicTotalNs - curCustomUnitNs - curCollisionNs - curPathfindingNs
                - curAiFormationNs - curEventsNs;
        if (other < 0) other = 0;
        int i = frameCursor;
        frameTimes[i] = now;
        frameLogicTotal[i] = curLogicTotalNs;
        frameCustomUnit[i] = curCustomUnitNs;
        frameAutoTrigger[i] = curAutoTriggerNs;
        frameCondition[i] = curConditionNs;
        frameAction[i] = curActionNs;
        frameActionOperation[i] = curActionOperationNs;
        frameCollision[i] = curCollisionNs;
        framePathfinding[i] = curPathfindingNs;
        frameAiFormation[i] = curAiFormationNs;
        frameEvents[i] = curEventsNs;
        frameOtherLogic[i] = other;
        frameConditionChecks[i] = curConditionChecks;
        frameActionExecs[i] = curActionExecs;
        frameActionOperationExecs[i] = curActionOperationExecs;
        frameDebugRecord[i] = curDebugRecordNs;
        frameDebugRecordMax[i] = curDebugRecordMaxNs;
        frameDebugRecordCount[i] = curDebugRecordCount;
        frameCursor = (i + 1) % FRAME_CAPACITY;
        if (frameSampleCount < FRAME_CAPACITY) frameSampleCount++;
    }

    // ===== 逻辑分段计时入口 =====

    public static long beginTiming() {
        return active ? System.nanoTime() : 0L;
    }

    public static long beginCustomUnitUpdate() {
        return active ? System.nanoTime() : 0L;
    }

    public static void endCustomUnitUpdate(CustomUnit unit, long startNanos) {
        if (startNanos == 0L || unit == null) return;
        long now = System.nanoTime();
        long elapsed = now - startNanos;
        curCustomUnitNs += elapsed;
        int bucket = bucketFor(now);
        if (unit.replayPerfBucket != bucket) {
            unit.replayPerfBucket = bucket;
            unit.replayPerfUpdateNanos = 0;
            bucketUnits.add(unit);
        }
        unit.replayPerfUpdateNanos += elapsed;
    }

    public static long beginAutoTrigger() {
        if (!active) return 0L;
        autoActionBaseNs = curAutoActionNs;
        return System.nanoTime();
    }

    public static void endAutoTrigger(long startNanos) {
        if (startNanos == 0L) return;
        long elapsed = System.nanoTime() - startNanos;
        long actionNs = curAutoActionNs - autoActionBaseNs;
        if (actionNs < 0L) actionNs = 0L;
        long checkNs = elapsed - actionNs;
        if (checkNs < 0L) checkNs = 0L;
        curAutoTriggerNs += checkNs;
    }

    /** 事件处理入口：事件入队/分发/绑定匹配开销，事件内执行的行动耗时单独扣除。 */
    public static long beginEventTiming() {
        if (!active) return 0L;
        eventActionBaseNs = curEventActionNs;
        return System.nanoTime();
    }

    public static void addConditionRead(long startNanos) {
        if (startNanos == 0L) return;
        curConditionNs += System.nanoTime() - startNanos;
        curConditionChecks++;
    }

    public static void addActionExecution(CustomAction action, long startNanos, boolean root, String sourceLabel) {
        if (!active || startNanos == 0L) return;
        long elapsed = System.nanoTime() - startNanos;
        curActionExecs++;
        if (root) {
            curActionNs += elapsed;
            if (sourceLabel != null) {
                if (sourceLabel.startsWith("自动触发")) {
                    curAutoActionNs += elapsed;
                } else if (sourceLabel.startsWith("事件")) {
                    curEventActionNs += elapsed;
                }
            }
        }
    }

    /** 记录一次具体动作执行的净耗时（已扣除该动作内部再次触发的子行动）。 */
    public static void addActionOperation(long nanos) {
        if (!active || pausedFrozen || nanos <= 0L) return;
        curActionOperationNs += nanos;
        curActionOperationExecs++;
    }

    public static void addCollision(long startNanos) {
        if (startNanos == 0L) return;
        curCollisionNs += System.nanoTime() - startNanos;
    }

    public static void addPathfinding(long startNanos) {
        if (startNanos == 0L) return;
        curPathfindingNs += System.nanoTime() - startNanos;
    }

    public static void addAiFormation(long startNanos) {
        if (startNanos == 0L) return;
        curAiFormationNs += System.nanoTime() - startNanos;
    }

    public static void addEvents(long startNanos) {
        if (startNanos == 0L) return;
        long elapsed = System.nanoTime() - startNanos;
        long actionNs = curEventActionNs - eventActionBaseNs;
        if (actionNs < 0L) actionNs = 0L;
        long dispatchNs = elapsed - actionNs;
        if (dispatchNs < 0L) dispatchNs = 0L;
        curEventsNs += dispatchNs;
    }

    public static long beginDebugRecord() {
        return active ? System.nanoTime() : 0L;
    }

    public static void endDebugRecord(long startNanos) {
        if (startNanos == 0L) return;
        long elapsed = System.nanoTime() - startNanos;
        curDebugRecordNs += elapsed;
        curDebugRecordCount++;
        if (elapsed > curDebugRecordMaxNs) curDebugRecordMaxNs = elapsed;
    }

    // ===== 宿主帧 / 轮询耗时 =====

    public static void recordHostFrame(long totalNanos, long submitNanos) {
        if (!active) return;
        if (pausedFrozen || isReplayPausedNow()) {
            enterPaused();
            return;
        }
        long now = System.nanoTime();
        long interval = lastHostFrameNano == 0L ? 0L : now - lastHostFrameNano;
        lastHostFrameNano = now;
        int i = hostCursor;
        hostTimes[i] = now;
        hostIntervals[i] = Math.max(0L, interval);
        hostFrameTotals[i] = Math.max(0L, totalNanos);
        hostSubmits[i] = Math.max(0L, submitNanos);
        hostCursor = (i + 1) % HOST_CAPACITY;
        if (hostSampleCount < HOST_CAPACITY) hostSampleCount++;

        int f = fps30Cursor;
        fps30FrameTimes[f] = now;
        fps30Cursor = (f + 1) % FPS30_CAPACITY;
        if (fps30SampleCount < FPS30_CAPACITY) fps30SampleCount++;
    }

    public static void recordDebugPoll(long nanos) {
        if (!active || nanos < 0L) return;
        if (pausedFrozen || isReplayPausedNow()) {
            enterPaused();
            return;
        }
        int i = pollCursor;
        pollTimes[i] = System.nanoTime();
        pollNanos[i] = nanos;
        pollCursor = (i + 1) % POLL_CAPACITY;
        if (pollSampleCount < POLL_CAPACITY) pollSampleCount++;
    }

    // ===== 快照 =====

    public static ReplayPerfSnapshot snapshot() {
        if (!active) {
            return lastSnapshot != null ? lastSnapshot : new ReplayPerfSnapshot();
        }
        if (isReplayPausedNow()) {
            enterPaused();
            return lastSnapshot != null ? lastSnapshot : new ReplayPerfSnapshot();
        }
        if (pausedFrozen) {
            return lastSnapshot != null ? lastSnapshot : new ReplayPerfSnapshot();
        }
        long now = System.nanoTime();
        ReplayPerfSnapshot out = new ReplayPerfSnapshot();

        // 引擎逻辑帧
        int engineSamples = 0;
        long logicSum = 0, logicMax = 0;
        long customSum = 0, customMax = 0;
        long autoSum = 0, autoMax = 0;
        long condSum = 0, condMax = 0;
        long actionSum = 0, actionMax = 0;
        long actionOpSum = 0, actionOpMax = 0;
        long collisionSum = 0, collisionMax = 0;
        long pathSum = 0, pathMax = 0;
        long aiSum = 0, aiMax = 0;
        long eventsSum = 0, eventsMax = 0;
        long otherSum = 0, otherMax = 0;
        long condChecks = 0, actionExecs = 0, actionOpExecs = 0;
        long debugRecSum = 0, debugRecMax = 0, debugRecCount = 0;
        for (int k = 0; k < frameSampleCount; k++) {
            int i = (frameCursor - 1 - k + FRAME_CAPACITY) % FRAME_CAPACITY;
            if (now - frameTimes[i] > WINDOW_NANOS) break;
            engineSamples++;
            logicSum += frameLogicTotal[i];
            logicMax = Math.max(logicMax, frameLogicTotal[i]);
            customSum += frameCustomUnit[i];
            customMax = Math.max(customMax, frameCustomUnit[i]);
            autoSum += frameAutoTrigger[i];
            autoMax = Math.max(autoMax, frameAutoTrigger[i]);
            condSum += frameCondition[i];
            condMax = Math.max(condMax, frameCondition[i]);
            actionSum += frameAction[i];
            actionMax = Math.max(actionMax, frameAction[i]);
            actionOpSum += frameActionOperation[i];
            actionOpMax = Math.max(actionOpMax, frameActionOperation[i]);
            collisionSum += frameCollision[i];
            collisionMax = Math.max(collisionMax, frameCollision[i]);
            pathSum += framePathfinding[i];
            pathMax = Math.max(pathMax, framePathfinding[i]);
            aiSum += frameAiFormation[i];
            aiMax = Math.max(aiMax, frameAiFormation[i]);
            eventsSum += frameEvents[i];
            eventsMax = Math.max(eventsMax, frameEvents[i]);
            otherSum += frameOtherLogic[i];
            otherMax = Math.max(otherMax, frameOtherLogic[i]);
            condChecks += frameConditionChecks[i];
            actionExecs += frameActionExecs[i];
            actionOpExecs += frameActionOperationExecs[i];
            debugRecSum += frameDebugRecord[i];
            debugRecMax = Math.max(debugRecMax, frameDebugRecordMax[i]);
            debugRecCount += frameDebugRecordCount[i];
        }

        // 最近 30 秒平均帧率（按窗口内最早到最晚有效帧的间隔计算，不足 30 秒按实际时长）。
        int fps30Frames = 0;
        long fps30Oldest = 0L;
        long fps30Newest = 0L;
        long fps30Cutoff = now - FPS30_WINDOW_NANOS;
        for (int k = 0; k < fps30SampleCount; k++) {
            int i = (fps30Cursor - 1 - k + FPS30_CAPACITY) % FPS30_CAPACITY;
            long t = fps30FrameTimes[i];
            if (t < fps30Cutoff) break;
            fps30Frames++;
            if (fps30Newest == 0L) fps30Newest = t;
            fps30Oldest = t;
        }
        if (fps30Frames >= 2 && fps30Newest > fps30Oldest) {
            out.fps30Avg = (fps30Frames - 1) * 1_000_000_000.0 / (double) (fps30Newest - fps30Oldest);
        } else {
            out.fps30Avg = 0;
        }

        // 宿主帧
        int hostSamples = 0, hostIntervalsCount = 0, jankCount = 0;
        long intervalSum = 0, intervalMax = 0;
        long hostTotalSum = 0, hostTotalMax = 0;
        long hostSubmitSum = 0, hostSubmitMax = 0;
        for (int k = 0; k < hostSampleCount; k++) {
            int i = (hostCursor - 1 - k + HOST_CAPACITY) % HOST_CAPACITY;
            if (now - hostTimes[i] > WINDOW_NANOS) break;
            hostSamples++;
            if (hostIntervals[i] > 0L) {
                hostIntervalsCount++;
                intervalSum += hostIntervals[i];
                intervalMax = Math.max(intervalMax, hostIntervals[i]);
                if (hostIntervals[i] > JANK_THRESHOLD_NANOS) jankCount++;
            }
            hostTotalSum += hostFrameTotals[i];
            hostTotalMax = Math.max(hostTotalMax, hostFrameTotals[i]);
            hostSubmitSum += hostSubmits[i];
            hostSubmitMax = Math.max(hostSubmitMax, hostSubmits[i]);
        }

        // 调试轮询
        int pollSamples = 0;
        long pollSum = 0, pollMax = 0;
        for (int k = 0; k < pollSampleCount; k++) {
            int i = (pollCursor - 1 - k + POLL_CAPACITY) % POLL_CAPACITY;
            if (now - pollTimes[i] > WINDOW_NANOS) break;
            pollSamples++;
            pollSum += pollNanos[i];
            pollMax = Math.max(pollMax, pollNanos[i]);
        }

        boolean hasRecentFrame = engineSamples > 0 || hostSamples > 0;
        if (!hasRecentFrame) {
            if (lastSnapshot != null) return lastSnapshot;
        }

        out.fps = hostIntervalsCount > 0
                ? (int) Math.round(1_000_000_000.0 / ((double) intervalSum / hostIntervalsCount))
                : 0;
        out.frameIntervalAvgMs = hostIntervalsCount > 0 ? toMs(intervalSum / (double) hostIntervalsCount) : 0;
        out.frameIntervalMaxMs = toMs(intervalMax);
        out.jankPerSec = jankCount;

        double hostDiv = hostSamples > 0 ? hostSamples : 1;
        out.frameTotalAvgMs = toMs(hostTotalSum / hostDiv);
        out.frameTotalMaxMs = toMs(hostTotalMax);
        out.submitAvgMs = toMs(hostSubmitSum / hostDiv);
        out.submitMaxMs = toMs(hostSubmitMax);

        double engineDiv = engineSamples > 0 ? engineSamples : 1;
        out.logicAvgMs = toMs(logicSum / engineDiv);
        out.logicMaxMs = toMs(logicMax);
        out.customUnitAvgMs = toMs(customSum / engineDiv);
        out.customUnitMaxMs = toMs(customMax);
        out.autoTriggerAvgMs = toMs(autoSum / engineDiv);
        out.autoTriggerMaxMs = toMs(autoMax);
        out.conditionAvgMs = toMs(condSum / engineDiv);
        out.conditionMaxMs = toMs(condMax);
        out.conditionChecksPerSec = condChecks;
        out.actionAvgMs = toMs(actionSum / engineDiv);
        out.actionMaxMs = toMs(actionMax);
        out.actionExecsPerSec = actionExecs;
        out.actionOperationAvgMs = toMs(actionOpSum / engineDiv);
        out.actionOperationMaxMs = toMs(actionOpMax);
        out.actionOperationExecsPerSec = actionOpExecs;
        out.collisionAvgMs = toMs(collisionSum / engineDiv);
        out.collisionMaxMs = toMs(collisionMax);
        out.pathfindingAvgMs = toMs(pathSum / engineDiv);
        out.pathfindingMaxMs = toMs(pathMax);
        out.aiFormationAvgMs = toMs(aiSum / engineDiv);
        out.aiFormationMaxMs = toMs(aiMax);
        out.eventsAvgMs = toMs(eventsSum / engineDiv);
        out.eventsMaxMs = toMs(eventsMax);
        out.otherLogicAvgMs = toMs(otherSum / engineDiv);
        out.otherLogicMaxMs = toMs(otherMax);

        out.debugRecordAvgMs = debugRecCount > 0 ? toMs(debugRecSum / (double) debugRecCount) : 0;
        out.debugRecordMaxMs = toMs(debugRecMax);
        out.debugPollAvgMs = pollSamples > 0 ? toMs(pollSum / (double) pollSamples) : 0;
        out.debugPollMaxMs = toMs(pollMax);

        fillHotspots(out);
        lastSnapshot = out;
        return out;
    }

    private static void fillHotspots(ReplayPerfSnapshot out) {
        long totalUnitNanos = 0;
        CustomUnitConfig topConfig = null;
        long topUnitNanos = 0;
        IdentityHashMap<CustomUnitConfig, long[]> byConfig = new IdentityHashMap<>();
        int liveCustomUnits = 0;
        for (int i = 0; i < bucketUnits.size(); i++) {
            CustomUnit unit = bucketUnits.get(i);
            if (unit == null || unit.unitConfig == null) continue;
            liveCustomUnits++;
            long nanos = unit.replayPerfUpdateNanos;
            totalUnitNanos += nanos;
            long[] agg = byConfig.get(unit.unitConfig);
            if (agg == null) {
                agg = new long[1];
                byConfig.put(unit.unitConfig, agg);
            }
            agg[0] += nanos;
            if (agg[0] > topUnitNanos) {
                topUnitNanos = agg[0];
                topConfig = unit.unitConfig;
            }
        }
        out.customUnitCount = liveCustomUnits;
        if (topConfig != null && totalUnitNanos > 0) {
            String name = "";
            try {
                name = topConfig.getUnitName();
            } catch (Throwable ignored) {
            }
            if (name == null || name.trim().isEmpty()) {
                name = topConfig.name == null ? "" : topConfig.name;
            }
            out.hotUnitName = name;
            out.hotUnitSharePercent = topUnitNanos * 100.0 / totalUnitNanos;
        }

        long totalActionNanos = 0;
        Object topAction = null;
        long topActionNanos = 0;
        for (Map.Entry<Object, long[]> entry : actionTimes.entrySet()) {
            long val = entry.getValue()[0];
            totalActionNanos += val;
            if (val > topActionNanos) {
                topActionNanos = val;
                topAction = entry.getKey();
            }
        }
        if (topAction != null && totalActionNanos > 0) {
            out.hotActionName = actionDisplayName(topAction);
            out.hotActionSharePercent = topActionNanos * 100.0 / totalActionNanos;
        }
    }

    private static String actionDisplayName(Object action) {
        if (action instanceof CustomAction) {
            CustomActionDef def = ((CustomAction) action).actionDef;
            if (def != null) {
                if (def.displayName != null && !def.displayName.trim().isEmpty()) return def.displayName;
                if (def.name != null && !def.name.trim().isEmpty()) return def.name;
                if (def.stringId != null && !def.stringId.trim().isEmpty()) return def.stringId;
            }
        }
        if (action instanceof AbstractUnitAction) {
            AbstractUnitAction a = (AbstractUnitAction) action;
            try {
                String name = a.getDisplayName();
                if (name != null && !name.trim().isEmpty()) return name;
            } catch (Throwable ignored) {
            }
            try {
                String id = a.getActionIdString();
                if (id != null && !id.trim().isEmpty()) return id;
            } catch (Throwable ignored) {
            }
        }
        return "—";
    }

    private static double toMs(double nanosOrAvgNanos) {
        return nanosOrAvgNanos / 1_000_000.0;
    }
}
