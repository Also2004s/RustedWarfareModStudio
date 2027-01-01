package com.corrodinggames.rts.game.units.custom.logicBooleans;

import com.corrodinggames.rts.game.units.BaseUnit;
import com.corrodinggames.rts.game.units.OrderableUnit;
import com.corrodinggames.rts.game.units.custom.CustomUnitConfig;
import com.corrodinggames.rts.gameFramework.GameEngine;
import com.corrodinggames.rts.gameFramework.Utility;
import com.corrodinggames.rts.gameFramework.utility.FastArrayList;
import com.corrodinggames.rts.gameFramework.utility.StringUtils;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/* JADX INFO: loaded from: game-lib.jar:com/corrodinggames/rts/game/units/custom/logicBooleans/LogicBooleanLoader.class */
public class LogicBooleanLoader {
    public static final boolean TRACE = false;

    static Pattern patternSingleQuote = Pattern.compile("'(.*)'");

    static Pattern patternDoubleQuote = Pattern.compile("\"(.*)\"");

    static Pattern patternInteger = Pattern.compile("(-?\\d*)");

    static Pattern patternFloat = Pattern.compile("(-?\\d*\\.\\d*)");
    static final LogicBooleanContext defaultContextReader = new DefaultContextReader();
    static final LogicBooleanContext voidContextReader = new VoidContextReader(null);
    static final LogicBooleanContext voidNumberContextReader = new VoidContextReader("Number");
    static final LogicBooleanContext voidBoolContextReader = new VoidContextReader("Bool");
    static final LogicBooleanContext voidArrayContextReader = new VoidContextReader("Array element");
    static final LogicBooleanContext numberArrayContextReader = new ArrayContextReader(LogicBoolean.ReturnType.numberArray);
    static final LogicBooleanContext boolArrayContextReader = new ArrayContextReader(LogicBoolean.ReturnType.boolArray);
    static final LogicBooleanContext unitArrayContextReader = new ArrayContextReader(LogicBoolean.ReturnType.unitArray);

    /* JADX INFO: loaded from: game-lib.jar:com/corrodinggames/rts/game/units/custom/logicBooleans/LogicBooleanLoader$DefaultContextReader.class */
    public static final class DefaultContextReader extends LogicBooleanContextWithDefault {
    }

    /* JADX INFO: loaded from: game-lib.jar:com/corrodinggames/rts/game/units/custom/logicBooleans/LogicBooleanLoader$LogicBooleanContext.class */
    public interface LogicBooleanContext {
        LogicBoolean parseNextElementInChain(String str, CustomUnitConfig customUnitConfig, String str2, boolean z, String str3, String str4, LogicBoolean logicBoolean);
    }

