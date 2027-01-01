package com.corrodinggames.rts.game.units;

import com.corrodinggames.rts.game.PlayerTeam;
import com.corrodinggames.rts.game.units.actions.AbstractUnitAction;
import com.corrodinggames.rts.game.units.actions.ActionId;
import com.corrodinggames.rts.game.units.actions.ActionType;
import com.corrodinggames.rts.game.units.actions.FilteredUnitAction;
import com.corrodinggames.rts.game.units.custom.CustomUnit;
import com.corrodinggames.rts.game.units.custom.condition.StoredResourceEntry;
import com.corrodinggames.rts.game.units.custom.condition.StoredResources;
import com.corrodinggames.rts.game.units.custom.condition.resources.Resource;
import com.corrodinggames.rts.gameFramework.GameEngine;
import com.corrodinggames.rts.gameFramework.ui.GameInterfaceRenderer;
import com.corrodinggames.rts.gameFramework.ui.GameUI;
import io.github.rwx.debug.ReplayPerfSnapshot;
import io.github.rwx.debug.ReplayPerfTrace;
import io.github.rwx.mod.impl.EditorHooks;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Thin bridge that exposes the original EditorOrBuilder sandbox action list to the host Compose panel.
 * No sandbox behaviour is implemented here: every action is the original action instance from
 * EditorOrBuilder.getAvailableActions(), and execution goes through the original action callbacks or
 * EditorOrBuilder.performUnitActionAt.
 */
public final class RwxEditorSandboxBridge {

    private RwxEditorSandboxBridge() {}

    private static EditorOrBuilder hostDetachedEditor;
    private static Object hostEditorTileMap;

    /**
     * Editor instance backing the host bottom "沙盒" panel.
     * In sandbox mode this is the original GameUI editor; in normal/saved modes it is a detached editor
     * kept off the selection list so the game's own in-game sandbox menu stays sandbox-only.
     */
    public static EditorOrBuilder ensureHostEditor(GameEngine ge) {
        if (ge == null || ge.gameUI == null || ge.replayEngine == null || ge.replayEngine.isReplaying()) return null;
        EditorOrBuilder current = ge.gameUI.getEditorOrBuilder();
        if (ge.isGameStarted) {
            if (current == hostDetachedEditor) hostDetachedEditor = null;
            if (current != null && !current.isDestroyed && !current.isDead) return current;
            return null;
        }
        if (current != null && current == hostDetachedEditor && hostEditorTileMap == ge.tileMap
                && !current.isDestroyed && !current.isDead) {
            return current;
        }
        if (current != null) {
            ge.gameUI.clearEditorOrBuilder();
        }
        EditorOrBuilder editor = new EditorOrBuilder(false);
        editor.setUnitTeam(ge.playerTeam);
        ge.gameUI.setEditorOrBuilder(editor);
        hostDetachedEditor = editor;
        hostEditorTileMap = ge.tileMap;
        return editor;
    }

    public static boolean hasDetachedHostEditor() {
        GameEngine ge = GameEngine.getInstance();
        return ge != null && hostDetachedEditor != null && ge.gameUI != null
                && ge.gameUI.getEditorOrBuilder() == hostDetachedEditor
                && !hostDetachedEditor.isDestroyed && !hostDetachedEditor.isDead
                && hostEditorTileMap == ge.tileMap;
    }

    public static boolean shouldPreserveDetachedEditor(EditorOrBuilder editor) {
        GameEngine ge = GameEngine.getInstance();
        return ge != null && editor != null && editor == hostDetachedEditor
                && ge.gameUI != null && ge.gameUI.getEditorOrBuilder() == editor && !ge.isGameStarted
                && hostEditorTileMap == ge.tileMap && !ge.replayEngine.isReplaying();
    }

    /** Hide the original in-game sandbox action list outside sandbox mode; the host bottom panel is the entry. */
    public static boolean shouldHideGameSideActions(BaseUnit baseUnit) {
        GameEngine ge = GameEngine.getInstance();
        return ge != null && !ge.isGameStarted && baseUnit instanceof EditorOrBuilder
                && baseUnit == hostDetachedEditor;
    }

    public static final class ActionItem {
        public final int index;
        public final String actionId;
        public final String key;
        public final String label;
        public final boolean targeted;
        public final boolean unitAction;
        public final boolean enabled;
        public final boolean affordable;
        public final boolean visible;
        public final boolean active;

        ActionItem(
                int index,
                String actionId,
                String key,
                String label,
                boolean targeted,
                boolean unitAction,
                boolean enabled,
                boolean affordable,
                boolean visible,
                boolean active
        ) {
            this.index = index;
            this.actionId = actionId;
            this.key = key;
            this.label = label;
            this.targeted = targeted;
            this.unitAction = unitAction;
            this.enabled = enabled;
            this.affordable = affordable;
            this.visible = visible;
            this.active = active;
        }
    }

    public static final class Snapshot {
        public final String tabName;
        public final List<ActionItem> actions;

        Snapshot(String tabName, List<ActionItem> actions) {
            this.tabName = tabName;
            this.actions = actions;
        }
    }

