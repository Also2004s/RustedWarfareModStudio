package io.github.rwx.debug;

/** 回放调试性能区的只读快照；所有耗时单位为毫秒。 */
public final class ReplayPerfSnapshot {
    public int fps;
    public double fps30Avg;
    public double frameIntervalAvgMs;
    public double frameIntervalMaxMs;
    public int jankPerSec;
    public double frameTotalAvgMs;
    public double frameTotalMaxMs;
    public double submitAvgMs;
    public double submitMaxMs;

    public double logicAvgMs;
    public double logicMaxMs;
    public double customUnitAvgMs;
    public double customUnitMaxMs;
    public int customUnitCount;
    public double autoTriggerAvgMs;
    public double autoTriggerMaxMs;
    public double conditionAvgMs;
    public double conditionMaxMs;
    public long conditionChecksPerSec;
    public double actionAvgMs;
    public double actionMaxMs;
    public long actionExecsPerSec;
    public double actionOperationAvgMs;
    public double actionOperationMaxMs;
    public long actionOperationExecsPerSec;
    public double collisionAvgMs;
    public double collisionMaxMs;
    public double pathfindingAvgMs;
    public double pathfindingMaxMs;
    public double aiFormationAvgMs;
    public double aiFormationMaxMs;
    public double eventsAvgMs;
    public double eventsMaxMs;
    public double otherLogicAvgMs;
    public double otherLogicMaxMs;

    public String hotUnitName = "";
    public double hotUnitSharePercent;
    public String hotActionName = "";
    public double hotActionSharePercent;

    public double debugPollAvgMs;
    public double debugPollMaxMs;
    public double debugRecordAvgMs;
    public double debugRecordMaxMs;
}