    public static LogicBoolean parseBooleanBlock(CustomUnitConfig customUnitConfig, String str, boolean z) {
        String str2;
        int iB;
        ArrayList<String> arrayListA;
        int iA = StringUtils.getParenDepth(str);
        if (iA != 0) {
            if (iA > 0) {
                throw new RuntimeException("括号不匹配：“" + str + "”中有未闭合的“(”。");
            }
            if (iA < 0) {
                throw new RuntimeException("括号不匹配：“" + str + "”中“)”过多。");
            }
        }
        String strBreakOuterLayerBrackets = breakOuterLayerBrackets(str.trim());
        if (strBreakOuterLayerBrackets.length() > 1 && strBreakOuterLayerBrackets.charAt(0) == '-') {
            boolean z2 = false;
            for (int i = 1; i < strBreakOuterLayerBrackets.length(); i++) {
                char cCharAt = strBreakOuterLayerBrackets.charAt(i);
                if (cCharAt != ' ') {
                    z2 = !Character.isDigit(cCharAt);
                }
            }
            if (z2) {
                strBreakOuterLayerBrackets = "0" + strBreakOuterLayerBrackets;
            }
        }
        String lowerCase = strBreakOuterLayerBrackets.toLowerCase(Locale.ROOT);
        String[] strArr = {"==", "!=", "<=", ">=", "<", ">"};
        String[] strArr2 = {"or", "and", "==", "!=", "<=", ">=", "<", ">", "%", "-", "+", "*", "/", "="};
        for (String s : strArr2) {
            String str3 = s;
            if (Utility.containsSubstring(lowerCase, str3)) {
                boolean z3 = false;
                boolean z4 = false;
                if (str3.equals("and") || str3.equals("or")) {
                    z3 = true;
                    z4 = true;
                }
                if (str3.equals("<>")) {
                    int iA2 = StringUtils.indexOfAny(strBreakOuterLayerBrackets, 0, strArr);
                    arrayListA = new ArrayList<>();
                    arrayListA.add(strBreakOuterLayerBrackets.substring(0, iA2));
                    int length2 = iA2 + 2;
                    if (length2 > strBreakOuterLayerBrackets.length() - 1) {
                        length2 = strBreakOuterLayerBrackets.length() - 1;
                    }
                    String strSubstring = strBreakOuterLayerBrackets.substring(iA2, length2);
                    if (!strSubstring.endsWith("=")) {
                        strSubstring = strSubstring.substring(0, 1);
                    }
                    arrayListA.add(strBreakOuterLayerBrackets.substring(iA2 + strSubstring.length()));
                    str3 = strSubstring;
                } else if (z4) {
                    arrayListA = StringUtils.splitOutsideParens(strBreakOuterLayerBrackets, str3, z3, true);
                } else {
                    arrayListA = StringUtils.splitOutsideParens(strBreakOuterLayerBrackets, str3, z3, false);
                }
                if (arrayListA.size() == 1) {
                    continue;
                } else {
                    if (str3.equals("=")) {
                        throw new RuntimeException("意外的赋值运算符“=”，比较请使用“==”");
                    }
                    if (!arrayListA.get(0).equals(VariableScope.nullOrMissingString) || arrayListA.size() != 2 || (!str3.equals("+") && !str3.equals("-"))) {
                        ArrayList<LogicBoolean> arrayList = new ArrayList();
                        LogicBoolean.JoinerBoolean newJoiner = LogicBoolean.JoinerBoolean.getNewJoiner(str3);
                        boolean zRequireBooleanChildren = newJoiner.requireBooleanChildren();
                        if (zRequireBooleanChildren && ((newJoiner instanceof CompareJoinerBoolean.CompareNotEqualBoolean) || (newJoiner instanceof CompareJoinerBoolean.CompareEqualBoolean))) {
                            GameEngine.log(newJoiner.type() + " 被设置为要求布尔值。已触发变通方案。requireBooleanChildren:" + newJoiner.requireBooleanChildren());
                            zRequireBooleanChildren = false;
                        }
                        int i3 = -1;
                        if (str3.equals("+") || str3.equals("-")) {
                            boolean z5 = false;
                            Iterator<String> it = arrayListA.iterator();
                            while (true) {
                                if (!it.hasNext()) {
                                    break;
                                }
                                if (isEmptyIgnoringPlusMinus((String) it.next())) {
                                    z5 = true;
                                    break;
                                }
                            }
                            if (z5) {
                                ArrayList<String> arrayList2 = new ArrayList();
                                String str4 = VariableScope.nullOrMissingString;
                                for (String str5 : arrayListA) {
                                    if (isEmptyIgnoringPlusMinus(str5)) {
                                        str4 = str4 + str5 + str3;
                                    } else {
                                        if (!str4.equals(VariableScope.nullOrMissingString)) {
                                            str5 = str4 + str5;
                                            str4 = VariableScope.nullOrMissingString;
                                        }
                                        arrayList2.add(str5);
                                    }
                                }
                                if (!str4.equals(VariableScope.nullOrMissingString)) {
                                    throw new RuntimeException("使用以下内容时出现意外的末尾空元素：" + str3);
                                }
                                arrayListA = arrayList2;
                            }
                        }
                        if (arrayListA.size() != 1) {
                            for (String str6 : arrayListA) {
                                i3++;
                                if (str6.equals(VariableScope.nullOrMissingString)) {
                                    if (i3 == 0) {
                                        throw new RuntimeException("之前出现意外的空元素：" + str3);
                                    }
                                    throw new RuntimeException("之后出现意外的空元素：" + str3);
                                }
                                try {
                                    LogicBoolean booleanBlock = parseBooleanBlock(customUnitConfig, str6, zRequireBooleanChildren);
                                    if (booleanBlock == null) {
                                        throw new RuntimeException("置空于：“" + strBreakOuterLayerBrackets + "'");
                                    }
                                    arrayList.add(booleanBlock);
                                } catch (BooleanParseException e) {
                                    throw e;
                                }
                            }
                            newJoiner.children = arrayList.toArray(new LogicBoolean[0]);
                            return newJoiner.validateAndOptimize(str3, VariableScope.nullOrMissingString, strBreakOuterLayerBrackets, null, z);
                        }
                    }
                }
            }
        }
        if (lowerCase.startsWith("not ")) {
            String strSubstring2 = strBreakOuterLayerBrackets.substring("not ".length());
            return new LogicBoolean.NotBoolean(parseBooleanBlock(customUnitConfig, strSubstring2, true)).validateAndOptimize("not", VariableScope.nullOrMissingString, strSubstring2, null, z);
        }
        if (strBreakOuterLayerBrackets.length() > 0) {
            String strTrim = strBreakOuterLayerBrackets;
            if (strTrim.startsWith("+")) {
                strTrim = strTrim.substring(1).trim();
            }
            String strC = StringUtils.stripLeadingSigns(strTrim);
            if (Utility.isNumeric(strC)) {
                if (z) {
                    throw new RuntimeException("此处应为布尔值，不是数字：" + strC);
                }
                return LogicBoolean.StaticValueBoolean.getStaticNumber(strC);
            }
            String strSplit = Utility.stripQuotes(strBreakOuterLayerBrackets);
            if (strSplit != null) {
                if (z) {
                    throw new RuntimeException("此处应为布尔值，不是字符串：" + strBreakOuterLayerBrackets);
                }
                return new LogicString.StaticString(strSplit);
            }
        }
        boolean z6 = false;
        boolean z7 = false;
        if (strBreakOuterLayerBrackets.startsWith("self.")) {
            strBreakOuterLayerBrackets = strBreakOuterLayerBrackets.substring("self.".length());
            z6 = true;
        }
        String[] strArrB = StringUtils.splitOutsideBracketsToArray(strBreakOuterLayerBrackets, ".", false);
        FastArrayList fastArrayList = new FastArrayList();
        LogicBoolean logicBoolean = null;
        String str7 = null;
        LogicBooleanContext logicBooleanContextCreateContext = defaultContextReader;
        String strSubstring3 = null;
        int i4 = 0;
        while (i4 < strArrB.length) {
            if (strSubstring3 != null) {
                str2 = strSubstring3;
                strSubstring3 = null;
            } else {
                str2 = strArrB[i4];
            }
            if (Utility.containsChar(str2, '[') && (iB = StringUtils.indexOfOutsideBrackets(str2, "[", 0)) != -1) {
                if (iB == 0) {
                    int iB2 = StringUtils.indexOfOutsideBrackets(str2, "]", 0);
                    if (iB2 == -1 || iB >= iB2) {
                        throw new RuntimeException("方括号使用意外：“" + str2 + "'");
                    }
                    if (iB2 < str2.length() - 1 && iB2 > 0) {
                        String strSubstring4 = str2.substring(iB, iB2 + 1);
                        strSubstring3 = str2.substring(iB2 + 1);
                        i4--;
                        str2 = strSubstring4;
                    }
                    if (iB != 0 || iB2 != str2.length() - 1 || str2.length() < 2) {
                        throw new RuntimeException("方括号读取错误：“" + str2 + "'");
                    }
                    str2 = "get(" + str2.substring(1, str2.length() - 1) + ")";
                } else {
                    String strSubstring5 = str2.substring(0, iB);
                    strSubstring3 = str2.substring(iB);
                    i4--;
                    str2 = strSubstring5;
                }
            }
            if (str2.equalsIgnoreCase("self")) {
                if (z7) {
                    throw new RuntimeException("全局字段不存在：“" + str2 + "”全局变量");
                }
                if (strArrB.length == 1) {
                    return UnitReference.selfUnitReference;
                }
                z6 = true;
            } else if (i4 == 0 && str2.equalsIgnoreCase("game")) {
                z7 = true;
            } else {
                boolean z8 = i4 == strArrB.length - 1;
                String str8 = null;
                if (z6) {
                    str8 = "self.";
                }
                if (z7) {
                    str8 = "game.";
                }
                boolean z9 = z;
                if (!z8) {
                    z9 = false;
                }
                if (logicBoolean != null) {
                    logicBooleanContextCreateContext = logicBoolean.createContext();
                }
                LogicBoolean nextElementInChain = logicBooleanContextCreateContext.parseNextElementInChain(str8, customUnitConfig, str2, z9, strBreakOuterLayerBrackets, str7, logicBoolean);
                if (nextElementInChain == null) {
                    throw new RuntimeException("函数或字段为空：“" + str2 + "'");
                }
                logicBoolean = nextElementInChain;
                str7 = str2;
                z6 = true;
                fastArrayList.add(nextElementInChain);
            }
            i4++;
        }
        if (fastArrayList.size() == 0) {
            throw new RuntimeException("未知函数：“" + strBreakOuterLayerBrackets + "'");
        }
        LogicBoolean logicBoolean2 = null;
        for (int i5 = fastArrayList.size - 1; i5 >= 0; i5--) {
            LogicBoolean child = (LogicBoolean) fastArrayList.get(i5);
            if (logicBoolean2 != null) {
                child = child.setChild(logicBoolean2);
            }
            logicBoolean2 = child;
        }
        LogicBoolean.ReturnType returnType = logicBoolean2.getReturnType();
        if (returnType == LogicBoolean.ReturnType.voidReturn) {
            logicBoolean2.throwVoidReturnError(strBreakOuterLayerBrackets);
            throw new RuntimeException("throwVoidReturnError");
        }
        if (z && returnType != LogicBoolean.ReturnType.bool) {
            throw new BooleanParseException("函数：“" + strBreakOuterLayerBrackets + "”应返回布尔值，但实际返回类型为：" + returnType);
        }
        return logicBoolean2;
    }