    public static Snapshot snapshot() {
        GameEngine ge = GameEngine.getInstance();
        if (ge == null || ge.gameUI == null) return null;
        EditorOrBuilder editor = ensureHostEditor(ge);
        if (editor == null) return null;
        ArrayList raw = editor.getAvailableActions();
        if (raw == null) return null;
        String tabName = editor.G == null ? EditorTab.all.getTabName() : editor.G.getTabName();
        ArrayList<ActionItem> out = new ArrayList<>(raw.size());
        int size = raw.size();
        for (int i = 0; i < size; i++) {
            Object obj = raw.get(i);
            if (!(obj instanceof AbstractUnitAction)) continue;
            AbstractUnitAction action = (AbstractUnitAction) obj;
            out.add(buildItem(editor, i, action));
        }
        return new Snapshot(tabName, Collections.unmodifiableList(out));
    }

    private static ActionItem buildItem(EditorOrBuilder editor, int index, AbstractUnitAction action) {
        AbstractUnitAction wrapped = EditorOrBuilder.unwrapEditorAction(action);
        if (wrapped == null) wrapped = action;
        String actionId = action.getActionIdString();
        String key = classify(wrapped, action);
        UnitType unitType = action.getUnitType();
        boolean unitAction = unitType != null;

        String label;
        try {
            label = action.getDisplayName();
        } catch (Throwable t) {
            label = actionId;
        }
        try {
            ActionType type = action.getActionType();
            if (type == ActionType.infoOnly
                    || wrapped == EditorOrBuilder.freezeAIAction
                    || wrapped == EditorOrBuilder.u
                    || wrapped == EditorOrBuilder.changeAllianceAction
                    || wrapped == EditorOrBuilder.startRecordingAction
                    || wrapped == EditorOrBuilder.s) {
                String selection = action.getSelectionDisplayText();
                if (selection != null && !selection.isEmpty()) label = selection;
            }
            if (type == ActionType.infoOnly && wrapped instanceof TeamChangeAction) {
                String selection = action.getSelectionDisplayText();
                if (selection != null && !selection.isEmpty()) {
                    label = selection;
                } else if (editor.team != null) {
                    label = "队伍 - " + (editor.team.teamId + 1);
                }
            }
        } catch (Throwable ignored) {
        }
        if (label == null || label.isEmpty()) label = actionId;
        label = localizeActionText(action, label);

        boolean enabled;
        try {
            enabled = wrapped.isEnabled(editor);
        } catch (Throwable t) {
            enabled = false;
        }
        boolean infoOnly = false;
        try {
            infoOnly = action.getActionType() == ActionType.infoOnly;
        } catch (Throwable ignored) {
        }
        boolean affordable;
        try {
            affordable = wrapped.canAfford(editor, true);
        } catch (Throwable t) {
            affordable = true;
        }
        boolean visible = true;
        if (unitAction) {
            EditorTab tab = editor.G == null ? EditorTab.all : editor.G;
            if (tab == EditorTab.modded || tab == EditorTab.types || tab == EditorTab.search) {
                try {
                    visible = tab.matches(unitType);
                } catch (Throwable t) {
                    visible = true;
                }
            }
        }
        boolean targeted = false;
        try {
            ActionType type = action.getActionType();
            targeted = type == ActionType.targetGround || type == ActionType.placeBuilding;
            if (type == ActionType.infoOnly) enabled = false;
        } catch (Throwable ignored) {
        }
        boolean active = false;
        try {
            if (wrapped == EditorOrBuilder.v) active = geSpeed() == 0.0f;
            else if (wrapped == EditorOrBuilder.w) active = geSpeed() == 0.1f;
            else if (wrapped == EditorOrBuilder.x) active = geSpeed() > 1.0f;
            else if (wrapped == EditorOrBuilder.u) active = editor.freezeAllAIs;
            else if (wrapped == EditorOrBuilder.freezeAIAction) {
                active = editor.team instanceof com.corrodinggames.rts.game.ai.AIController
                        && ((com.corrodinggames.rts.game.ai.AIController) editor.team).aiUnitManagementTimer > 0.0f;
            }
            else if (wrapped == EditorOrBuilder.startRecordingAction) active = GameEngine.getInstance().replayEngine.isRecording();
            else if (wrapped == EditorOrBuilder.s) active = GameEngine.getInstance().replayEngine.isReplaying();
            else if (wrapped == EditorOrBuilder.y) active = editor.G == EditorTab.search;
            else if (wrapped == EditorOrBuilder.t) active = GameEngine.getInstance().isMenuOpen;
            else if (wrapped == EditorOrBuilder.z) active = GameEngine.getInstance().isDebugTempMode;
            else if (wrapped == EditorOrBuilder.B) active = GameEngine.getInstance().isTriggerDebugMode;
        } catch (Throwable ignored) {
        }
        return new ActionItem(
                index, actionId, key, label,
                targeted, unitAction, enabled, affordable, visible, active
        );
    }

    private static float geSpeed() {
        GameEngine ge = GameEngine.getInstance();
        return ge == null ? 1.0f : ge.gameSpeed;
    }

    public static final class ReplayField {
        public final String label;
        public final String value;
        public final boolean fullWidth;

        ReplayField(String label, String value, boolean fullWidth) {
            this.label = label;
            this.value = value;
            this.fullWidth = fullWidth;
        }
    }

    public static final class ReplayActionRank {
        public final String name;
        public final boolean hidden;
        public final int count;
        public final double perSec;
        public final double selfMs;
        public final double actionMs;
        public final double inclusiveMs;
        public final double peakMs;

