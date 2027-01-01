package io.github.rwx.session;

import com.corrodinggames.rts.gameFramework.GameEngine;
import com.corrodinggames.rts.gameFramework.GameMode;
import com.corrodinggames.rts.gameFramework.local.Locale;
import com.corrodinggames.rts.gameFramework.statistics.AndroidMenu;
import com.corrodinggames.rts.gameFramework.steam.DisabledSteamEngine;
import io.github.rwx.mod.registry.ModFrontendBridge;

import java.io.IOException;

/* Core facade for legacy game callbacks while in-game menus are rendered by the game UI. */
public class GameMenuController {
    private static final boolean DEBUG_SLICK_MENU = "1".equals(System.getenv("RWX_DEBUG_SLICK_MENU"));
    private boolean finishing;
    private GameMenuCallbacks callbacks;

    public GameMenuController() {
        this(GameMenuCallbacks.SESSION_EVENTS);
    }

    public GameMenuController(GameMenuCallbacks callbacks) {
        setCallbacks(callbacks);
    }

    public void setCallbacks(GameMenuCallbacks callbacks) {
        this.callbacks = callbacks != null ? callbacks : GameMenuCallbacks.SESSION_EVENTS;
    }

    public void b() {
        GameEngine.log("GameMenuController finish");
        this.finishing = true;
    }

    public boolean c() {
        return this.finishing;
    }

    public boolean a(AndroidMenu menu) {
        if (menu != null) {
            menu.clear();
            GameEngine gameEngine = GameEngine.getInstance();
            menu.add(0, 12, 0, Locale.get("menus.ingame.save"));
            if (gameEngine.isGameStarted && !GameEngine.isIOSVersion) {
                menu.add(0, 18, 0, Locale.get("menus.ingame.exportMap"));
            }
            menu.add(0, 2, 0, Locale.get("menus.ingame.settings"));
            if (gameEngine.replayEngine != null && gameEngine.replayEngine.isReplaying()) {
                menu.add(0, 22, 0, Locale.get("menus.ingame.hideInterface"));
            }
            if (gameEngine.isNetworkConnected()) {
                menu.add(0, 13, 0, Locale.get("menus.ingame.chat"));
                menu.add(0, 14, 0, Locale.get("menus.ingame.players"));
                if (gameEngine.networkEngine.isServer && DisabledSteamEngine.getInstance().isSteamAvailable()) {
                    menu.add(0, 17, 0, Locale.get("menus.ingame.steam_reinvite"));
                }
                boolean defeated = gameEngine.playerTeam != null && gameEngine.playerTeam.isTeamWipedOut;
                if (!defeated && !gameEngine.hasWonGame) {
                    menu.add(0, 19, 0, Locale.get("menus.ingame.surrender"));
                }
                // 宿主隐藏：退出游戏/断开连接（id 10 disconnect/exitGame）不在可见菜单中列出。
            } else {
                if (gameEngine.missionEngine != null && gameEngine.missionEngine.introText != null) {
                    menu.add(0, 11, 0, Locale.get("menus.ingame.briefing"));
                }
                // 宿主隐藏：退出游戏（id 15 exitGame）不在可见菜单中列出。
            }
            for (io.github.rwx.mod.registry.ModMenuItem item : ModFrontendBridge.getInGameMenuItems()) {
                menu.add(0, item.getMenuId(), 0, item.getLabel());
            }
            if (gameEngine.settingsEngine.allowGameRecording) {
                if (!gameEngine.isGameRecording) {
                    menu.add(0, 9, 0, "开始录制");
                } else {
                    menu.add(0, 9, 0, "停止录制");
                }
            }
        }
        return true;
    }

    public void selectMenuOption(int i) {
        selectMenuOption(i, GameEngine.getInstance());
    }

    public void selectMenuOption(int i, GameEngine gameEngine) {
        if (DEBUG_SLICK_MENU) {
            GameEngine.log("RWX_DEBUG_SLICK_MENU GameMenuController.selectMenuOption id=" + i
                    + " engine=" + System.identityHashCode(gameEngine)
                    + " callbacks=" + this.callbacks.getClass().getName());
        }
        onSelectMenuOption(i, gameEngine);
    }

    public void onSelectMenuOption(int i) {
        onSelectMenuOption(i, GameEngine.getInstance());
    }