    public static boolean isEmptyIgnoringPlusMinus(String str) {
        for (int i = 0; i < str.length(); i++) {
            char cCharAt = str.charAt(i);
            if (cCharAt != '-' && cCharAt != '+' && cCharAt != ' ') {
                return false;
            }
        }
        return true;
    }

    public static LogicBoolean parseNumberBlock(CustomUnitConfig customUnitConfig, String str) {
        LogicBoolean booleanBlock = parseBooleanBlock(customUnitConfig, str, false);
        if (booleanBlock != null && booleanBlock.getReturnType() != LogicBoolean.ReturnType.number) {
            throw new RuntimeException("应为数值：“" + str + "”得到了一个" + booleanBlock.getReturnType() + "类型");
        }
        return booleanBlock;
    }

    public static void setArgumentsWithMapping(ParameterMapping parameterMapping, Object obj, String str, CustomUnitConfig customUnitConfig, String str2) {
        String strSubstring;
        String strSubstring2;
        if (str2 == null) {
            str2 = obj.getClass().getSimpleName();
        }
        ArrayList<String> arrayList = new ArrayList();
        if (str != null && !VariableScope.nullOrMissingString.equals(str)) {
            int i = 0;
            boolean z = false;
            for (String str3 : StringUtils.splitOutsideBrackets(str, ",", false)) {
                int iA = StringUtils.indexOfOutsideParens(str3, "=");
                if (iA > 0) {
                    strSubstring = str3.substring(0, iA);
                    strSubstring2 = str3.substring(iA + 1);
                    z = true;
                } else {
                    if (z) {
                        throw new BooleanParseException(str2 + "（）：语法错误：关键字参数后不能再使用非关键字参数");
                    }
                    if (parameterMapping.numberOfPositionalParameters == 0) {
                        throw new BooleanParseException(str2 + "（）：函数不接受任何非关键字参数。");
                    }
                    if (parameterMapping.numberOfPositionalParameters <= i) {
                        throw new BooleanParseException(str2 + "（）：非关键字参数过多，仅" + parameterMapping.numberOfPositionalParameters + "已接受。");
                    }
                    strSubstring = null;
                    Iterator<String> it = parameterMapping.parameters.keySet().iterator();
                    while (true) {
                        if (!it.hasNext()) {
                            break;
                        }
                        String str4 = it.next();
                        if (((ParameterMapping.FieldOrMethod) parameterMapping.parameters.get(str4)).positionalOffset == i) {
                            strSubstring = str4;
                            break;
                        }
                    }
                    if (strSubstring == null) {
                        throw new BooleanParseException("找不到非关键字参数索引：" + i);
                    }
                    strSubstring2 = str3;
                }
                String str5 = strSubstring;
                String lowerCase = strSubstring.trim().toLowerCase(Locale.ROOT);
                if (arrayList.contains(lowerCase)) {
                    throw new BooleanParseException("语法错误：参数“" + str5 + "”已被重复列出");
                }
                arrayList.add(lowerCase);
                try {
                    setArgumentWithMapping(parameterMapping, obj, lowerCase, strSubstring2, customUnitConfig);
                    i++;
                } catch (BooleanParseException e) {
                    throw e;
                }
            }
        }
        for (String str6 : parameterMapping.parameters.keySet()) {
            if (((ParameterMapping.FieldOrMethod) parameterMapping.parameters.get(str6)).required && !arrayList.contains(str6)) {
                throw new BooleanParseException(str2 + "（）：语法错误：缺少必填参数：“" + str6 + "'");
            }
        }
    }

