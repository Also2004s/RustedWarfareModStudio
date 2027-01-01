package io.github.rwx.session;

import com.corrodinggames.rts.game.PlayerTeam;
import com.corrodinggames.rts.gameFramework.GameEngine;

class TeamBalanceStats {
    String statName;
    int minValue = 0;
    int maxValue = 0;
    PlayerTeam minTeam = null;
    PlayerTeam maxTeam = null;
    int minTeamCount;
    int maxTeamCount;

    TeamBalanceStats(String str) {
        this.statName = str;
    }

    public void addValue(PlayerTeam playerTeam, int i) {
        if (i < this.minValue || this.minTeam == null) {
            this.minValue = i;
            this.minTeam = playerTeam;
            this.minTeamCount = 1;
        } else if (i == this.minValue) {
            this.minTeamCount++;
        }
        if (i > this.maxValue || this.maxTeam == null) {
            this.maxValue = i;
            this.maxTeam = playerTeam;
            this.maxTeamCount = 1;
        } else if (i == this.maxValue) {
            this.maxTeamCount++;
        }
    }

    public boolean checkForImbalance() {
        GameEngine gameEngine = GameEngine.getInstance();
        if (this.minValue == this.maxValue) {
            return false;
        }
        if (this.minTeam == null && this.maxTeam == null) {
            return false;
        }
        if (this.maxTeamCount == 1) {
            gameEngine.gameUI.messageManager.addMessage((String) null, "警告：地图不平衡 - 玩家 " + (this.maxTeam.teamId + 1) + "（队伍 " + this.maxTeam.getTeamSlotLabel() + "）：" + this.statName + " 为 " + this.maxValue + "，另一队为 " + this.minValue);
            return true;
        }
        gameEngine.gameUI.messageManager.addMessage((String) null, "警告：地图不平衡 - 共 " + this.maxTeamCount + " 名玩家（含玩家 " + (this.maxTeam.teamId + 1) + "，队伍 " + (this.maxTeam.teamColorId + 1) + "）：" + this.statName + " 为 " + this.maxValue + "，另一队为 " + this.minValue);
        return true;
    }
}