    public void onSelectMenuOption(int i, GameEngine gameEngine) {
        if (gameEngine == null) {
            GameEngine.log("GameMenuController ignored menu option without game engine: " + i);
            return;
        }
        if (ModFrontendBridge.handleInGameMenuSelection(i)) {
            return;
        }
        if (isHostBlockedExitOption(i)) {
            // 宿主禁用：退出游戏 / 返回标题页 / 返回房间类入口，即使被外部路径触发也不执行原版退出链路。
            GameEngine.log("GameMenuController blocked host-disabled exit/title option: " + i);
            return;
        }
        switch (i) {
            case 2:
                closeInGameMenu(gameEngine);
                this.callbacks.requestSettings();
                return;
            case 5:
                closeInGameMenu(gameEngine);
                gameEngine.stopGameThread();
                gameEngine.loadGame(true, GameMode.normal);
                gameEngine.startGameThread();
                return;
            case 9:
                gameEngine.isGameRecording = !gameEngine.isGameRecording;
                return;
            case 10:
                closeInGameMenu(gameEngine);
                this.callbacks.requestExit();
                return;
            case 11:
                if (gameEngine.missionEngine != null && gameEngine.missionEngine.introText != null) {
                    gameEngine.showMessageBox("作战指示", gameEngine.missionEngine.introText);
                }
                return;
            case 12:
                closeInGameMenu(gameEngine);
                if (DEBUG_SLICK_MENU) {
                    GameEngine.log("RWX_DEBUG_SLICK_MENU GameMenuController.requestSave engine="
                            + System.identityHashCode(gameEngine)
                            + " draggingAfterClose=" + (gameEngine.gameUI != null && gameEngine.gameUI.isDraggingSelection));
                }
                this.callbacks.requestSave();
                return;
            case 18:
                closeInGameMenu(gameEngine);
                this.callbacks.requestExportMap();
                return;
            case 13:
            case 16:
                closeInGameMenu(gameEngine);
                this.callbacks.requestChat(i == 16);
                return;
            case 14:
                closeInGameMenu(gameEngine);
                this.callbacks.requestPlayerList();
                return;
            case 15:
                closeInGameMenu(gameEngine);
                b();
                this.callbacks.requestExit();
                return;
            case 17:
                closeInGameMenu(gameEngine);
                DisabledSteamEngine.getInstance().showInviteDialog();
                return;
            case 19:
                closeInGameMenu(gameEngine);
                this.callbacks.requestSurrender();
                return;
            case 20:
                closeInGameMenu(gameEngine);
                b();
                this.callbacks.requestExit();
                return;
            case 21:
                closeInGameMenu(gameEngine);
                b();
                this.callbacks.requestReturnToBattleRoom();
                return;
            case 22:
                gameEngine.isMenuOpen = true;
                gameEngine.gameUI.isDraggingSelection = false;
                return;
            case 23:
                if (gameEngine.teamStats != null) {
                    gameEngine.teamStats.nextSort();
                }
                return;
            default:
                GameEngine.log("GameMenuController ignored menu option: " + i);
        }
    }

    private static void closeInGameMenu(GameEngine gameEngine) {
        if (gameEngine != null && gameEngine.gameUI != null) {
            gameEngine.gameUI.isDraggingSelection = false;
        }
    }

    /**
     * 宿主禁用的退出/返场入口 id：
     * - 5  主菜单 loadGame(true, GameMode.normal)（退出对局回标题页）；
     * - 10 断开连接 / 退出游戏（disconnect / exitGame）；
     * - 15 退出游戏（exitGame，单人）；
     * - 20 退出游戏（exitGame 另一分支）；
     * - 21 返回战斗房间（returnToBattleRoom）。
     * 仅拦截游戏内菜单的这些选项；不影响宿主页面自身的返回/退出与正常销毁流程。
     */
    private static boolean isHostBlockedExitOption(int id) {
        return id == 5 || id == 10 || id == 15 || id == 20 || id == 21;
    }

    public void d(String str) {
        GameEngine gameEngine = GameEngine.getInstance();
        gameEngine.stopGameThread();
        try {
            gameEngine.gameSaver.saveGame(str, false);
        } catch (IOException e) {
            throw new RuntimeException(e);
        } finally {
            gameEngine.startGameThread();
        }
    }

    public void l() {
        GameEngine.log("Rate-game action requested; platform store UI is not available in core");
    }

    public void m() {
        this.callbacks.requestExit();
    }
}