    public static String fixArguments(String str) {
        String strTrim = str.trim();
        if (strTrim.equals(VariableScope.nullOrMissingString)) {
            return VariableScope.nullOrMissingString;
        }
        if (strTrim.startsWith("(") && strTrim.endsWith(")")) {
            return strTrim.substring(1, strTrim.length() - 1).trim();
        }
        throw new RuntimeException("解析函数参数失败：“" + strTrim + "'");
    }

    public static Matcher match(Pattern pattern, String str) {
        Matcher matcher = pattern.matcher(str);
        if (matcher.matches()) {
            return matcher;
        }
        return null;
    }

    public static Object getArgumentTextWithMapping(ParameterMapping.FieldOrMethod fieldOrMethod, Object obj) {
        if (fieldOrMethod != null && fieldOrMethod.field != null) {
            try {
                Object obj2 = fieldOrMethod.field.get(obj);
                if (obj2 == null) {
                    return null;
                }
                return obj2;
            } catch (IllegalAccessException e) {
                e.printStackTrace();
                return "<error>";
            } catch (IllegalArgumentException e2) {
                e2.printStackTrace();
                return "<error>";
            }
        }
        if (fieldOrMethod != null && fieldOrMethod.method != null) {
            GameEngine.log("getArgumentTextWithMapping：方法不支持");
            return "<method>";
        }
        GameEngine.log("getArgumentTextWithMapping：找不到方法或字段");
        return "<error>";
    }

    /* JADX INFO: loaded from: game-lib.jar:com/corrodinggames/rts/game/units/custom/logicBooleans/LogicBooleanLoader$ParameterMapping.class */
    public static class ParameterMapping {
        public HashMap<String, ParameterMapping.FieldOrMethod> parameters = new HashMap<>();
        int numberOfPositionalParameters = 0;
        public Class type;
        public String allParametersString;

        public ParameterMapping(Class cls) {
            this.type = cls;
            ArrayList<Field> arrayList = new ArrayList<>();
            LogicBooleanLoader.getAllFieldsInherited(arrayList, cls);
            this.allParametersString = VariableScope.nullOrMissingString;
            for (Field field : arrayList) {
                if (field.isAnnotationPresent(LogicBoolean.Parameter.class)) {
                    addParameter(field.getName().toLowerCase(Locale.ROOT), new FieldOrMethod(field), field.getAnnotation(LogicBoolean.Parameter.class));
                }
            }
            for (Method method : cls.getMethods()) {
                if (method.isAnnotationPresent(LogicBoolean.Parameter.class)) {
                    addParameter(method.getName().toLowerCase(Locale.ROOT), new FieldOrMethod(method), method.getAnnotation(LogicBoolean.Parameter.class));
                }
            }
        }

        /* JADX INFO: loaded from: game-lib.jar:com/corrodinggames/rts/game/units/custom/logicBooleans/LogicBooleanLoader$ParameterMapping$FieldOrMethod.class */
        public static class FieldOrMethod {
            Field field;
            Method method;
            Class type;
            LogicBoolean.ReturnType returnType;
            int positionalOffset = -1;
            boolean required;

            public FieldOrMethod(Field field) {
                this.field = field;
                this.type = field.getType();
            }

            public FieldOrMethod(Method method) {
                this.method = method;
                this.type = method.getParameterTypes()[0];
            }
        }

        public void addParameter(String str, FieldOrMethod fieldOrMethod, LogicBoolean.Parameter parameter) {
            if (parameter.type() != LogicBoolean.ReturnType.undefined) {
                fieldOrMethod.returnType = parameter.type();
            }
            if (parameter.positional() != -1) {
                fieldOrMethod.positionalOffset = parameter.positional();
                this.numberOfPositionalParameters++;
            }
            if (parameter.required()) {
                fieldOrMethod.required = true;
            }
            if (parameter.key() != null && !parameter.key().equals(VariableScope.nullOrMissingString)) {
                str = parameter.key();
            }
            this.parameters.put(str, fieldOrMethod);
            if (!this.allParametersString.equals(VariableScope.nullOrMissingString)) {
                this.allParametersString += ", ";
            }
            this.allParametersString += str;
        }
    }

    public static void setArgumentWithMapping(ParameterMapping parameterMapping, Object obj, String str, String str2, CustomUnitConfig customUnitConfig) {
        ParameterMapping.FieldOrMethod fieldOrMethod = (ParameterMapping.FieldOrMethod) parameterMapping.parameters.get(str);
        if (fieldOrMethod != null && fieldOrMethod.field != null) {
            Object objConvertParameterData = convertParameterData(str2, fieldOrMethod.type, customUnitConfig, fieldOrMethod.returnType, str);
            if (objConvertParameterData == null && fieldOrMethod.required) {
                throw new BooleanParseException("语法错误：无法设置必填参数：“" + str + "”置空");
            }
            try {
                fieldOrMethod.field.set(obj, objConvertParameterData);
                return;
            } catch (IllegalAccessException e) {
                throw new BooleanParseException("设置参数出错：“" + str + "”于" + obj.getClass().getSimpleName(), e);
            } catch (IllegalArgumentException e2) {
                e2.printStackTrace();
                String message = e2.getMessage();
                if (message == null) {
                    throw new BooleanParseException("参数错误：“" + str + "”于" + obj.getClass().getSimpleName(), e2);
                }
                throw new BooleanParseException("参数错误：'" + str + "'：" + message.replace("com.corrodinggames.rts.game.units.custom.logicBooleans.", VariableScope.nullOrMissingString).replace("java.lang.", VariableScope.nullOrMissingString));
            }
        }
        if (fieldOrMethod != null && fieldOrMethod.method != null) {
            try {
                fieldOrMethod.method.invoke(obj, convertParameterData(str2, fieldOrMethod.type, customUnitConfig, fieldOrMethod.returnType, str));
                return;
            } catch (IllegalAccessException e3) {
                throw new BooleanParseException("设置参数出错：“" + str + "”于" + obj.getClass().getSimpleName(), e3);
            } catch (IllegalArgumentException e4) {
                e4.printStackTrace();
                String message2 = e4.getMessage();
                if (message2 == null) {
                    throw new BooleanParseException("参数错误：“" + str + "”于" + obj.getClass().getSimpleName(), e4);
                }
                throw new BooleanParseException("设置参数出错：'" + str + "'：" + message2.replace("com.corrodinggames.rts.game.units.custom.logicBooleans.", VariableScope.nullOrMissingString).replace("java.lang.", VariableScope.nullOrMissingString));
            } catch (InvocationTargetException e5) {
                Throwable cause = e5.getCause();
                String str3 = VariableScope.nullOrMissingString;
                if (cause != null) {
                    str3 = " - " + cause.getMessage();
                }
                throw new BooleanParseException("设置参数出错：“" + str + "”于" + obj.getClass().getSimpleName() + str3, e5);
            }
        }
        throw new BooleanParseException("缺少参数：“" + str + "”于" + obj.getClass().getSimpleName() + "（可选参数：" + parameterMapping.allParametersString + ")");
    }

