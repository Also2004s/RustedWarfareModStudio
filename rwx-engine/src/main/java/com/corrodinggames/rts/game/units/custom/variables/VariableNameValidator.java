package com.corrodinggames.rts.game.units.custom.variables;

import com.corrodinggames.rts.game.units.custom.ConfigParseException;

/* JADX INFO: renamed from: com.corrodinggames.rts.game.units.custom.f.e */
/* JADX INFO: loaded from: game-lib.jar:com/corrodinggames/rts/game/units/custom/f/e.class */
public class VariableNameValidator {
    /* JADX INFO: renamed from: a */
    public static void validateName(String str) throws ConfigParseException {
        if (str.length() == 0) {
            throw new ConfigParseException("名称不能为空");
        }
        if (str.contains(" ") || str.contains("}") || str.contains("$") || str.contains(".") || str.contains("{") || str.contains("-") || str.contains("+") || str.contains(":") || str.contains("(")) {
            throw new ConfigParseException("名称中包含非法字符");
        }
        if (Character.isDigit(str.charAt(0))) {
            throw new ConfigParseException("名称不能以数字开头");
        }
    }
}