        ReplayActionRank(String name, boolean hidden, int count, double perSec, double selfMs, double actionMs, double inclusiveMs, double peakMs) {
            this.name = name;
            this.hidden = hidden;
            this.count = count;
            this.perSec = perSec;
            this.selfMs = selfMs;
            this.actionMs = actionMs;
            this.inclusiveMs = inclusiveMs;
            this.peakMs = peakMs;
        }
    }

    public static final class ReplayOperationRank {
        public final String name;
        public final String actionName;
        public final boolean hidden;
        public final int count;
        public final double perSec;
        public final double totalMs;
        public final double peakMs;

        ReplayOperationRank(String name, String actionName, boolean hidden, int count, double perSec, double totalMs, double peakMs) {
            this.name = name;
            this.actionName = actionName;
            this.hidden = hidden;
            this.count = count;
            this.perSec = perSec;
            this.totalMs = totalMs;
            this.peakMs = peakMs;
        }
    }

    public static final class ReplayRecentAction {
        public final String name;
        public final boolean hidden;
        public final String source;
        public final String parentName;
        public final String condition;
        public final String operations;
        public final int depth;

        ReplayRecentAction(String name, boolean hidden, String source, String parentName, String condition, String operations, int depth) {
            this.name = name;
            this.hidden = hidden;
            this.source = source;
            this.parentName = parentName;
            this.condition = condition;
            this.operations = operations;
            this.depth = depth;
        }
    }

    public static final class ReplayTeamResources {
        public final int key;
        public final String label;
        public final int colorArgb;
        public final List<ReplayField> resources;

        ReplayTeamResources(int key, String label, int colorArgb, List<ReplayField> resources) {
            this.key = key;
            this.label = label;
            this.colorArgb = colorArgb;
            this.resources = resources;
        }
    }

    public static final class ReplayUnitDebugInfo {
        public final String title;
        public final String typeShort;
        public final int selectedCount;
        public final List<ReplayField> baseFields;
        public final List<ReplayField> debugFields;
        public final List<String> memoryLines;
        public final List<String> extraLines;
        public final boolean hasLastAction;
        public final String lastActionName;
        public final boolean lastActionHidden;
        public final String lastActionCondition;
        public final String lastActionSource;
        public final String lastActionParent;
        public final List<ReplayRecentAction> recentActions;
        public final List<ReplayActionRank> actionRanks;
        public final List<ReplayOperationRank> operationRanks;
        public final List<ReplayActionRank> globalActionRanks;
        public final List<ReplayOperationRank> globalOperationRanks;
        public final List<ReplayTeamResources> teamResources;
        public final ReplayPerfSnapshot perf;

        ReplayUnitDebugInfo(
                String title,
                String typeShort,
                int selectedCount,
                List<ReplayField> baseFields,
                List<ReplayField> debugFields,
                List<String> memoryLines,
                List<String> extraLines,
                boolean hasLastAction,
                String lastActionName,
                boolean lastActionHidden,
                String lastActionCondition,
                String lastActionSource,
                String lastActionParent,
                List<ReplayRecentAction> recentActions,
                List<ReplayActionRank> actionRanks,
                List<ReplayOperationRank> operationRanks,
                List<ReplayActionRank> globalActionRanks,
                List<ReplayOperationRank> globalOperationRanks,
                List<ReplayTeamResources> teamResources,
                ReplayPerfSnapshot perf
        ) {
            this.title = title;
            this.typeShort = typeShort;
            this.selectedCount = selectedCount;
            this.baseFields = baseFields;
            this.debugFields = debugFields;
            this.memoryLines = memoryLines;
            this.extraLines = extraLines;
            this.hasLastAction = hasLastAction;
            this.lastActionName = lastActionName;
            this.lastActionHidden = lastActionHidden;
            this.lastActionCondition = lastActionCondition;
            this.lastActionSource = lastActionSource;
            this.lastActionParent = lastActionParent;
            this.recentActions = recentActions;
            this.actionRanks = actionRanks;
            this.operationRanks = operationRanks;
            this.globalActionRanks = globalActionRanks;
            this.globalOperationRanks = globalOperationRanks;
            this.teamResources = teamResources;
            this.perf = perf;
        }
    }

    /** 重新加载/重播回放时清空所有单位的全局回放触发记录。 */
    public static void resetReplayActionTrace() {
        CustomUnit.resetReplayActionTrace();
    }

    /** 清空回放性能采集数据（进入新回放/重播时调用）。 */
    public static void resetReplayPerf() {
        ReplayPerfTrace.reset();
    }

    public static void setReplayPerfActive(boolean active) {
        ReplayPerfTrace.setActive(active);
    }

    public static boolean isReplayPerfActive() {
        return ReplayPerfTrace.isActive();
    }

    public static void recordReplayHostFrame(long totalNanos, long submitNanos) {
        ReplayPerfTrace.recordHostFrame(totalNanos, submitNanos);
    }

    public static void recordReplayDebugPoll(long nanos) {
        ReplayPerfTrace.recordDebugPoll(nanos);
    }