    public static List getAllFieldsInherited(List list, Class cls) {
        list.addAll(Arrays.asList(cls.getFields()));
        return list;
    }

    public static Object convertParameterData(String str, Class cls, CustomUnitConfig customUnitConfig, LogicBoolean.ReturnType returnType, String str2) {
        LogicBoolean.ReturnType returnType2;
        if (str == null) {
            return null;
        }
        String strTrim = str.trim();
        if (strTrim.length() == 0 || strTrim.equals("null")) {
            return null;
        }
        if (cls == LogicBoolean.class) {
            LogicBoolean booleanBlock = parseBooleanBlock(customUnitConfig, strTrim, false);
            if (booleanBlock != null && returnType != null && returnType != (returnType2 = booleanBlock.getReturnType())) {
                throw new BooleanParseException("类型错误：应为类型 '" + returnType + "'，但动态参数 '" + str2 + "' 实际为类型：'" + returnType2 + "'（解析：" + strTrim + "）");
            }
            return booleanBlock;
        }
        if (Utility.isValidNumber(strTrim)) {
            if (!Utility.containsSubstring(strTrim, ".")) {
                if (cls == String.class) {
                    return strTrim;
                }
                return Integer.valueOf(Integer.parseInt(strTrim));
            }
            if (cls == String.class) {
                return strTrim;
            }
            return Float.valueOf(Float.parseFloat(strTrim));
        }
        String lowerCase = strTrim.toLowerCase(Locale.ENGLISH);
        if ("false".equals(lowerCase)) {
            return Boolean.FALSE;
        }
        if ("true".equals(lowerCase)) {
            return Boolean.TRUE;
        }
        Matcher matcherMatch = match(patternSingleQuote, strTrim);
        if (matcherMatch != null) {
            return Utility.removeEscapeCharacters(matcherMatch.group(1));
        }
        Matcher matcherMatch2 = match(patternDoubleQuote, strTrim);
        if (matcherMatch2 != null) {
            return Utility.removeEscapeCharacters(matcherMatch2.group(1));
        }
        Matcher matcherMatch3 = match(patternInteger, strTrim);
        if (matcherMatch3 != null) {
            if (cls == String.class) {
                return matcherMatch3.group(1);
            }
            return Integer.valueOf(Integer.parseInt(matcherMatch3.group(1)));
        }
        Matcher matcherMatch4 = match(patternFloat, strTrim);
        if (matcherMatch4 != null) {
            if (cls == String.class) {
                return matcherMatch4.group(1);
            }
            return Float.valueOf(Float.parseFloat(matcherMatch4.group(1)));
        }
        String str3 = "null";
        if (cls != null) {
            str3 = "data of " + cls.getSimpleName();
            if (cls == String.class) {
                str3 = "string";
            }
            if (cls == Float.TYPE) {
                str3 = "number";
            }
            if (cls == Integer.TYPE) {
                str3 = "integer";
            }
            if (cls == Boolean.TYPE) {
                str3 = "boolean";
            }
        }
        String str4 = "读取参数 '" + str2 + "' 失败：期望非动态的 " + str3 + "，实际得到：" + strTrim + VariableScope.nullOrMissingString;
        if (cls == String.class) {
            str4 = str4 + "（应为带引号的字符串）";
        }
        throw new BooleanParseException(str4);
    }

    public static String breakOuterLayerBrackets(String str) {
        if (str.startsWith("(") && str.endsWith(")")) {
            int iA = StringUtils.findMatchingParen(str, 0);
            if (iA == -1) {
                throw new RuntimeException("括号不匹配：起始的“(”位于“" + str + "”未闭合。");
            }
            if (iA == str.length() - 1) {
                str = breakOuterLayerBrackets(str.substring(1, str.length() - 1).trim());
            }
        }
        return str;
    }

    /* JADX INFO: loaded from: game-lib.jar:com/corrodinggames/rts/game/units/custom/logicBooleans/LogicBooleanLoader$LogicBooleanScopeOnly.class */
    public abstract static class LogicBooleanScopeOnly extends LogicBoolean implements LogicBooleanContext {
        @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
        public LogicBooleanContext createContext() {
            return this;
        }

        @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
        public LogicBoolean setChild(LogicBoolean logicBoolean) {
            return logicBoolean;
        }

        @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
        public boolean read(OrderableUnit orderableUnit) {
            return false;
        }

        @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
        public LogicBoolean.ReturnType getReturnType() {
            return LogicBoolean.ReturnType.voidReturn;
        }

        @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
        public String getMatchFailReasonForPlayer(OrderableUnit orderableUnit) {
            return "<scope>";
        }
    }