    private static List<ReplayTeamResources> buildReplayTeamResources() {
        ArrayList<ReplayTeamResources> out = new ArrayList<>();
        ArrayList<PlayerTeam> teams = PlayerTeam.getTeams();
        if (teams == null) return Collections.unmodifiableList(out);
        int index = 0;
        for (int i = 0; i < teams.size(); i++) {
            PlayerTeam team = teams.get(i);
            if (team == null) continue;
            String label = team.teamName;
            if (label == null || label.trim().isEmpty()) label = "队伍 " + (team.teamId + 1);
            String slot = team.getTeamSlotLabel();
            if (slot != null && !slot.isEmpty()) label = label + " (" + slot + ")";
            out.add(new ReplayTeamResources(
                    index,
                    label,
                    team.getTeamColorArgb(),
                    buildTeamResourceFields(team)
            ));
            index++;
        }
        return Collections.unmodifiableList(out);
    }

    private static List<ReplayField> buildTeamResourceFields(PlayerTeam team) {
        ArrayList<ReplayField> fields = new ArrayList<>();
        if (team == null) return Collections.unmodifiableList(fields);
        fields.add(new ReplayField(
                "资金",
                replayResourceValue(team, Resource.CREDITS, team.getDisplayedCreditsTotal()),
                false
        ));
        StoredResources stored = team.getDisplayedCustomResources();
        ArrayList<Resource> custom = new ArrayList<>();
        ArrayList<Resource> seen = new ArrayList<>();
        seen.add(Resource.CREDITS);
        if (stored != null) {
            int size = stored.entries.size;
            Object[] elements = stored.entries.getElements();
            for (int i = 0; i < size; i++) {
                Object entryObj = elements[i];
                if (!(entryObj instanceof StoredResourceEntry)) continue;
                Resource resource = ((StoredResourceEntry) entryObj).resource;
                if (resource == null || resource.isBuiltIn() || seen.contains(resource)) continue;
                seen.add(resource);
                custom.add(resource);
            }
        }
        for (Resource resource : Resource.getActiveResources()) {
            if (resource == null || resource.isBuiltIn() || !resource.isGlobal() || seen.contains(resource)) continue;
            seen.add(resource);
            custom.add(resource);
        }
        Collections.sort(custom, new Comparator<Resource>() {
            @Override
            public int compare(Resource a, Resource b) {
                return Float.compare(a.displayPos, b.displayPos);
            }
        });
        for (Resource resource : custom) {
            double amount = stored != null ? stored.getAmount(resource) : team.getCustomResourceAmount(resource);
            String label = resource.getDisplayName();
            if (label == null || label.trim().isEmpty()) label = resource.name == null ? "" : resource.name;
            String value = replayResourceValue(team, resource, amount);
            fields.add(new ReplayField(
                    label,
                    value,
                    label.length() > 8 || value.length() > 18
            ));
        }
        return Collections.unmodifiableList(fields);
    }

    private static String replayResourceValue(PlayerTeam team, Resource resource, double amount) {
        String text = resource.formatAmount(amount, true);
        try {
            int income = team.getResourceIncomeRate(resource);
            int drain = team.getResourceDrainRate(resource);
            if (drain != 0) {
                return text + "(+" + income + ")(-" + drain + ")";
            }
            if (income != 0) {
                return text + (income >= 0 ? "(+" + income + ")" : "(" + income + ")");
            }
        } catch (Throwable ignored) {
        }
        return text;
    }

    private static List<ReplayActionRank> toReplayActionRanks(List<CustomUnit.ReplayActionStat> stats) {
        ArrayList<ReplayActionRank> ranks = new ArrayList<>();
        if (stats == null) return Collections.unmodifiableList(ranks);
        for (CustomUnit.ReplayActionStat stat : stats) {
            ranks.add(new ReplayActionRank(
                    stat.name == null ? "" : stat.name,
                    stat.hidden,
                    stat.count,
                    stat.perSec,
                    stat.selfNanos / 1_000_000.0,
                    stat.actionNanos / 1_000_000.0,
                    stat.inclusiveNanos / 1_000_000.0,
                    stat.peakNanos / 1_000_000.0
            ));
        }
        return Collections.unmodifiableList(ranks);
    }

    private static List<ReplayOperationRank> toReplayOperationRanks(List<CustomUnit.ReplayOperationStat> stats) {
        ArrayList<ReplayOperationRank> ranks = new ArrayList<>();
        if (stats == null) return Collections.unmodifiableList(ranks);
        for (CustomUnit.ReplayOperationStat stat : stats) {
            ranks.add(new ReplayOperationRank(
                    stat.name == null ? "" : stat.name,
                    stat.actionName == null ? "" : stat.actionName,
                    stat.hidden,
                    stat.count,
                    stat.perSec,
                    stat.totalNanos / 1_000_000.0,
                    stat.peakNanos / 1_000_000.0
            ));
        }
        return Collections.unmodifiableList(ranks);
    }

    private static List<ReplayRecentAction> toReplayRecentActions(List<CustomUnit.ReplayActionItem> items) {
        ArrayList<ReplayRecentAction> out = new ArrayList<>();
        if (items == null) return Collections.unmodifiableList(out);
        for (CustomUnit.ReplayActionItem item : items) {
            out.add(new ReplayRecentAction(
                    item.name == null ? "" : item.name,
                    item.hidden,
                    item.sourceLabel == null ? "" : item.sourceLabel,
                    item.parentName == null ? "" : item.parentName,
                    item.condition == null ? "" : item.condition,
                    item.operationsSummary == null ? "" : item.operationsSummary,
                    item.depth
            ));
        }
        return Collections.unmodifiableList(out);
    }

    /** Structured replay-only debug view built from the original debug tooltip text. */
    public static ReplayUnitDebugInfo replayDebugInfo() {
        GameEngine ge = GameEngine.getInstance();
        if (ge == null || ge.gameUI == null || ge.replayEngine == null || !ge.replayEngine.isReplaying()) return null;
        ge.isDebugTempMode = true;
        BaseUnit unit = null;
        int selectedCount = 0;
        if (ge.gameUI.selectedUnitsList != null) {
            for (BaseUnit candidate : ge.gameUI.selectedUnitsList) {
                if (candidate != null && !candidate.isDead) {
                    selectedCount++;
                    if (unit == null) unit = candidate;
                }
            }
        }
        if (unit == null) {
            return new ReplayUnitDebugInfo(
                    "",
                    "",
                    0,
                    Collections.<ReplayField>emptyList(),
                    Collections.<ReplayField>emptyList(),
                    Collections.<String>emptyList(),
                    Collections.<String>emptyList(),
                    false,
                    "",
                    false,
                    "",
                    "",
                    "",
                    Collections.<ReplayRecentAction>emptyList(),
                    Collections.<ReplayActionRank>emptyList(),
                    Collections.<ReplayOperationRank>emptyList(),
                    toReplayActionRanks(CustomUnit.getGlobalReplayActionRanking()),
                    toReplayOperationRanks(CustomUnit.getGlobalReplayOperationRanking()),
                    buildReplayTeamResources(),
                    ReplayPerfTrace.snapshot()
            );
        }
        String title = unit.getUnitType().getUnitName();
        String typeShort = unit.getUnitType().getUnitTypeDescriptionShort();
        String raw = GameInterfaceRenderer.clearMessageIfSame(unit, true, true, false);
        ArrayList<ReplayField> base = new ArrayList<>();
        ArrayList<ReplayField> debug = new ArrayList<>();
        ArrayList<String> memory = new ArrayList<>();
        ArrayList<String> extra = new ArrayList<>();
        String[] lines = raw == null ? new String[0] : raw.split("\n", -1);
        int debugStart = -1;
        for (int i = 0; i < lines.length; i++) {
            if ("--Debug--".equals(lines[i].trim())) {
                debugStart = i;
                break;
            }
        }
        int baseEnd = debugStart < 0 ? lines.length : debugStart;
        for (int i = 0; i < baseEnd; i++) {
            String line = lines[i].trim();
            if (line.isEmpty()) continue;
            if (i == 0 && (line.equals(title) || line.equals(typeShort))) continue;
            ReplayField field = parseReplayField(line, false);
            if (field != null) base.add(field);
        }
        if (unit.team != null) {
            String teamName = unit.team.teamName;
            String slot = unit.team.getTeamSlotLabel();
            String teamText = (teamName != null && !teamName.isEmpty()) ? teamName : ("队伍 " + (unit.team.teamId + 1));
            if (slot != null && !slot.isEmpty()) teamText = teamText + " (" + slot + ")";
            debug.add(new ReplayField("队伍", teamText, false));
        }
        if (debugStart >= 0) {
            boolean inMemory = false;
            for (int i = debugStart + 1; i < lines.length; i++) {
                String line = lines[i].trim();
                if (line.isEmpty()) continue;
                if (line.startsWith("-- memory --")) {
                    inMemory = true;
                    int colon = line.indexOf(':');
                    if (colon >= 0 && colon + 1 < line.length()) {
                        String rest = line.substring(colon + 1).trim();
                        if (!rest.isEmpty()) memory.add(rest);
                    }
                    continue;
                }
                if (inMemory) {
                    memory.add(line);
                    continue;
                }
                if (line.startsWith("--") && line.endsWith("--")) {
                    extra.add(line);
                    continue;
                }
                if (line.startsWith("(mod:") && line.endsWith(")")) {
                    String value = line.substring(5, line.length() - 1).trim();
                    debug.add(new ReplayField("所属模组", value, value.length() > 14));
                    continue;
                }
                ReplayField field = parseReplayField(line, true);
                if (field != null) debug.add(field);
                else extra.add(line);
            }
        }
        boolean hasLastAction = false;
        String lastActionName = "";
        boolean lastActionHidden = false;
        String lastActionCondition = "";
        String lastActionSource = "";
        String lastActionParent = "";
        ArrayList<ReplayRecentAction> recentActions = new ArrayList<>();
        ArrayList<ReplayActionRank> actionRanks = new ArrayList<>();
        ArrayList<ReplayOperationRank> operationRanks = new ArrayList<>();
        if (unit instanceof CustomUnit) {
            CustomUnit customUnit = (CustomUnit) unit;
            hasLastAction = customUnit.hasReplayActionTrace();
            lastActionName = customUnit.getReplayLastActionName();
            lastActionHidden = customUnit.isReplayLastActionHidden();
            lastActionCondition = customUnit.getReplayLastActionCondition();
            recentActions.addAll(toReplayRecentActions(customUnit.getRecentReplayActions(20)));
            if (!recentActions.isEmpty()) {
                lastActionSource = recentActions.get(0).source;
                lastActionParent = recentActions.get(0).parentName;
            }
            actionRanks.addAll(toReplayActionRanks(customUnit.getReplayActionRanking()));
            operationRanks.addAll(toReplayOperationRanks(customUnit.getReplayOperationRanking()));
        }
        return new ReplayUnitDebugInfo(
                title,
                typeShort,
                selectedCount,
                Collections.unmodifiableList(base),
                Collections.unmodifiableList(debug),
                Collections.unmodifiableList(memory),
                Collections.unmodifiableList(extra),
                hasLastAction,
                lastActionName == null ? "" : lastActionName,
                lastActionHidden,
                lastActionCondition == null ? "" : lastActionCondition,
                lastActionSource == null ? "" : lastActionSource,
                lastActionParent == null ? "" : lastActionParent,
                Collections.unmodifiableList(recentActions),
                Collections.unmodifiableList(actionRanks),
                Collections.unmodifiableList(operationRanks),
                toReplayActionRanks(CustomUnit.getGlobalReplayActionRanking()),
                toReplayOperationRanks(CustomUnit.getGlobalReplayOperationRanking()),
                buildReplayTeamResources(),
                ReplayPerfTrace.snapshot()
        );
    }