    /* JADX INFO: loaded from: game-lib.jar:com/corrodinggames/rts/game/units/custom/logicBooleans/LogicBooleanLoader$LogicBooleanContextWithDefault.class */
    public abstract static class LogicBooleanContextWithDefault implements LogicBooleanContext {
        @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBooleanLoader.LogicBooleanContext
        public LogicBoolean parseNextElementInChain(String str, CustomUnitConfig customUnitConfig, String str2, boolean z, String str3, String str4, LogicBoolean logicBoolean) {
            return defaultParseNextElementInChain(this, str, customUnitConfig, str2, z, str3, str4, logicBoolean, LogicBoolean.booleans);
        }

        public static LogicBoolean defaultParseNextElementInChain(LogicBooleanContext logicBooleanContext, String str, CustomUnitConfig customUnitConfig, String str2, boolean z, String str3, String str4, LogicBoolean logicBoolean, HashMap<String, LogicBoolean> map) {
            String lowerCase;
            String strSubstring;
            UnitReference singleUnitReferenceElement = UnitReference.parseSingleUnitReferenceElement(customUnitConfig, str2);
            if (singleUnitReferenceElement != null) {
                return singleUnitReferenceElement;
            }
            int iIndexOf = str2.indexOf("(");
            if (iIndexOf == -1) {
                lowerCase = str2.toLowerCase(Locale.ROOT);
                strSubstring = VariableScope.nullOrMissingString;
            } else {
                lowerCase = str2.substring(0, iIndexOf).trim().toLowerCase(Locale.ROOT);
                strSubstring = str2.substring(iIndexOf);
            }
            if (str != null) {
                lowerCase = str + lowerCase;
            }
            LogicBoolean logicBoolean2 = map.get(lowerCase);
            if (logicBoolean2 != null) {
                String strFixArguments = LogicBooleanLoader.fixArguments(strSubstring);
                return logicBoolean2.with(customUnitConfig, strFixArguments, lowerCase).validateAndOptimize(lowerCase, strFixArguments, str3, logicBooleanContext, z);
            }
            String str5 = VariableScope.nullOrMissingString;
            if (map.size() < 8 && !map.isEmpty()) {
                StringBuilder str6 = new StringBuilder("（允许的函数：");
                boolean z2 = true;
                for (String str7 : map.keySet()) {
                    if (!z2) {
                        str6.append(", ");
                    }
                    z2 = false;
                    str6.append(str7);
                }
                str5 = str6 + ")";
            }
            if (str4 != null) {
                throw new RuntimeException("未知函数或字段：“" + str2 + "”在“" + str4 + "'" + str5);
            }
            throw new RuntimeException("未知函数或字段：“" + str2 + "'" + str5);
        }
    }

    /* JADX INFO: loaded from: game-lib.jar:com/corrodinggames/rts/game/units/custom/logicBooleans/LogicBooleanLoader$VoidContextReader.class */
    public static final class VoidContextReader extends LogicBooleanContextWithDefault {
        String debugType;

        VoidContextReader(String str) {
            this.debugType = str;
        }

        @Override
        // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBooleanLoader.LogicBooleanContextWithDefault, com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBooleanLoader.LogicBooleanContext
        public LogicBoolean parseNextElementInChain(String str, CustomUnitConfig customUnitConfig, String str2, boolean z, String str3, String str4, LogicBoolean logicBoolean) {
            if (str4 != null) {
                if (this.debugType != null) {
                    throw new RuntimeException("全局字段不存在：“" + str2 + "”在“" + str4 + "' (" + this.debugType + ")");
                }
                throw new RuntimeException("全局字段不存在：“" + str2 + "”在“" + str4 + "'");
            }
            throw new RuntimeException("全局字段不存在：“" + str2 + "'");
        }
    }

    /* JADX INFO: loaded from: game-lib.jar:com/corrodinggames/rts/game/units/custom/logicBooleans/LogicBooleanLoader$ArrayContextReader.class */
    public static final class ArrayContextReader extends LogicBooleanContextWithDefault {
        LogicBoolean.ReturnType arrayType;
        static HashMap arrayFunctions = new HashMap();
        static HashMap arrayFunctionsUnit;

        /* JADX INFO: loaded from: game-lib.jar:com/corrodinggames/rts/game/units/custom/logicBooleans/LogicBooleanLoader$ArrayContextReader$ArrayFunction.class */
        public abstract static class ArrayFunction extends LogicBoolean {
            public abstract void setArrayTarget(LogicBoolean logicBoolean);
        }

        public ArrayContextReader(LogicBoolean.ReturnType returnType) {
            this.arrayType = returnType;
        }

        /* JADX INFO: loaded from: game-lib.jar:com/corrodinggames/rts/game/units/custom/logicBooleans/LogicBooleanLoader$ArrayContextReader$ArrayGetUnit.class */
        public static class ArrayGetUnit extends ArrayGet {
            @Override
            // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBooleanLoader.ArrayContextReader.ArrayGet, com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
            public LogicBooleanContext createContext() {
                return UnitReference.unitContextChangingContext;
            }

            @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
            public LogicBoolean setChild(LogicBoolean logicBoolean) {
                return UnitReference.UnitContextChangingBooleanByLogic.create(this, logicBoolean);
            }

            @Override
            // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBooleanLoader.ArrayContextReader.ArrayGet, com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
            public LogicBoolean.ReturnType getReturnType() {
                return LogicBoolean.ReturnType.unit;
            }
        }

        /* JADX INFO: loaded from: game-lib.jar:com/corrodinggames/rts/game/units/custom/logicBooleans/LogicBooleanLoader$ArrayContextReader$ArrayGet.class */
        public static class ArrayGet extends ArrayFunction {

            @LogicBoolean.Parameter(type = LogicBoolean.ReturnType.number)
            public LogicBoolean index;
            LogicBoolean targetArray;
            public LogicBoolean.ReturnType elementType;

            @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
            public LogicBooleanContext createContext() {
                return LogicBooleanLoader.voidArrayContextReader;
            }

            @Override
            // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBooleanLoader.ArrayContextReader.ArrayFunction
            public void setArrayTarget(LogicBoolean logicBoolean) {
                this.targetArray = logicBoolean;
                this.elementType = LogicBoolean.ReturnType.getArrayBaseType(logicBoolean.getReturnType());
            }

            @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
            public void setArgumentsRaw(String str, CustomUnitConfig customUnitConfig, String str2) {
                if (str == null || VariableScope.nullOrMissingString.equals(str)) {
                    validateNumberOfArguments(0);
                    return;
                }
                ArrayList arrayListA = StringUtils.splitOutsideBrackets(str, ",", false);
                validateNumberOfArguments(arrayListA.size());
                this.index = LogicBooleanLoader.parseNumberBlock(customUnitConfig, (String) arrayListA.get(0));
                if (this.index == null) {
                    throw new BooleanParseException("参数不能为空");
                }
            }

            public void validateNumberOfArguments(int i) {
                if (i != 1) {
                    throw new BooleanParseException("只接受 1 个参数");
                }
            }

            @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
            public void validate(String str, String str2, String str3, LogicBooleanContext logicBooleanContext, boolean z) {
                super.validate(str, str2, str3, logicBooleanContext, z);
                if (this.index == null) {
                    throw new BooleanParseException("缺少数组下标");
                }
            }

            @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
            public LogicBoolean.ReturnType getReturnType() {
                return this.elementType;
            }

            LogicBoolean readElement(OrderableUnit orderableUnit) {
                int number = (int) this.index.readNumber(orderableUnit);
                if (this.targetArray == null) {
                    GameEngine.logColored("ArrayGet readElement targetArray==null");
                    return null;
                }
                return this.targetArray.readArrayElement(orderableUnit, number);
            }

            @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
            public boolean read(OrderableUnit orderableUnit) {
                LogicBoolean element = readElement(orderableUnit);
                if (element == null) {
                    return false;
                }
                return element.read(orderableUnit);
            }

            @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
            public float readNumber(OrderableUnit orderableUnit) {
                LogicBoolean element = readElement(orderableUnit);
                if (element == null) {
                    return 0.0f;
                }
                return element.readNumber(orderableUnit);
            }

            @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
            public BaseUnit readUnit(OrderableUnit orderableUnit) {
                LogicBoolean element = readElement(orderableUnit);
                if (element == null) {
                    return null;
                }
                return element.readUnit(orderableUnit);
            }

            public String getName() {
                return "get";
            }

            @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
            public String getMatchFailReasonForPlayer(OrderableUnit orderableUnit) {
                String str;
                LogicBoolean element = readElement(orderableUnit);
                int number = (int) this.index.readNumber(orderableUnit);
                String str2 = VariableScope.nullOrMissingString;
                if (this.targetArray != null) {
                    str2 = str2 + this.targetArray.getMatchFailReasonForPlayer(orderableUnit);
                }
                String str3 = str2 + "." + getName() + "(" + number + ")";
                if (element == null) {
                    str = str3 + "=null";
                } else {
                    str = str3 + "=" + element.getMatchFailReasonForPlayer(orderableUnit);
                }
                return str;
            }
        }

        /* JADX INFO: loaded from: game-lib.jar:com/corrodinggames/rts/game/units/custom/logicBooleans/LogicBooleanLoader$ArrayContextReader$ArraySize.class */
        public static class ArraySize extends ArrayFunction {
            LogicBoolean targetArray;

            @Override
            // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBooleanLoader.ArrayContextReader.ArrayFunction
            public void setArrayTarget(LogicBoolean logicBoolean) {
                this.targetArray = logicBoolean;
            }

            @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
            public LogicBoolean.ReturnType getReturnType() {
                return LogicBoolean.ReturnType.number;
            }

            @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
            public boolean read(OrderableUnit orderableUnit) {
                return false;
            }

            @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
            public float readNumber(OrderableUnit orderableUnit) {
                return this.targetArray.getArraySize(orderableUnit);
            }

            public String getName() {
                return "size";
            }

            @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
            public String getMatchFailReasonForPlayer(OrderableUnit orderableUnit) {
                String str = VariableScope.nullOrMissingString;
                if (this.targetArray != null) {
                    str = str + this.targetArray.getMatchFailReasonForPlayer(orderableUnit);
                }
                return str + getName() + "(=" + readNumber(orderableUnit) + ")";
            }
        }

        /* JADX INFO: loaded from: game-lib.jar:com/corrodinggames/rts/game/units/custom/logicBooleans/LogicBooleanLoader$ArrayContextReader$ArrayContains.class */
        public static class ArrayContains extends ArrayFunction {
            public LogicBoolean value;
            LogicBoolean targetArray;
            public LogicBoolean.ReturnType elementType;

            @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
            public LogicBooleanContext createContext() {
                return LogicBooleanLoader.voidNumberContextReader;
            }

            @Override
            // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBooleanLoader.ArrayContextReader.ArrayFunction
            public void setArrayTarget(LogicBoolean logicBoolean) {
                this.targetArray = logicBoolean;
                this.elementType = LogicBoolean.ReturnType.getArrayBaseType(logicBoolean.getReturnType());
                if (this.value.getReturnType() != this.elementType) {
                    throw new BooleanParseException("应为类型：" + this.elementType + "（实际为：" + this.value.getReturnType() + "）");
                }
            }

            @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
            public void setArgumentsRaw(String str, CustomUnitConfig customUnitConfig, String str2) {
                if (str == null || VariableScope.nullOrMissingString.equals(str)) {
                    validateNumberOfArguments(0);
                    return;
                }
                ArrayList arrayListA = StringUtils.splitOutsideBrackets(str, ",", false);
                validateNumberOfArguments(arrayListA.size());
                this.value = LogicBooleanLoader.parseBooleanBlock(customUnitConfig, (String) arrayListA.get(0), false);
                if (this.value == null) {
                    throw new BooleanParseException("参数不能为空");
                }
            }