    private static ReplayField parseReplayField(String line, boolean debugKey) {
        int idx = line.indexOf("：");
        if (idx < 0) idx = line.indexOf(':');
        if (idx <= 0) return new ReplayField("", line, true);
        String rawKey = line.substring(0, idx).trim();
        String value = line.substring(idx + 1).trim();
        String label = debugKey ? localizeReplayKey(rawKey) : rawKey;
        boolean full = value.length() > (debugKey ? 16 : 20)
                || "所属模组".equals(label)
                || "标签".equals(label)
                || "附着于".equals(label)
                || "目标1".equals(label)
                || "目标2".equals(label)
                || "攻击".equals(label);
        return new ReplayField(label, value, full);
    }

    private static String localizeReplayKey(String key) {
        if ("name".equals(key)) return "名称";
        if ("id".equals(key)) return "ID";
        if ("flags".equals(key)) return "标记";
        if ("ammo".equals(key)) return "弹药";
        if ("x".equals(key)) return "X";
        if ("y".equals(key)) return "Y";
        if ("x/y speed".equals(key)) return "速度向量";
        if ("height".equals(key)) return "高度";
        if ("dir".equals(key)) return "朝向";
        if ("built".equals(key)) return "建造进度";
        if ("frame".equals(key)) return "动画帧";
        if ("drawLayer".equals(key)) return "绘制层";
        if ("tags".equals(key)) return "标签";
        if ("attachedTo".equals(key)) return "附着于";
        if ("customTarget1".equals(key)) return "目标1";
        if ("customTarget2".equals(key)) return "目标2";
        if ("customTimer".equals(key)) return "计时器";
        return key;
    }

    /** Chinese labels for the original sandbox editor buttons, applied to both host panel and in-game action list. */
    public static String localizeActionText(AbstractUnitAction action, String rawText) {
        if (action == null) return rawText;
        String text = rawText == null ? "" : rawText;
        AbstractUnitAction wrapped = EditorOrBuilder.unwrapEditorAction(action);
        if (wrapped == null) wrapped = action;
        try {
            if (wrapped == EditorOrBuilder.reloadUnitsAction) return "重载单位";
            if (wrapped == EditorOrBuilder.reloadOnlyActiveUnitsAction) return "快速重载";
            if (wrapped == EditorOrBuilder.y) {
                if (text.startsWith("Search: ")) return "搜索：" + text.substring("Search: ".length());
                return "搜索单位";
            }
            if (wrapped instanceof AddCreditsAction) return "添加资金";
            if (wrapped == EditorOrBuilder.removeUnitsAction) return "定点删除单位";
            if (wrapped == EditorOrBuilder.killUnitsAction) return "定点击杀单位";
            if (wrapped == EditorOrBuilder.unitCloneAction) return "克隆单位";
            if (wrapped == EditorOrBuilder.finishQueueAction) return "定点完成队列";
            if (wrapped == EditorOrBuilder.nukeAtAction) return "定点核爆";
            if (wrapped == EditorOrBuilder.freezeAIAction) {
                return text.replace("Freeze AI", "冻结AI");
            }
            if (wrapped == EditorOrBuilder.u) {
                EditorOrBuilder editor = EditorOrBuilder.getCurrentEditorOrBuilder();
                if (editor != null && editor.freezeAllAIs) return "解冻全部AI";
                return "冻结AI";
            }
            if (wrapped == EditorOrBuilder.changeAllianceAction) {
                if (text.startsWith("Ally:")) return "盟友：" + text.substring("Ally:".length()).trim();
                if ("Ally".equals(text)) return "盟友";
                return text;
            }
            if (wrapped == EditorOrBuilder.startRecordingAction) {
                GameEngine ge = GameEngine.getInstance();
                if (ge != null && ge.replayEngine != null && ge.replayEngine.isRecording()) return "停止录制";
                return "开始录制";
            }
            if (wrapped == EditorOrBuilder.s) {
                GameEngine ge = GameEngine.getInstance();
                if (ge != null && ge.replayEngine != null && ge.replayEngine.isReplaying()) return "停止回放";
                return "开始回放";
            }
            if (wrapped == EditorOrBuilder.t) return "隐藏界面";
            if (wrapped == EditorOrBuilder.v) {
                GameEngine ge = GameEngine.getInstance();
                return ge != null && ge.gameSpeed == 0.0f ? "暂停：开" : "暂停：关";
            }
            if (wrapped == EditorOrBuilder.w) {
                GameEngine ge = GameEngine.getInstance();
                return ge != null && ge.gameSpeed == 0.1f ? "慢动作：开" : "慢动作：关";
            }
            if (wrapped == EditorOrBuilder.x) {
                if (text.startsWith("Fast Forward: ")) return "快进：" + text.substring("Fast Forward: ".length());
                return "快进";
            }
            if (wrapped == EditorOrBuilder.z) {
                GameEngine ge = GameEngine.getInstance();
                return ge != null && ge.isDebugTempMode ? "调试：开" : "调试：关";
            }
            if (wrapped == EditorOrBuilder.A) {
                return com.corrodinggames.rts.game.ai.AIController.unitCountsUpdated ? "AI调试：开" : "AI调试：关";
            }
            if (wrapped == EditorOrBuilder.B) {
                GameEngine ge = GameEngine.getInstance();
                return ge != null && ge.isTriggerDebugMode ? "自动触发调试：开" : "自动触发调试：关";
            }
            if (wrapped == EditorOrBuilder.C) return "清除历史";
            if (wrapped instanceof TeamChangeAction) {
                if (text.startsWith("Team - ")) return "队伍 - " + text.substring("Team - ".length());
                if ("Selected player".equals(text)) return "已选玩家";
                if (text.contains("Set player")) {
                    return text.startsWith("<-") ? "<- 设置玩家" : "设置玩家 ->";
                }
                return text;
            }
            if (wrapped instanceof ChangeEditorTabAction) {
                if ("all".equals(text)) return "全部";
                if ("types".equals(text)) return "类型";
                if ("terrain".equals(text)) return "地形";
                if ("modded".equals(text)) return "模组";
                if ("search".equals(text)) return "搜索";
                if ("actions".equals(text)) return "动作";
                if ("<NULL>".equals(text)) return "无";
                return text;
            }
            if (wrapped instanceof ModFilterAction) {
                if ("All mods".equals(text)) return "所有模组";
                if ("Mod Filter".equals(text)) return "模组筛选";
                if ("NA".equals(text)) return "无";
                if (text.contains("Set mod")) {
                    return text.startsWith("<-") ? "<- 设置模组" : "设置模组 ->";
                }
                return text;
            }
            if (wrapped instanceof ChangeTypeFilterAction) {
                if ("All types".equals(text)) return "所有类型";
                if ("Type Filter".equals(text)) return "类型筛选";
                if ("NA".equals(text)) return "无";
                if ("land".equals(text)) return "陆地";
                if ("air".equals(text)) return "空中";
                if ("sea".equals(text)) return "海洋";
                if ("buildings".equals(text)) return "建筑";
                if ("bio".equals(text)) return "生物";
                if (text.contains("Set type")) {
                    return text.startsWith("<-") ? "<- 设置类型" : "设置类型 ->";
                }
                return text;
            }
            if (wrapped instanceof SetTerrainTypeAction) {
                EditorTerrainType terrain = ((SetTerrainTypeAction) wrapped).terrainType;
                if (terrain == EditorTerrainType.grass) return "设为草地";
                if (terrain == EditorTerrainType.sea) return "设为海洋";
                if (terrain == EditorTerrainType.sand) return "设为沙地";
                if (terrain == EditorTerrainType.dust) return "设为尘土";
                return text;
            }
        } catch (Throwable ignored) {
        }
        return rawText;
    }

    /** Chinese labels for the original sandbox search dialog. */
    public static String localizeDialogText(String text) {
        if ("Search units".equals(text)) return "搜索单位";
        if ("Search units by internal name or text title.".equals(text)) return "按内部名称或文本标题搜索单位。";
        if ("Search".equals(text)) return "搜索";
        if ("Cancel".equals(text)) return "取消";
        return text;
    }