            public void validateNumberOfArguments(int i) {
                if (i != 1) {
                    throw new BooleanParseException("只接受 1 个参数");
                }
            }

            @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
            public void validate(String str, String str2, String str3, LogicBooleanContext logicBooleanContext, boolean z) {
                super.validate(str, str2, str3, logicBooleanContext, z);
                if (this.value == null) {
                    throw new BooleanParseException("缺少值");
                }
            }

            @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
            public LogicBoolean.ReturnType getReturnType() {
                return LogicBoolean.ReturnType.bool;
            }

            @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
            public boolean read(OrderableUnit orderableUnit) {
                return indexOf(orderableUnit, this.targetArray, this.value) != -1;
            }

            public static final int indexOf(OrderableUnit orderableUnit, LogicBoolean logicBoolean, LogicBoolean logicBoolean2) {
                int arraySize = logicBoolean.getArraySize(orderableUnit);
                LogicBoolean.ReturnType returnType = logicBoolean2.getReturnType();
                if (returnType == LogicBoolean.ReturnType.bool) {
                    boolean z = logicBoolean2.read(orderableUnit);
                    for (int i = 0; i < arraySize; i++) {
                        if (logicBoolean.readArrayElement(orderableUnit, i).read(orderableUnit) == z) {
                            return i;
                        }
                    }
                    return -1;
                }
                if (returnType == LogicBoolean.ReturnType.number) {
                    float number = logicBoolean2.readNumber(orderableUnit);
                    for (int i2 = 0; i2 < arraySize; i2++) {
                        if (Utility.approximatelyEqual(number, logicBoolean.readArrayElement(orderableUnit, i2).readNumber(orderableUnit))) {
                            return i2;
                        }
                    }
                    return -1;
                }
                if (returnType == LogicBoolean.ReturnType.unit) {
                    BaseUnit unit = logicBoolean2.readUnit(orderableUnit);
                    if (VariableScope.isMarker(unit)) {
                        if (unit == null) {
                            return -1;
                        }
                        float f = unit.posX;
                        float f2 = unit.posY;
                        int i3 = unit.team.teamId;
                        for (int i4 = 0; i4 < arraySize; i4++) {
                            BaseUnit unit2 = logicBoolean.readArrayElement(orderableUnit, i4).readUnit(orderableUnit);
                            if (unit2 != null && Utility.approximatelyEqual(f, unit2.posX) && Utility.approximatelyEqual(f2, unit2.posY) && i3 == unit2.team.teamId) {
                                return i4;
                            }
                        }
                        return -1;
                    }
                    for (int i5 = 0; i5 < arraySize; i5++) {
                        if (unit == logicBoolean.readArrayElement(orderableUnit, i5).readUnit(orderableUnit)) {
                            return i5;
                        }
                    }
                    return -1;
                }
                return -1;
            }

            public String getName() {
                return "contains";
            }

            @Override // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBoolean
            public String getMatchFailReasonForPlayer(OrderableUnit orderableUnit) {
                String str = VariableScope.nullOrMissingString;
                if (this.targetArray != null) {
                    str = str + this.targetArray.getMatchFailReasonForPlayer(orderableUnit);
                }
                String matchFailReasonForPlayer = null;
                if (0 != 0) {
                    matchFailReasonForPlayer = this.value.getMatchFailReasonForPlayer(orderableUnit);
                }
                return (str + "." + getName() + "(" + matchFailReasonForPlayer + ")") + "=" + valueToStringDebug(orderableUnit);
            }
        }

        public static void addContextFunction(HashMap map, LogicBoolean logicBoolean, String... strArr) {
            for (String str : strArr) {
                String lowerCase = str.toLowerCase(Locale.ROOT);
                if (map.get(lowerCase) != null) {
                    throw new RuntimeException("logicBoolean：" + lowerCase + " 已存在");
                }
                map.put(lowerCase, logicBoolean);
            }
        }

        static {
            addContextFunction(arrayFunctions, new ArrayGet(), "get");
            addContextFunction(arrayFunctions, new ArraySize(), "size");
            addContextFunction(arrayFunctions, new ArraySize(), "length");
            addContextFunction(arrayFunctions, new ArrayContains(), "contains");
            arrayFunctionsUnit = new HashMap();
            addContextFunction(arrayFunctionsUnit, new ArrayGetUnit(), "get");
            addContextFunction(arrayFunctionsUnit, new ArraySize(), "size");
            addContextFunction(arrayFunctionsUnit, new ArraySize(), "length");
            addContextFunction(arrayFunctionsUnit, new ArrayContains(), "contains");
        }

        @Override
        // com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBooleanLoader.LogicBooleanContextWithDefault, com.corrodinggames.rts.game.units.custom.logicBooleans.LogicBooleanLoader.LogicBooleanContext
        public LogicBoolean parseNextElementInChain(String str, CustomUnitConfig customUnitConfig, String str2, boolean z, String str3, String str4, LogicBoolean logicBoolean) {
            LogicBoolean logicBooleanDefaultParseNextElementInChain;
            if (this.arrayType == LogicBoolean.ReturnType.unitArray) {
                logicBooleanDefaultParseNextElementInChain = defaultParseNextElementInChain(this, null, customUnitConfig, str2, z, str3, str4, logicBoolean, arrayFunctionsUnit);
            } else {
                logicBooleanDefaultParseNextElementInChain = defaultParseNextElementInChain(this, null, customUnitConfig, str2, z, str3, str4, logicBoolean, arrayFunctions);
            }
            if (logicBooleanDefaultParseNextElementInChain == null) {
                return null;
            }
            if (!(logicBooleanDefaultParseNextElementInChain instanceof ArrayFunction)) {
                throw new RuntimeException("应为数组函数。");
            }
            ArrayFunction arrayFunction = (ArrayFunction) logicBooleanDefaultParseNextElementInChain;
            arrayFunction.setArrayTarget(logicBoolean);
            return arrayFunction;
        }
    }
}