    private static String classify(AbstractUnitAction wrapped, AbstractUnitAction action) {
        if (wrapped == EditorOrBuilder.reloadUnitsAction) return "reload";
        if (wrapped == EditorOrBuilder.reloadOnlyActiveUnitsAction) return "quick_reload";
        if (wrapped == EditorOrBuilder.y) return "search";
        if (wrapped instanceof AddCreditsAction) return "add_credits";
        if (wrapped == EditorOrBuilder.v) return "pause";
        if (wrapped == EditorOrBuilder.t) return "hide";
        if (wrapped instanceof TeamChangeAction) {
            TeamChangeAction a = (TeamChangeAction) wrapped;
            if (a.isInfoOnly) return "team_info";
            return a.isPrevious ? "team_prev" : "team_next";
        }
        if (wrapped instanceof ChangeEditorTabAction) {
            ChangeEditorTabAction a = (ChangeEditorTabAction) wrapped;
            if (a.isInfoOnly) return "tab_info";
            return a.isPrevious ? "tab_prev" : "tab_next";
        }
        if (wrapped instanceof ModFilterAction) {
            ModFilterAction a = (ModFilterAction) wrapped;
            if (a.isInfoOnly) return "mod_info";
            return a.isPrevious ? "mod_prev" : "mod_next";
        }
        if (wrapped instanceof ChangeTypeFilterAction) {
            ChangeTypeFilterAction a = (ChangeTypeFilterAction) wrapped;
            if (a.isInfoOnly) return "type_info";
            return a.isPrevious ? "type_prev" : "type_next";
        }
        if (wrapped instanceof SetTerrainTypeAction) {
            return "terrain_" + ((SetTerrainTypeAction) wrapped).terrainType.name();
        }
        if (wrapped == EditorOrBuilder.removeUnitsAction) return "remove_units";
        if (wrapped == EditorOrBuilder.unitCloneAction) return "clone_units";
        if (wrapped == EditorOrBuilder.killUnitsAction) return "kill_units";
        if (wrapped == EditorOrBuilder.nukeAtAction) return "nuke";
        if (wrapped == EditorOrBuilder.finishQueueAction) return "finish_queue";
        if (wrapped == EditorOrBuilder.freezeAIAction) return "freeze_ai";
        if (wrapped == EditorOrBuilder.u) return "freeze_all_ai";
        if (wrapped == EditorOrBuilder.w) return "slow";
        if (wrapped == EditorOrBuilder.x) return "fast_forward";
        if (wrapped == EditorOrBuilder.z) return "debug";
        if (wrapped == EditorOrBuilder.A) return "ai_debug";
        if (wrapped == EditorOrBuilder.B) return "trigger_debug";
        if (wrapped == EditorOrBuilder.C) return "clear_history";
        if (wrapped == EditorOrBuilder.changeAllianceAction) return "alliance";
        if (wrapped == EditorOrBuilder.startRecordingAction) return "record";
        if (wrapped == EditorOrBuilder.s) return "playback";
        if (EditorHooks.isAction(wrapped)) return "mod_action";
        if (action.getUnitType() != null) return "unit";
        return "other";
    }

    public static boolean perform(int index, String actionId) {
        GameEngine ge = GameEngine.getInstance();
        if (ge == null || ge.gameUI == null) return false;
        EditorOrBuilder editor = ensureHostEditor(ge);
        if (editor == null) return false;
        ArrayList raw = editor.getAvailableActions();
        if (raw == null || raw.isEmpty()) return false;
        AbstractUnitAction action = null;
        if (index >= 0 && index < raw.size()) {
            Object candidate = raw.get(index);
            if (candidate instanceof AbstractUnitAction) {
                AbstractUnitAction a = (AbstractUnitAction) candidate;
                if (actionId == null || actionId.equals(a.getActionIdString())) action = a;
            }
        }
        if (action == null && actionId != null) {
            for (Object candidate : raw) {
                if (candidate instanceof AbstractUnitAction) {
                    AbstractUnitAction a = (AbstractUnitAction) candidate;
                    if (actionId.equals(a.getActionIdString())) {
                        action = a;
                        break;
                    }
                }
            }
        }
        if (action == null) return false;
        AbstractUnitAction wrapped = EditorOrBuilder.unwrapEditorAction(action);
        if (wrapped == null) wrapped = action;
        try {
            if (!wrapped.isEnabled(editor)) return false;
            if (!wrapped.canAfford(editor, true)) return false;
        } catch (Throwable t) {
            return false;
        }
        ActionType type = action.getActionType();
        GameUI ui = ge.gameUI;
        try {
            if (action.onClicked(editor, false)) return true;
            if (type == ActionType.none || type == ActionType.popupQueue) {
                editor.cancelPendingUnitAction(action);
                editor.performUnitActionAt(action, false, null, null);
                return true;
            }
            if (type == ActionType.directToAction) {
                action.onDirectAction(editor);
                return true;
            }
            if (type == ActionType.targetGround) {
                ui.clearCurrentAction();
                ui.clearSelection();
                ui.selectUnit(editor);
                editor.G = EditorTab.actions;
                ui.currentAction = action;
                ui.isBuildingMode = false;
                ui.isQueuedBuild = false;
                return true;
            }
            if (type == ActionType.placeBuilding) {
                ui.clearCurrentAction();
                if (editor.G == EditorTab.actions || editor.G == EditorTab.terrain || editor.G == null) {
                    editor.G = EditorTab.all;
                }
                ui.clearSelection();
                ui.selectUnit(editor);
                ui.selectedBuilder = editor;
                ui.currentAction = action;
                ui.buildingRotation = 0.0f;
                ui.screenFlashRed = -99.0f;
                ui.screenFlashGreen = -99.0f;
                if (!ui.isBuildingMode) {
                    ui.buildingPlaceX = ge.halfVisibleWorldWidth * ge.zoom;
                    ui.buildingPlaceY = ge.halfVisibleWorldHeight * ge.zoom;
                }
                ui.isBuildingMode = true;
                if (ge.tileMap != null) ge.tileMap.noop();
                return true;
            }
            if (type == ActionType.infoOnly) return false;
            editor.cancelPendingUnitAction(action);
            editor.performUnitActionAt(action, false, null, null);
            return true;
        } catch (Throwable t) {
            GameEngine.log("RwxEditorSandboxBridge.perform failed for " + action.getActionIdString() + ": " + t);
            return false;
        }
    }
}
