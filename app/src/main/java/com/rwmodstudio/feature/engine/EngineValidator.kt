package com.rwmodstudio.feature.engine

import java.util.Locale
import com.rwmodstudio.core.translation.TranslationDict
import com.rwmodstudio.core.translation.TranslationEngine

/**
 * 内置验证器：目标是「验证通过 ≈ 原版 CustomUnitConfigParser 能成功加载该单位」。
 *
 * 定级原则（对照 RWX 逆向源码）：
 * - 原版读取时抛 RuntimeException / ConfigParseException → ERROR（拒绝加载）。
 * - 原版仅回退默认值、打日志或运行期再解析 → WARNING。
 *
 * 源码真值根目录：
 * `RWX/core/src/main/java/com/corrodinggames/rts/game/units/custom/`
 * 与 `RWX/core/src/main/java/com/corrodinggames/rts/gameFramework/utility/IniFile.java`。
 * 下列各表均在条目注释中标注来源文件；少数「仅在原版 131 个 ini 中出现、由 hooks/price/action
 * 等辅助类读取」的键，标注为 vanilla-observed，避免对官方资产误报 unknown-key。
 */
object BuiltInValidator {

    // ======================================================================
    // 中文兜底：读取翻译引擎已加载的中英词典，把中文节/键/值反向还原成英文后再分类。
    // 词典未加载（词典为空）时回退原文；此时中文键无法识别，跳过「未知键」类报错，避免对中文模组误报，
    // 但不跳过结构/引用类检查。
    // ======================================================================
    private val dict: TranslationDict? by lazy {
        runCatching { TranslationEngine.getInstance().getTranslationDict() }.getOrNull()
    }

    /** 是否含中日韩字符（用于判断是否为待反向翻译的中文原文）。 */
    private fun hasCjk(text: String): Boolean = text.any { it.code in 0x4E00..0x9FFF }

    /** 中文节名 → 英文节名（词典未命中返回原文）。 */
    private fun backSection(zh: String): String = dict?.getSectionTranslationBack(zh) ?: zh

    /** 中文键 → 英文键（词典未命中返回原文）。 */
    private fun backKey(zh: String): String = dict?.getTranslationBack(zh) ?: zh

    /** 中文值 → 英文值（词典未命中返回原文）。 */
    private fun backValue(zh: String): String = dict?.getValueTranslationBack(zh) ?: zh

    /**
     * 该键是否为「词典未能还原的中文原文」：含中文且反向翻译后仍是原文。
     * 这种情况下不按未知键/布尔/枚举/数值硬性报错（加载器应在喂给引擎前完成翻译；词典就绪后会再分类）。
     */
    private fun isUnmappedCjkKey(rawKey: String): Boolean {
        if (!hasCjk(rawKey)) return false
        return backKey(rawKey).trim() == rawKey.trim()
    }

    // ======================================================================
    // 枚举真值表（来源：RWX 逆向源码）
    // ======================================================================

    /**
     * 事件名枚举。来源：`custom/UnitEventType.java` 6-23 行（18 项）；
     * 解析入口 `CustomUnitConfigParser.java` 2977 行 `IniFile.parseEnum(..., UnitEventType.class)`。
     * 源码 parseEnum 未匹配抛 ConfigParseException → ERROR（拒绝加载）。
     */
    /** EffectManager.java 内置 spriteSheet 名称（stripIndex 可直接引用，不是本文件的 [effect_*] 节）。 */
    private val builtinEffectStrips = setOf(
        "effects", "effects2", "effects3", "explode_big", "explode_big2", "light_50", "flame", "dust",
        "smoke_black", "smoke_white", "shockwave", "shockwave_large", "shockwave2", "fire", "lava_bubble",
        "plasma_shot", "explode_bits", "explode_bits_bug", "projectiles", "projectiles2"
    )

    private val eventNames = setOf(
        "created", "completeandactive", "destroyed", "killedanyunit",
        "queuedunitfinished", "queueitemadded", "queueitemcancelled",
        "teleported", "touchtargetsuccess", "newwaypointgivenbyplayer",
        "teamchanged", "transportingnewunit", "transportunloadedorremovedunit",
        "tookdamage", "newmessage", "enteredtransport", "lefttransport", "attachmentremoved"
    )

    /**
     * 移动类型枚举。来源：`game/units/UnitMovementType.java`；
     * 解析入口 `CustomUnitConfigParser.java` 1883 行 `UnitMovementType.fromString(...)`（值先转大写）。
     * 未匹配抛 IllegalArgumentException → ERROR（拒绝加载）。
     */
    private val movementTypes = setOf(
        "NONE", "LAND", "BUILDING", "AIR", "WATER", "HOVER", "OVER_CLIFF", "OVER_CLIFF_WATER"
    )

    /**
     * 攻击机动行为枚举。来源：`game/units/UnitBehaviorType.java`；
     * ini 键 `attackMovement`（`CustomUnitConfigParser.java` 2016-2026 行），忽略大小写。
     * 注意：Parser 分支只识别 normal/strafing/bomber；枚举虽有 moveaway 但未映射（未匹配静默回退 normal，不抛）。
     */
    private val attackMovementTypes = setOf("normal", "strafing", "bomber")

    /**
     * `[movement]landOnGround` 合法值。来源：`CustomUnitConfigParser.java` 1981-1991 行，
     * 未匹配时 `throw new RuntimeException(...)` → ERROR。
     */
    private val landOnGroundValues = setOf("true", "false", "onlyidle")

    /**
     * `[graphics]teamColoringMode` 合法值。来源：`CustomUnitConfigParser.java` 1326-1336 行，
     * 未匹配 `throw new ConfigParseException("Unknown teamColoringMode")` → ERROR。
     */
    private val teamColoringModes = setOf("puregreen", "hueadd", "hueshift", "disabled")

    /**
     * `[graphics]drawLayer` 合法值。来源：`CustomUnitConfigParser.java` 1559-1577 行，
     * 未匹配 `throw new RuntimeException("unknown drawLayer")` → ERROR。
     */
    private val drawLayers = setOf(
        "experimentals", "underwater", "bottom", "ground", "ground2", "air", "top", "wreaks"
    )

    /**
     * `[core]explodeTypeOnDeath` 合法值。来源：`game/units/UnitSize.java`；
     * 解析入口 `CustomUnitConfigParser.java` 1796 行 `IniFile.getEnum(..., UnitSize.class)` → ERROR。
     */
    private val explodeTypes = setOf(
        "verysmall", "small", "normal", "large", "largeunit", "building",
        "buildingnoshockwaveorsmoke", "verylargebuilding"
    )

    /**
     * `[core]onNewMapSpawn` 合法值。来源：`custom/SpawnPointType.java` 5-11 行；
     * 解析入口 `CustomUnitConfigParser.java` 1272 行 `getEnum(..., SpawnPointType.class)` → ERROR。
     */
    private val spawnPointTypes = listOf(
        "emptyResourcePools_asNeutral", "emptyOrOccupiedResourcePools_asNeutral",
        "mapCenter_asNeutral", "mapCenter_eachActiveTeam", "spawnPoint_eachActiveTeam"
    )

    /**
     * `[core]autoTriggerCheckRate` 合法值。来源：`custom/UpdateFrequency.java` 5-9 行；
     * 解析入口 `CustomUnitConfigParser.java` 1486 行 `getEnum(..., UpdateFrequency.class)` → ERROR。
     */
    private val updateFrequencies = setOf("everyframe", "every4frames", "every8frames")

    /**
     * `[effect_*]blendMode` 合法值。来源：`EffectTemplate.java` 434-442 行，未匹配 `throw ConfigParseException` → ERROR。
     */
    private val effectBlendModes = setOf("alpha", "additive")

    /**
     * `[effect_*]imageAnchor` 合法值。来源：`EffectTemplate.java` 444-455 行，未匹配 `throw ConfigParseException` → ERROR。
     */
    private val effectImageAnchors = setOf("top", "center", "bottom")

    /**
     * `[effect_*]drawType` 合法值（字符串形态）。来源：`EffectTemplate.java` 457-463 行；
     * 注意：投射物节的 `drawType` 是 `getShort` 数值（CPT:80），不做本枚举校验。
     */
    private val effectDrawTypes = setOf("normal", "displacement")

    /**
     * `[effect_*]priority` 合法值。来源：`gameFramework/effects/EffectQuality.java`（verylow/low/high/veryhigh/critical）；
     * 解析入口 `EffectTemplate.java` 477-485 行，未匹配 `throw RuntimeException` → ERROR。
     */
    private val effectPriorities = setOf("verylow", "low", "high", "veryhigh", "critical")

    /**
     * 资源节名（`resource_*` / `global_resource_*`）不允许出现的字符。
     * 来源：`CustomUnitConfigParser.java` 1456/1459 行，命中即 `throw RuntimeException` → ERROR。
     */
    private val resourceNameIllegalChars = setOf(' ', '=', '|', ':', ',', '(', ')', '<', '>', '$')

    // ======================================================================
    // 逻辑函数表（来源：RWX 逆向源码）
    // ======================================================================

    /**
     * 逻辑表达式中注册过的标识名（self 取值器 + 裸数值/字符串/单位引用函数）。
     * 来源（归一化：小写、去下划线）：
     * - `custom/logicBooleans/LogicBooleanGameFunctions.java` 22-92 行（self.* 取值器及别名，
     *   含 isOverWater/overWater 等别名；如 33 行 `"self.overwater", "self.isOverwater"`）；
     * - `custom/logicBooleans/LogicBoolean.java` 65-68 行（readUnitMemory/playername/teamname）；
     * - `custom/logicBooleans/LogicNumberFunction.java`（cos/sin/distance/rnd/max/min/length/...）；
     * - `custom/logicBooleans/UnitReference.java:35`（attachment 单位槽引用）。
     * 未在表内的 `self.xxx`/裸函数仅出 WARNING（原版取不到值按 false/0 处理，不拒绝加载）。
     */
    private val acceptedLogicNames = setOf(
        "activewaypointtarget", "ammo", "ammoincludingqueued", "attachment", "attacking", "builtamount",
        "completed", "cos", "createmarker", "customtarget1", "customtarget2", "customtimer",
        "dir", "direction", "directionbetween", "distance", "distancebetween", "distancebetweensquared",
        "distancesquared", "energy", "energyincludingqueued", "eventdata", "eventsource", "eventtag",
        "flying", "getasmarker", "getoffsetabsolute", "getoffsetrelative", "getoffsetrelativestatic", "globalsearchforfirstunit",
        "globalteamtags", "gound", "ground", "hasactivewaypoint", "hasflag", "hasglobalteamtags",
        "hasparent", "hasresources", "hastags", "hastakendamage", "hasunitinteam", "height",
        "hp", "id", "inmap", "inwater", "isammoempty", "isatgroundheight",
        "isattacking", "isattopspeed", "iscomplete", "iscontrolledbyai", "isdead", "isenergyempty",
        "isenergyfull", "isenergyrecharging", "isflying", "isinmap", "isinwater", "ismoving",
        "isonneutralteam", "isovercliff", "isoverclift", "isoverliquid", "isoveropenland", "isoverpassabletile",
        "isoverwater", "isresourcelargerthan", "isreversing", "istransportunloading", "isunderwater", "kills",
        "lastconverted", "lastdamagedby", "length", "lowercase", "mapheight", "mapwidth",
        "max", "maxenergy", "maxhp", "maxmovespeed", "maxshield", "maxspeed",
        "memory", "min", "moving", "nearestunit", "none", "nounitinteam",
        "nukesenabled", "nullunit", "numberofattachedunits", "numberofconnections", "numberofqueuedwaypoints", "numberofunitsinaggressiveteam",
        "numberofunitsinallteams", "numberofunitsinallynotownteam", "numberofunitsinallyteam", "numberofunitsinenemyteam",
        "numberofunitsinneutralteam", "numberofunitsinteam", "overclift", "overland", "overliquid",
        "overwater", "parent", "playername", "pricecredits", "queuesize", "readunitmemory",
        "resource", "rnd", "sameunitas", "select", "shield",
        "sin", "speed", "squareroot", "substring", "tag", "tags",
        "teamdefeatedtech", "teamid", "teamname", "teamvictory", "teamwipedout", "thisactionindex",
        "thisactionrepeatedcount", "thisactiontarget", "timealive", "touchwater", "transporting", "transportingcount",
        "transportingunitwithtags", "underwater", "unit", "uppercase", "x", "y",
        "z"
    ).map { it.lowercase(Locale.ROOT) }.toSet()

    // ----------------------------------------------------------------------
    // 逻辑函数参数规格（参数个数 / 合法命名参数；源码依据见每条注释）
    // 定级：已知函数参数个数不符 / 命名参数名不存在 → ERROR（源码 BooleanParseException /
    // ConfigParseException，解析期拒绝加载）；未知函数仍仅 WARNING（见 acceptedLogicNames）。
    // ----------------------------------------------------------------------

    private data class FuncSpec(
        val minArgs: Int,
        val maxArgs: Int,
        val namedParams: Set<String>,
        val source: String,
    )

    /**
     * 已建模参数的函数表（键为归一化小写函数名）。
     * 未收录进本表的已知函数（依赖单位 / 地图上下文）不做参数个数 / 参数名强校验，避免误报。
     */
    private val logicFunctionSpecs: Map<String, FuncSpec> = mapOf(
        // LogicNumberFunction.LogicNumberFunctionRawArgs：单数值参数（19-45 行，validateNumberOfArguments 要求 1 个）
        "int" to FuncSpec(1, 1, emptySet(), "LogicNumberFunction.java 19-45"),
        "sqrt" to FuncSpec(1, 1, emptySet(), "LogicNumberFunction.FunctionSquareRoot 125"),
        "cos" to FuncSpec(1, 1, emptySet(), "LogicNumberFunction.FunctionCos 175"),
        "sin" to FuncSpec(1, 1, emptySet(), "LogicNumberFunction.FunctionSin 225"),
        // 四点数值距离 / 方向（x1,y1,x2,y2）
        "distance" to FuncSpec(4, 4, emptySet(), "LogicNumberFunction.FunctionDistance 339-349"),
        "direction" to FuncSpec(4, 4, emptySet(), "LogicNumberFunction.FunctionDirection 366-376"),
        "distancesquared" to FuncSpec(4, 4, emptySet(), "LogicNumberFunction.FunctionDistanceSquared 277-287"),
        // 两点单位距离 / 方向（unit1,unit2）
        "distancebetween" to FuncSpec(2, 2, emptySet(), "LogicNumberFunction.FunctionDistanceBetween 393-397"),
        "directionbetween" to FuncSpec(2, 2, emptySet(), "LogicNumberFunction.FunctionDirectionBetween 424-428"),
        "distancebetweensquared" to FuncSpec(2, 2, emptySet(), "LogicNumberFunction.FunctionDistanceBetweenSquared 308-312"),
        // 双数值函数（a,b）
        "max" to FuncSpec(2, 2, setOf("a", "b"), "LogicNumberFunction.FunctionMax 548-552"),
        "min" to FuncSpec(2, 2, setOf("a", "b"), "LogicNumberFunction.FunctionMin 575-578"),
        "rnd" to FuncSpec(2, 2, setOf("min", "max"), "LogicNumberFunction.FunctionRnd 511-515"),
        // 字符串长度（1 个 string 参数，600 行）
        "length" to FuncSpec(1, 1, emptySet(), "LogicNumberFunction.FunctionLength 600"),
        // AbstractNumberBoolean：0 个位置参数；命名参数 full/empty/greaterThan/lessThan/equalTo（LogicBoolean.java 611-635）
        "hp" to FuncSpec(0, 0, setOf("full", "empty", "greaterthan", "lessthan", "equalto"), "LogicBoolean.AbstractNumberBoolean 611-635"),
        "maxhp" to FuncSpec(0, 0, setOf("full", "empty", "greaterthan", "lessthan", "equalto"), "LogicBoolean.AbstractNumberBoolean 611-635"),
        "energy" to FuncSpec(0, 0, setOf("full", "empty", "greaterthan", "lessthan", "equalto"), "LogicBoolean.AbstractNumberBoolean 611-635"),
        "maxenergy" to FuncSpec(0, 0, setOf("full", "empty", "greaterthan", "lessthan", "equalto"), "LogicBoolean.AbstractNumberBoolean 611-635"),
        "shield" to FuncSpec(0, 0, setOf("full", "empty", "greaterthan", "lessthan", "equalto"), "LogicBoolean.AbstractNumberBoolean 611-635"),
        "x" to FuncSpec(0, 0, setOf("greaterthan", "lessthan", "equalto"), "LogicBoolean.AbstractNumberBoolean 611-635"),
        "y" to FuncSpec(0, 0, setOf("greaterthan", "lessthan", "equalto"), "LogicBoolean.AbstractNumberBoolean 611-635"),
        "dir" to FuncSpec(0, 0, setOf("greaterthan", "lessthan", "equalto"), "LogicBoolean.AbstractNumberBoolean 611-635"),
        "teamid" to FuncSpec(0, 0, setOf("greaterthan", "lessthan", "equalto"), "LogicBoolean.AbstractNumberBoolean 611-635"),
        // TimeBoolean：0 个位置参数；命名参数 laterThanSeconds/withinSeconds（LogicBoolean.java 699-703；源码无 laterThanTicks/withinTicks）
        "timealive" to FuncSpec(0, 0, setOf("laterthanseconds", "withinseconds"), "LogicBoolean.TimeBoolean 699-703"),
        "lastconverted" to FuncSpec(0, 0, setOf("laterthanseconds", "withinseconds"), "LogicBoolean.TimeBoolean 699-703"),
        "customtimer" to FuncSpec(0, 0, setOf("laterthanseconds", "withinseconds"), "LogicBoolean.TimeBoolean 699-703"),
        "hastakendamage" to FuncSpec(0, 0, setOf("laterthanseconds", "withinseconds"), "LogicBoolean.TimeBoolean 699-703"),
        // 内存读取：位置参数 name；命名参数 type/default/index（VariableScope.ReadUnitMemoryLogicBoolean 1090-1107）
        "readunitmemory" to FuncSpec(1, 1, setOf("type", "default", "index"), "VariableScope.ReadUnitMemoryLogicBoolean 1090-1107"),
        "memory" to FuncSpec(1, 1, setOf("name", "default"), "VariableScope 内存读取别名"),
    )

    /** 写内存动作键（值为 `内存名=表达式` 或内存名列表；源码 MemoryAction.java 42-49、Parser 1551）。 */
    private val memoryWriteActionKeys = setOf("setunitmemory", "shrinkarrays")


    private val bareLogicKeywords = setOf(
        "true", "false", "always", "never", "and", "or", "not", "==", "!=", "<=", ">=", "<", ">"
    )

    // ======================================================================
    // 各节已知键集合（归一化：小写、去下划线）
    // ======================================================================

    /**
     * `[core]` 键。来源：`CustomUnitConfigParser.java` 1183-1819、1846-1881、1889-1845 行
     * 各 `iniFile.getXxx("core", "<key>")`；标注 vanilla-observed 的键由 price/resource/hook 等
     * 辅助类读取（见 ResourceDefinition.java、UnitPrice.java、hooks 目录）。
     */
    private val coreKeys = setOf(
        "name", "class", "copyfrom", "dontload", "strictlevel",
        "logifcreditresourceused", "altnames", "tags", "overrideandreplace", "defineunitmemory",
        "onnewmapspawn", "globalscale", "displaylocalekey", "displaytext", "displaydescription",
        "isbio", "isbug", "ispickablestartingunit", "startfallingwhenstartingunit", "stayneutral",
        "createneutral", "allowcapturewhenneutralbyai", "createonneutralteam", "whileneutraltransportanyteam",
        "whileneutralconverttotransportedteam", "converttoneutralifnottransporting", "createonaggressiveteam",
        "showineditor", "maxhp", "maxshield", "startshieldatzero", "shieldregen", "shielddisplayonlydeflection",
        "shielddeflectiondisplayrate", "armour", "armourmindamagetokeep", "energymax", "startenergyatzero",
        "energyregen", "energystartingpercentage", "energyneedstorechargetofull", "energyregenwhenrecharging",
        "radius", "displayradius", "uitargetradius", "shieldrenderradius", "buildingselectionoffset",
        "footprint", "constructionfootprint", "displayfootprint", "buildingtofootprintoffsetx",
        "buildingtofootprintoffsety", "fogofwarsightrange", "fogofwarsightrangewhilenotbuilt",
        "exitx", "exity", "exitdiroffset", "exitheightoffset", "exitheightignoreparent", "exitmoveawayamount",
        "mass", "availableindemo", "islocked", "islockedifgamemodenonuke", "price", "reclaimprice",
        "streamingcost", "switchpricewithstreamingcost", "buildspeed", "techlevel", "experimental",
        "borrowresourceswhilealive", "borrowresourceswhilebuilt", "generationresources", "generationcredits",
        "generationdelay", "generationactive", "resourcerate", "updateunitmemoryrate",
        "resourcemaxconcurrentreclaimingthis", "similarresourceshavetag", "soundonattackorder",
        "soundonmoveorder", "soundonnewselection", "autorepair", "nanorange", "nanorangeforrepairismelee",
        "nanorangeforreclaimismelee", "nanorangeforreclaim", "nanorepairspeed",
        "nanoreclaimspeed", "resourcereclaimmultiplier", "nanounbuildspeed", "nanobuildspeed", "nanofactoryspeed",
        "selfregenrate", "selfbuildrate", "dieonconstruct", "dieonzeroenergy", "numbitsondeath", "nukeondeath",
        "nukeondeathrange", "nukeondeathdamage", "nukeondeathdisablewhennonuke", "fireondeath",
        "explodetypeondeath", "explodeondeath", "disabledeathonzerohp",
        "explodeondeathgroundcollision", "explodeondeathgroundcollosion",
        "effectondeathgroundcollision", "effectondeathgroundcollosion", "effectondeath", "effectondeathifunbuilt", "soundondeath",
        "fireturretxatselfondeath", "convertto", "description", "guibuildunit",
        "unitsspawnedondeath", "unitsspawnedondeathsettoteamoflastattacker",
        "canreclaimresources", "canreclaimresourcesonlywithtags", "canreclaimresourcesnextsearchrange",
        "canreclaimunitsonlywithtags", "canrepairunitsonlywithtags", "maxtransportingunits",
        "transportunitsrequiremovementtype", "transportunitsrequiretag", "transportunitseachunitalwaysusingsingleslot",
        "transportunitsblockairandwaterunits", "transportunitsblockothertransports", "transportunitskeepbuiltunits",
        "transportunitskeepwaypoints", "transportunitskillondeath", "transportunitshealby", "transportunitscanunloadunits",
        "transportunitsaddunloadoption", "transportunitsonteamchangekeepcurrentteam", "transportunloaddelaybetweeneachunit",
        "transportslotsneeded", "isbuilder", "isbuilding", "ignoreinunitcapcalculation", "placeonlyonrespool",
        "isunrepairableunit", "extrabuildrangewhenbuildingthis", "isunselectable", "isunselectableastarget",
        "cannotbedirectlyattacked", "cannotbedamaged", "showonminimap", "showonminimaptoenemies",
        "canonlybeattackedbyunitswithtags", "cannotbegivenordersbyplayer", "canrepairbuildings", "canrepairunits",
        "autotriggercooldowntime", "autotriggercooldowntimeallowdangeroushighcpu", "autotriggercheckrate",
        "autotriggercheckwhilenotbuilt", "softcollisiononall", "disableallunitcollisions", "hidescorchmark",
        "energydisplayname", "generationsource"
    )

    /** `[graphics]` 键。来源：`CustomUnitConfigParser.java` 1304-1659、1726-1727 行。 */
    private val graphicsKeys = setOf(
        "totalframes", "framewidth", "frameheight", "defaultframe", "imageoffsetx", "imageoffsety", "imageoffseth",
        "teamcolorsusehue", "teamcoloringmode", "imagesmoothing", "imagesmoothingwhenzoomedin", "isvisibletoenemies",
        "image", "imagefloatingpointsize", "imageback", "imagebackalwaysusefullimage", "imagewreak", "imageturret",
        "imageshadow", "imageshadowframes", "teamcolorsonturret", "scaleimagesto", "imagescale", "scaleturretimagesto",
        "turretimagescale", "imageshield", "iconbuild", "iconzoomedout", "iconzoomedoutnevershow", "shadowoffsetx",
        "shadowoffsety", "rotatewithdirection", "lockbodyrotationwithmainturret", "lockshadowrotationwithmainturret",
        "locklegrotationwithmainturret", "whenbeingbuiltmaketransparenttill", "drawlayer", "disablelowhpfire",
        "disablelowhpsmoke", "splasteffect", "dusteffect", "splasteffectreverse", "dusteffectreverse", "movementeffect",
        "movementeffectreverse", "movementeffectrate", "movementeffectreverseflipeffects", "repaireffect",
        "repaireffectattarget", "repaireffectrate", "reclaimeffect", "reclaimeffectattarget", "reclaimeffectrate",
        "showhealthbar", "showhealthbarchanges", "showenergybar", "showshotdelaybar", "showtransportbar", "showshieldbar",
        "showqueuebar", "showselectionindicator", "isvisible",
        // vanilla-observed：动画区间键
        "animationmovingstart", "animationmovingend", "animationmovingspeed", "animationattackstart", "animationattackend",
        "animationattackscaleend", "animationattackscalestart", "animationattackspeed", "animationattackpingpong",
        "animationidleblendin", "animationidleend", "animationidlepingpong", "animationidlescaleend",
        "animationidlescalestart", "animationidlespeed", "animationidlestart"
    )

    /** `[movement]` 键。来源：`CustomUnitConfigParser.java` 1956-2012 行。 */
    private val movementKeys = setOf(
        "movementtype", "movespeed", "moveaccelerationspeed", "movedecelerationspeed", "maxturnspeed", "turnacceleration",
        "moveignoringbody", "moveyaxisscaling", "reversespeedpercentage", "landonground", "startingheightoffset",
        "targetheight", "targetheightdrift", "heightchangerate", "fallingacceleration", "fallingaccelerationdead",
        "moveslidingmode", "moveslidingdir", "joinsgroupformations", "slowdeathfall", "slowdeathfallsmoke", "ignoremoveorders"
    )

    /** `[attack]` 键。来源：`CustomUnitConfigParser.java` 2013-2055 行。 */
    private val attackKeys = setOf(
        "turretsize", "turretturnspeed", "turretrotatewithbody", "attackmovement", "disablepassivetargeting",
        "stoptargetingafterfiring", "turretmultitargeting", "attackmovementspeed", "attackmovementspread",
        "maxattackrange", "aimoffsetspread", "shootdelay", "shootdelaymultiplier", "shootdamagemultiplier",
        "showrangeuiguide", "ismelee", "meleeengangementdistance", "canattack", "canattackflyingunits",
        "canattacklandunits", "canattackunderwaterunits", "canattacknottouchingwaterunits", "setmainturretas",
        "dieonattack", "removeonattack", "isfixedfiring", "canonlyattackunitswithtags", "canonlyattackunitswithouttags"
    )

    /** `[ai]` 键。来源：`CustomUnitConfigParser.java` 1889-1919 行。 */
    private val aiKeys = setOf(
        "useasbuilder", "useasattacker", "useasharvester", "useastransport", "aiupgradepriority", "buildpriority",
        "maxeachbase", "maxglobal", "noneglobalextrapriority", "noneinbaseextrapriority", "nonglobalextrapriority",
        "noninbaseextrapriority", "recommendedineachbasenum", "recommendedineachbasepriorityifunmet", "upgradedfrom",
        "lowprioritytargetforotherunits", "notpassivelytargetedbyotherunits", "aitags", "disableuse"
    )

    /** `[turret_*]` 键。来源：`custom/TurretConfig.java` 346-594 行。 */
    private val turretKeys = setOf(
        "x", "y", "copyfrom", "height", "yaxisscaling", "linkdelaywithturret", "delay", "warmup", "warmupcalldownrate",
        "warmupnoreset", "warmupshootdelaytransfer", "recoiloffset", "recoilouttime", "recoilreturntime", "energyusage",
        "unloaduptoxunitsandgiveattackorder", "resourceusage", "attachedto", "idledir", "idledirreversing", "canshoot",
        "canattack", "shootsound", "shootsoundvol", "shootflame", "shootlight", "warmupstarteffect", "slave", "invisible",
        "canattackflyingunits", "canattacklandunits", "canattackunderwaterunits", "canattacknottouchingwaterunits",
        "canattackcondition", "canonlyattackunitswithtags", "canonlyattackunitswithouttags", "projectile", "altprojectile",
        "altprojectilecondition", "canattackmaxangle", "turnspeed", "turnspeedacceleration", "turnspeeddeceleration",
        "barrely", "size", "barrelx", "barreloffsetxonoddshots", "barrelheight", "limitingrange", "limitingangle",
        "limitingminrange", "aimoffsetspread", "showrangeuiguide", "laserdefenceenergyuse", "interceptprojectileswithtags",
        "interceptprojectilesandtargetinggroundunderdistance", "interceptprojectilesandunderdistance",
        "interceptprojectilesandoverheight", "imageapplyteamcolors", "imagedrawoffsetx", "imagedrawoffsety",
        "image", "chargeeffectimage", "ismainnanoturret", "idlespin", "idlesweepaddrandomangle", "idlesweepaddrandomdelay",
        "idlesweepangle", "idlesweepcondition", "idlesweepdelay", "idlesweepspeed", "onshootplayanimation",
        "onshootfreezebodymovementfor", "shouldresetturret", "clearturrettargetafterfiring"
    )

    /** `[projectile_*]` 键。来源：`custom/CustomProjectileTemplate.java`。 */
    private val projectileKeys = setOf(
        "directdamage", "speed", "speedspread", "delayedstarttimer", "targetspeed", "targetspeedacceleration", "life", "drawsize", "drawtype",
        "frame", "sweepoffset", "sweepoffsetfromtargetradius", "sweepspeed", "areadamage", "arearadius", "areaexpandtime",
        "areahitairandlandatsametime", "areahitunderwateralways", "areaignoreunitscloserthan", "armourignoreamount",
        "ballistic", "ballisticdelaymoveheight", "ballisticheight", "beamimage", "beamimagestart", "beamimageend",
        "beamimageoffsetrate", "beamimagestartrotated", "beamimageendrotated", "buildingdamagemultiplier", "color",
        "converthittosourceteam", "deflectionpower", "disableleadtargeting", "effectoncreate", "explodeeffect",
        "explodeeffectonshield", "explodeonendoflife", "flameweapon", "friendlyfire",
        "gravity", "truegravity", "hitsound", "hulldamagemultiplier", "image", "initialunguidedspeedheight",
        "initialunguidedspeedx", "initialunguidedspeedy",
        "instant", "instantreuselast", "instantreuselastacrossturrets", "instantreuselastalsochangeturretaim",
        "instantreuselastkeepareadamagelist", "interceptprojectileremovetargetlifeonly", "invisible", "largehiteffect",
        "lasereffect", "leadtargetingspeedcalculation", "lightcastonground", "lightcolor", "lightingeffect", "lightsize",
        "movewithparent", "mutator", "nukeweapon", "pushforce", "pushvelocity", "retargetinginflight", "retargetinginflightsearchdelay",
        "retargetinginflightsearchlead", "retargetinginflightsearchrange", "retargetinginflightsearchonlytags",
        "shadowframe", "shadowimage", "shielddamagemultiplier",
        "shielddefectionmultiplier", "shouldrevealfog", "tags", "targetground", "targetgroundheightoffset",
        "targetgroundincludetargetheight", "targetgroundspread", "teamcolorratio", "teamcolorratiosourceratio",
        "teleportsource", "traileffect", "traileffectrate", "turnspeed", "turnspeedwhennear", "unloaduptoxunitsfromsource",
        "wobbleamplitude", "wobblefrequency", "autotargetingondeadtarget", "autotargetingondeadtargetlead",
        "autotargetingondeadtargetrange", "alwaysvisibleinfog", "ignoreparentshootdamagemultiplier", "spawnprojectilesonendoflife",
        "spawnprojectilesonexplode", "spawnprojectilesoncreate", "spawnunit",
        // §7.1 字段名误录修正：ini 键 areaDamageNoFalloff（字段 fullSplashDamage）；areaRadiusFromEdge（字段 splashRadiusBonus）
        "areadamagenofalloff", "arearadiusfromedge"
    )

    /** `[effect_*]` 键。来源：`custom/EffectTemplate.java`。 */
    private val effectKeys = setOf(
        "alpha", "alsoemiteffects", "alsoemiteffectsondeath", "alsoplaysound", "alwaysstartdiratzero",
        "alwaystartdiratzero", "image", "animateframeend",
        "animateframelooping", "animateframepingpong", "animateframespeed", "animateframespeedrandom", "animateframestart",
        "animateframestartrandomadd", "atmospheric", "attachedtounit", "blendmode", "color", "createwhenoffscreen",
        "createwhenoverland", "createwhenoverliquid", "createwhenzoomedout", "delayedstarttimer", "delayedstarttimerrandom",
        "diroffset", "diroffsetrandom", "dirspeed", "dirspeedrandom", "drawtype", "drawunderunits", "fadeintime", "fadeout",
        "frameheight", "frameindex", "frameindexrandom", "framewidth", "hoffset", "hoffsetrandom", "hspeed", "hspeedrandom",
        "ifspawnfailsemiteffects", "imageanchor", "imageshadow", "life", "liferandom", "liveafterattacheddies", "physics",
        "physicsgravity", "pivotoffset", "pivotoffsetrandom", "priority", "scalefrom", "scaleto", "scalexfrom", "scalexto",
        "scaleyfrom", "scaleyto", "shadow", "showinfog", "spawnchance", "stripindex", "teamcolorratio", "totalframes",
        "traileffect", "traileffectrate", "xoffsetabsolute", "xoffsetabsoluterandom", "xoffsetrelative", "xoffsetrelativerandom",
        "xspeedabsolute", "xspeedabsoluterandom", "xspeedrelative", "xspeedrelativerandom", "yoffsetabsolute", "yoffsetabsoluterandom",
        "yoffsetrelative", "yoffsetrelativerandom", "yspeedabsolute", "yspeedabsoluterandom", "yspeedrelative", "yspeedrelativerandom"
    )

    /** `[leg_*]` / `[arm_*]` 键。来源：`custom/LegConfig.java`。 */
    private val legKeys = setOf(
        "alpha", "attachx", "attachy", "copyfrom", "drawdiroffset", "drawfootontop", "drawfootwhenzoomedout",
        "drawlegwhenzoomedout", "drawoverbody", "drawunderallunits", "dusteffect", "enddiroffset", "estimatingpositionmultiplier",
        "explodeondeath", "favouroppositesideneighbours", "hardlimit", "heightspeed", "holddismax", "holddismin",
        "holddismincheckneighbours", "holddisminmaxmovinglegs", "holdmoveonlyiffurthest", "imageendteamcolors", "imagemiddleteamcolors",
        "liftingheightoffset", "lockmovement", "movespeed", "movewarmup", "resetangle", "rotatespeed", "spinrate",
        "targetheight", "targetheightrelative", "x", "y", "hidden", "imagefoot", "imagefootshadow", "imageleg", "imageend", "imageendshadow", "imagemiddle"
    )

    /**
     * `[action_*]` / `[hiddenAction_*]` 键。来源：`CustomUnitConfigParser.java` 2611-2959 行，
     * 以及 `custom/logic/actions` 目录 `*Action.java` 中 `str2 + "<key>"` 读取的动作键。
     */
    private val actionKeys = setOf(
        "convertto", "whenbuildingtemporarilyconvertto", "whenbuildingtemporarilyconverttokeepfields", "addenergy",
        "addresources", "addressourcescaledbyaihandicaps", "fireturretxatground", "fireturretxatgroundonlyoverpassabletileof",
        "fireturretxatgroundshowguidedecals", "fireturretxatgroundwithoffset", "fireturretxatgroundwithprojectile",
        "alsotriggerorqueueactionwithtarget", "alsotriggerorqueueactionconditional", "alsotriggeraction", "alsotriggeractionrepeat",
        "alsoqueueaction", "spawneffects", "spawneffectsatactiontarget", "spawneffectsonqueue", "playsoundatunit",
        "playsoundglobally", "playsoundtoplayer", "playsoundtoplayeronqueue", "resetcustomtimer", "id", "tags", "pos", "price",
        "streamingcost", "switchpricewithstreamingcost", "highpriorityqueue", "onlyoneunitatatime", "canplayercancel",
        "alwayssinglepress", "allowmultipleinqueue", "requireconditional", "isactive", "isvisible", "isalsoviewablebyenemies",
        "isalsoviewablebyallies", "islocked", "islockedmessage", "islockedalt", "islockedaltmessage", "islockedalt2",
        "islockedalt2message", "aiishighpriority", "aiisdisabled", "aiuse", "guibuildunit", "aiconsidersameasbuilding",
        "isguiblinking", "iconimage", "iconextraisvisible", "iconextraimage", "iconextracolor", "unitshowninui",
        "unitshowninuiwithhpbar", "unitshowninuiwithprogressbar", "displaytype", "displayremainingstockpile", "text",
        "textaddunitname", "textpostfix", "descriptionaddfromunit", "descriptionaddunitstats", "description", "buildspeed",
        "buildspeedignorefactoryspeedmodifiers", "whenbuildingcannotmove", "whenbuildingplayanimation", "whenbuildingrotateto",
        "whenbuildingrotatetoorbackwards", "whenbuildingrotatetowaittillrotated", "whenbuildingrotatetoaimatactiontarget",
        "whenbuildingrotatetorotaturretx", "whenbuildingtriggeraction", "converttokeepcurrenttags", "converttokeepcurrentfields",
        "extralaghidinginui", "tech", "forcenano", "addactioncooldowntime", "addactioncooldownapplytoactions", "addallactioncooldowntime",
        "clearallactioncooldowns", "addallactioncooldownstime", "setunitmemory", "setunitstats", 
        "spawnunits", "produceunits", "sendmessageto", "sendmessagewithdata", "sendmessagewithtags", "resourceamount",
        "resourceamountsetvalue", "resourceamountaddotherresource", "resourceamountmultiplyby", "setresourceswithlogic",
        "addresourceswithlogic", "takeresources", "takeresourcesdiscardcollected", "takeresourcesincludeparent",
        "takeresourcesincludeunitsintransport", "takeresourcesincludeunitswithinrange", "takeresourcesexcludeunitswithoutallresources",
        "takeresourcesexcludeunitswithouttags", "takeresourcesexcludeunitswiththeseresources", "takeresourceskeepresourcesontarget",
        "takeresourcesmaxunits", "takeresourcesdirecttransferstoppingatzero", "takeresourcetriggeractionforeach",
        "takeresourcetriggeractionifanycollected", "takeresourcetriggeractionifnonecollected", "takeresourcessearchonly",
        "takeresourcesexcludeunitswithoutcustomtarget1equalto", "takeresourcessavefirstunittocustomtarget1", "takeresourcessavefirstunittocustomtarget2",
        "deleteself", "setbuilt", "teleportto", "teleporttoactiontarget", "playanimation", "playanimationifnotplaying",
        "playanimationlowpriority", "stoplastanimation", "finishplayinglastanimation", "addunitsintotransport", 
        "attachmentsaddnewunits", "attachmentsdeletenumunits", "attachmentsdisconnect", "attachmentsunload", 
        "addwaypointpositionfromaction", "addwaypointpositionoffsetfromself", "addwaypointpositionrandomoffsetfromself",
        "addwaypointpositionrelativeoffsetfromself", "addwaypointtargetfromreference", "addwaypointtargetnearestunitmaxrange",
        "addwaypointtargetnearestunittagged", "addwaypointtargetrandomunitmaxrange", "addwaypointtargetrandomunittagged",
        "addwaypointprepend", "addwaypointmaxtime", "addwaypointtriggeractioniffailed", "addwaypointtriggeractionifmatched",
        "clearactivewaypoint", "clearallwaypoints", "switchtoteam", "switchtoneutralteam", "switchtoaggressiveteam",
        "addglobalteamtags", "removeglobalteamtags", "temporarilyaddtags", "temporarilyremovetags", "setbodyrotation", "setheight",
        "setcustomtarget1", "setcustomtarget2", "swapcustomtarget1and2", "offsetselfabsolute", "shrinkarrays", "transporttargetnow",
        "startunloadingtransport", "forceunloadtransportnow", "forceunloadtransportnowonlyonslot", 
        "autotrigger", "autotriggeronevent", "autotriggeroneventrecursionlimit",
        // 原版 action 节缺失键补齐（CustomUnitConfigParser:2608-3057 + logic/actions/*.loadAction）
        "fireturretxatgroundwithtarget", "fireturretxatgroundcount", "autotriggercheckrate",
        "addresourcesscaledbyaihandicaps", "takeresourcestriggeractionforeach",
        "disconnectfromparent", "attachmentsonlyonslots",
        "addwaypointtype", "addwaypointtargetnearestunitteam", "addwaypointtargetrandomunitteam",
        "addwaypointunittype", "addwaypointtargetmapmustbereachable",
        "resettodefaulttags", "resetunitstats", "convertresourcefrom", "convertresourceto",
        "convertresourceminamount", "convertresourcemaxamount", "convertresourcemultiplyamountby",
        "takeresourcesincludereference", "takeresourcesincludeunitswithinrangeteam",
        "showmessagetoplayer", "showmessagetoallplayers", "showmessagetoallenemyplayers",
        "showquickwarlogtoplayer", "showquickwarlogtoallplayers", "debugmessage",
        "addallactioncooldownsfor", "addactioncooldownfor", "removeallqueueditemswithoutrefund",
        "refundallqueueditems", "deletenumunitsfromtransport", "deletenumunitsfromtransportonlywithtags"
    )

    /** `[resource_*]` / `[global_resource_*]` 键。来源：`custom/condition/ResourceDefinition.java`。 */
    private val resourceKeys = setOf(
        "hidden", "displayname", "displaynameshort", "displayinhud", "displaycolor", "displaycoloruseintext", "iconimage",
        "iconimageuseintext", "displaypos", "priority", "appendresourceinhud", "appendresourceinhudwhenthiszero",
        "displaydigitgrouping", "displaynamehidewheniconshowninhud", "displaynamehidewheniconshownintext", "displaypostfixinhud",
        "displayprefixinhud", "displayroundeddown", "displaytextappendresource", "displaytextappendresourcewithgap",
        "displaytextpostfix", "displaytextprefix", "displaywhenzero", "displaywithrounding", "equivalentglobalresourceforai",
        "includeinstats", "stackhorizontal", "valueinstats"
    )

    /** `[canBuild_*]` 键。来源：`custom/PlacementRules.java` 与 `parseCanBuildEntry`。 */
    private val canBuildKeys = setOf(
        // CustomUnitConfigParser.parseCanBuildEntry:2555-2605 全量 16 键
        "name", "extralaghidinginui", "pos", "tech", "forcenano", "type", "price",
        "isguiblinking", "isvisible", "islocked", "islockedmessage", "islockedalt",
        "islockedaltmessage", "islockedalt2", "islockedalt2message", "addresources"
    )

    /** `[attachment_*]` 键。来源：`custom/hooks/AttachmentManagerHook.java`。 */
    private val attachmentKeys = setOf(
        "addtransportedunits", "alwaysallowedtoattackparentsmaintarget", "attachment", "canattack", "canbeattackedanddamaged",
        "createincompleteifparentis", "deattachifwantingtomove", "freezelegmovement", "height", "hidden", "hidehp", "idledir",
        "idledirreversing", "isunselectable", "isunselectableastarget", "isvisible", "keepalivewhenparentdies",
        "keepwaypointsneedingmovement", "lockdir", "locklegmovement", "lockrotation", "onconvertkeepexistingunitinsameslot", "oncreatespawnunitof",
        "onlyattackparentsmaintarget", "onparentteamchangekeepcurrentteam", "prioritizeparentsmaintarget",
        "redirectdamagetoparent", "redirectdamagetoparentshieldonly", "resetrotationwhennotattacking", "rotatewithparent",
        "setdrawlayeronbottom", "setdrawlayerontop", "showallactionsfrom", "showminihp", "smoothlyblendpositionwhenexistingunitadded",
        "unloadincurrentposition", "x", "y"
    )

    /** 按节名归到已知键桶；返回 null 表示该节属于不做未知键校验的特殊/动画/注释节。 */
    private fun bucketFor(sectionName: String): String? = when {
        sectionName.equals("core", true) -> "core"
        sectionName.equals("graphics", true) -> "graphics"
        sectionName.equals("movement", true) -> "movement"
        sectionName.equals("attack", true) -> "attack"
        sectionName.equals("ai", true) -> "ai"
        sectionName.startsWith("turret_", true) -> "turret"
        sectionName.startsWith("projectile_", true) -> "projectile"
        sectionName.startsWith("effect_", true) -> "effect"
        sectionName.startsWith("leg_", true) || sectionName.startsWith("arm_", true) -> "leg"
        sectionName.startsWith("action_", true) -> "action"
        sectionName.startsWith("hiddenAction_", true) -> "action"
        sectionName.startsWith("resource_", true) || sectionName.startsWith("global_resource_", true) -> "resource"
        sectionName.startsWith("canBuild_", true) -> "canBuild"
        sectionName.startsWith("attachment_", true) -> "attachment"
        // animation_/decal_/comment_/template 等：键名多为帧时间/贴图槽位，不做未知键校验
        else -> null
    }

    private fun knownKeysFor(bucket: String): Set<String> = when (bucket) {
        "core" -> coreKeys
        "graphics" -> graphicsKeys
        "movement" -> movementKeys
        "attack" -> attackKeys
        "ai" -> aiKeys
        "turret" -> turretKeys
        "projectile" -> projectileKeys
        "effect" -> effectKeys
        "leg" -> legKeys
        "action" -> actionKeys
        "resource" -> resourceKeys
        "canBuild" -> canBuildKeys
        "attachment" -> attachmentKeys
        else -> emptySet()
    }

    // ======================================================================
    // 类型 / 枚举 / 颜色 / 引用分类键
    // ======================================================================

    /** 布尔键（源码用 `iniFile.getBoolean(...)` 读取；非 true/false/1/0 时原版抛异常 → ERROR）。 */
    private val booleanKeys = setOf(
        "isbio", "isbug", "ispickablestartingunit", "startfallingwhenstartingunit", "stayneutral", "createneutral",
        "allowcapturewhenneutralbyai", "createonneutralteam", "whileneutraltransportanyteam", "whileneutralconverttotransportedteam",
        "converttoneutralifnottransporting", "createonaggressiveteam", "showineditor", "startshieldatzero", "startenergyatzero",
        "energyneedstorechargetofull", "experimental", "islocked", "islockedifgamemodenonuke", "switchpricewithstreamingcost",
        "disabledeathonzerohp", "explodeondeath", "nukeondeath", "nukeondeathdisablewhennonuke", "isbuilder", "isbuilding",
        "ignoreinunitcapcalculation", "placeonlyonrespool", "isunrepairableunit", "isunselectable", "isunselectableastarget",
        "cannotbedirectlyattacked", "cannotbedamaged", "showonminimap", "showonminimaptoenemies", "cannotbegivenordersbyplayer",
        "canrepairbuildings", "canrepairunits", "autorepair", "autotriggercheckwhilenotbuilt", "disableallunitcollisions",
        "hidescorchmark", "canreclaimresources", "transportunitsblockairandwaterunits",
        "transportunitsblockothertransports", "transportunitsaddunloadoption", "transportunitsonteamchangekeepcurrentteam",
        "isvisibletoenemies", "teamcolorsusehue", "imagesmoothing", "imagesmoothingwhenzoomedin", "imagebackalwaysusefullimage",
        "imageshadowframes", "teamcolorsonturret", "imagefloatingpointsize", "lockbodyrotationwithmainturret",
        "lockshadowrotationwithmainturret", "locklegrotationwithmainturret", "splasteffect", "dusteffect", "splasteffectreverse",
        "dusteffectreverse", "movementeffectreverseflipeffects", "showhealthbar", "showhealthbarchanges", "showenergybar",
        "showshotdelaybar", "showtransportbar", "showshieldbar", "showqueuebar", "showselectionindicator", "disablelowhpfire",
        "disablelowhpsmoke", "ignoremoveorders", "moveslidingmode", "moveignoringbody", "joinsgroupformations", "slowdeathfall",
        "slowdeathfallsmoke", "disablepassivetargeting", "stoptargetingafterfiring", "turretmultitargeting", "ismelee",
        "turretrotatewithbody", "canattack", "canshoot", "slave", "ismainnanoturret", "canplayercancel", "alwayssinglepress",
        "allowmultipleinqueue", "highpriorityqueue", "onlyoneunitatatime", "isalsoviewablebyenemies", "isalsoviewablebyallies",
        "unitshowninuiwithhpbar", "unitshowninuiwithprogressbar", "displayremainingstockpile", "buildspeedignorefactoryspeedmodifiers",
        "whenbuildingcannotmove", "whenbuildingrotatetoorbackwards", "whenbuildingrotatetoaimatactiontarget",
        "converttokeepcurrenttags", "forcenano", "showrangeuiguide", "friendlyfire", "flameweapon", "instant", "nukeweapon",
        "invisible", "alwaysvisibleinfog", "disableleadtargeting", "movewithparent", "teleportsource", "shouldrevealfog",
        "isfixedfiring", "dieonattack", "removeonattack",
        // 投射物布尔键（CustomProjectileTemplate.java 各 getBoolean 读取项）；ini 键 areaDamageNoFalloff（字段 fullSplashDamage）
        "targetground", "areahitairandlandatsametime", "areahitunderwateralways", "areadamagenofalloff",
        "arearadiusfromedge", "interceptprojectileremovetargetlifeonly", "instantreuse",
        "instantreuseacrossturrets", "instantreusealsochangeturretaim", "largehiteffect", "hitsound",
        "drawunderunits", "explodeonendoflife",
        // 效果节布尔键（EffectTemplate.java 各 getBoolean 读取项）
        "shadow", "drawunderunits", "attachedtounit", "liveafterattacheddies", "atmospheric", "physics",
        "animateframepingpong", "animateframelooping", "beamimagestartrotated", "beamimageendrotated"
    )

    /** 颜色键（源码用 `iniFile.getColorAsInt(...)`，非法颜色原版抛异常 → ERROR）。 */
    private val colorKeys = setOf("shootlight", "iconextracolor", "color", "lightcolor", "displaycolor")

    /** 引用：单位名（可解析到当前项目或原版/其他模组）。未解析到 → WARNING（UnitTypeReference 运行期再解析）。 */
    private val unitRefKeys = setOf(
        "convertto", "whenbuildingtemporarilyconvertto", "guibuildunit", "aiconsidersameasbuilding", "unitshowninui",
        "descriptionaddfromunit", "descriptionaddunitstats", "textaddunitname", "spawnunit", "spawnunits", "produceunits",
        "unitsspawnedondeath", "addunitsintotransport", "upgradedfrom",
        "overrideandreplace"
    )

    /**
     * canBuild_*_name 特判的内置动作 id（Parser:659 setRally / :676 reclaim / :693 repair）：
     * 这些 stringId 在原版不解析为单位类型，仅 else 分支（:708-716）才按单位名查 UnitTypeEnum。
     */
    private val canBuildBuiltinActionIds = setOf("setrally", "reclaim", "repair")

    /**
     * 引用：炮塔名（解析到本文件 [turret_*] 节）。
     * 注：setMainTurretAs / fireTurretXAtSelfOnDeath / whenBuilding_rotateTo_rotateTurretX / fireTurretXAtGround
     * 在原版解析期缺失即 throw（Parser 2197/2273/2829/2889 行），已在 checkCrossSection 按 ERROR 校验，
     * 不在此走通用 WARNING 路径。
     */
    private val turretRefKeys = emptySet<String>()

    /** 引用：投射物名（projectile/altProjectile 由 checkTurretProjectileRef 按 ERROR 校验）。 */
    private val projectileRefKeys = emptySet<String>()

    /** 引用：动作节名（解析到本文件 [action_*]/[hiddenAction_*] 后缀或动作 id）。 */
    private val actionRefKeys = setOf("alsotriggeraction", "alsoqueueaction", "alsotriggerorqueueactionwithtarget")

    /** 图片键（源码用 loadTexture/cacheTexture 读取；找不到原版回退默认/空贴图 → WARNING）。 */
    private val imageKeys = setOf(
        "image", "imageback", "imagewreak", "imageturret", "imageshadow", "imageshield", "iconbuild", "iconzoomedout",
        "iconimage", "iconextraimage", "beamimage", "beamimagestart", "beamimageend", "imagefoot", "imagefootshadow",
        "imageleg", "imageend", "imageendshadow", "imagemiddleteamcolors", "chargeeffectimage"
    )

    /** 逻辑表达式键（源码用 `getLogicBoolean(...)` 读取，允许表达式，不做布尔/数值/枚举字面量校验）。 */
    private val logicBooleanKeys = setOf(
        "autotrigger", "autotriggeronevent", "requireconditional", "isactive", "isvisible", "invisible", "canattackcondition",
        "canattackflyingunits", "canattacklandunits", "canattackunderwaterunits", "canattacknottouchingwaterunits",
        "altprojectilecondition", "islocked", "islockedalt", "islockedalt2", "isguiblinking", "iconextraisvisible",
        "generationactive"
    )

    // ======================================================================
    // 数值规则。
    // 源码 `IniFile.getInt/getFloat/getIntStrict/getShort/getTime` 在解析失败时抛 RuntimeException
    // （IniFile.java 622-667），因此非数字 → ERROR（numeric-invalid）。
    // 下限/整数要求只照搬源码真正 `throw` 的范围（见 numericRules 内注释行号）；
    // 源码没有下限的键（energyRegen/targetHeight/pos/frame/...）一律不设下限，负值/0 放行。
    // ======================================================================

    /** 源码按数值解析（getInt/getFloat/getShort/getTime）的键；仅校验可解析为数字，不设范围。 */
    private val numericParseKeys = setOf(
        "maxhp", "maxshield", "radius", "displayradius", "uitargetradius", "movespeed", "maxturnspeed",
        "turnacceleration", "moveaccelerationspeed", "movedecelerationspeed", "maxattackrange", "shootdelay",
        "turretsize", "turretturnspeed", "life", "speed", "directdamage", "imagescale", "turretimagescale",
        "totalframes", "framewidth", "frameheight", "frame", "animationmovingstart", "animationmovingend",
        "animationmovingspeed", "maxtransportingunits", "techlevel", "mass", "targetheight", "heightchangerate",
        "energyregen", "shieldregen", "armour", "delay", "warmup", "turnspeed", "limitingrange",
        "limitingminrange", "arearadius", "drawsize", "pos", "autotriggercooldowntime", "generationdelay",
        "moveyaxisscaling", "strictlevel", "techlevel", "aiupgradepriority",
        "autotriggeroneventrecursionlimit", "teamcolorratio", "teamcolorratiosourceratio", "wobblefrequency",
        "autotargetingondeadtargetrange", "retargetinginflightsearchrange", "recommendedineachbasenum",
        "maxeachbase"
    )

    /** 仅收录源码真正做了范围/整数校验的键；`min = NEG_INF` 表示源码无下限。 */
    private val numericRules: Map<String, NumericRule> = mapOf(
        // getIntStrict（CustomUnitConfigParser.java:1695）；源码无下限 → int 校验，不设下限
        "radius" to NumericRule(min = Double.NEGATIVE_INFINITY, int = true, label = "碰撞半径"),
        // getIntStrict（1488 行）；源码无下限 → int
        "mass" to NumericRule(min = Double.NEGATIVE_INFINITY, int = true, label = "质量"),
        // getInt（1504 行）；源码无下限 → int
        "techlevel" to NumericRule(min = Double.NEGATIVE_INFINITY, int = true, label = "科技等级"),
        // getShort（CustomProjectileTemplate.java:79）；帧编号 0 合法，源码无下限 → int
        "frame" to NumericRule(min = Double.NEGATIVE_INFINITY, int = true, label = "帧编号"),
        // getInt（1308/1309 行）；默认 -1，源码无下限 → int
        "framewidth" to NumericRule(min = Double.NEGATIVE_INFINITY, int = true, label = "帧宽度"),
        "frameheight" to NumericRule(min = Double.NEGATIVE_INFINITY, int = true, label = "帧高度"),
        // total_frames：getInt 且源码 <1 抛 ConfigParseException（1305-1306 行）→ 下限 1，int
        "totalframes" to NumericRule(min = 1.0, int = true, label = "总帧数"),
        // maxTransportingUnits：源码 <0 抛 RuntimeException（1819 行）→ 下限 0，int
        "maxtransportingunits" to NumericRule(min = 0.0, int = true, label = "最大搭载单位数"),
        // autoTriggerCooldownTime：源码 <0 抛 RuntimeException（1478 行）→ 下限 0
        "autotriggercooldowntime" to NumericRule(min = 0.0, int = false, label = "动作冷却时间"),
        // generation_delay：源码 <0 抛 RuntimeException（1524 行）→ 下限 0
        "generationdelay" to NumericRule(min = 0.0, int = false, label = "生成延迟"),
        // moveYAxisScaling：源码必须 >0（1977 行）→ 排他下限 0
        "moveyaxisscaling" to NumericRule(min = 0.0, exclusiveMin = true, int = false, label = "Y 轴缩放"),
        // strictLevel：源码 <0 抛异常（1204 行）；上限 1 见 numericUpperBounds
        "strictlevel" to NumericRule(min = 0.0, int = true, label = "严格级别"),
        // techLevel：源码 <1 抛异常（1509 行）；上限 3 见 numericUpperBounds
        "techlevel" to NumericRule(min = 1.0, int = true, label = "科技等级"),
        // autoTriggerOnEventRecursionLimit：源码 <0 抛 ConfigParseException（2965 行）；上限 50 见 numericUpperBounds
        "autotriggeroneventrecursionlimit" to NumericRule(min = 0.0, int = true, label = "事件递归上限"),
        // wobbleFrequency：源码 <=0 抛 RuntimeException（CPT:165 行）→ 排他下限 0
        "wobblefrequency" to NumericRule(min = 0.0, exclusiveMin = true, int = false, label = "摆动频率"),
        // teamColorRatio：源码 <0 或 >1 抛 RuntimeException（CPT:212；EffectTemplate:429）→ 0..1
        "teamcolorratio" to NumericRule(min = 0.0, int = false, label = "队伍配色比例"),
        // teamColorRatio_sourceRatio：源码 <0 或 >1 抛 RuntimeException（CPT:216）→ 0..1
        "teamcolorratiosourceratio" to NumericRule(min = 0.0, int = false, label = "队伍配色来源比例")
    )

    /**
     * 数值上限规则（源码真正 throw 出的上界；NumericRule 无 max 字段，单独建表）。
     * 值为 (上限, 标签)；达到/超过上限按 numeric-range 报错。
     */
    private val numericUpperBounds: Map<String, Pair<Double, String>> = mapOf(
        // strictLevel：源码 >1 抛 ConfigParseException（1207 行）
        "strictlevel" to (1.0 to "严格级别"),
        // techLevel：源码 >3 抛 RuntimeException（1506 行）
        "techlevel" to (3.0 to "科技等级"),
        // autoTriggerCooldownTime：源码 >120 tick（2 秒）抛异常（1481 行）
        "autotriggercooldowntime" to (120.0 to "动作冷却时间"),
        // autoTargetingOnDeadTargetRange / retargetingInFlightSearchRange：>1500 抛异常（CPT:204/207）
        "autotargetingondeadtargetrange" to (1500.0 to "死亡目标自动索敌范围"),
        "retargetinginflightsearchrange" to (1500.0 to "飞行中重定位搜索范围"),
        // autoTriggerOnEventRecursionLimit：源码 >50 抛异常（2967 行；报错文案写 100，实际判断门限为 >50）
        "autotriggeroneventrecursionlimit" to (50.0 to "事件递归上限"),
        // teamColorRatio / teamColorRatio_sourceRatio：源码 >1 抛异常（CPT:212/216；EffectTemplate:429）
        "teamcolorratio" to (1.0 to "队伍配色比例"),
        "teamcolorratiosourceratio" to (1.0 to "队伍配色来源比例")
    )

    /** 仅记录「未模拟」的动作/媒体键（内置模拟器内核不执行，但不代表原版无法加载）。 */
    private val unsupportedKeys = linkedMapOf(
        "spawnunit" to "spawnUnit 生成单位",
        "spawnunits" to "spawnUnits 批量生成单位",
        "addwaypoint" to "addWaypoint 添加路径点",
        "setunitmemory" to "setUnitMemory 单位内存写入",
        "updateunitmemory" to "updateUnitMemory 单位内存更新",
        "clearunitmemory" to "clearUnitMemory 单位内存清除",
        "setunitstats" to "setUnitStats 修改单位属性",
        "teleportto" to "teleport 传送",
        "convertto" to "convertTo 单位变形",
        "addglobalresource" to "addGlobalResource 全局资源操作",
        "setglobalresource" to "setGlobalResource 全局资源设置",
        "setteam" to "setTeam 切换阵营",
        "setunittarget" to "setUnitTarget 设置攻击目标",
        "addactioncooldown" to "addActionCooldown 动作冷却",
        "alsotriggeraction" to "alsoTriggerAction 联动触发",
        "fireturretxatground" to "fireTurretXAtGround 指定炮塔对地射击"
    )

    private val mediaKeys = setOf(
        "shoot_sound", "move_sound", "death_sound", "spawn_sound", "shoot_flame",
        "shootsound", "soundondeath", "soundonattackorder", "soundonmoveorder", "soundonnewselection",
        "playsoundatunit", "playsoundglobally", "playsoundtoplayer", "playsoundtoplayeronqueue", "hitsound"
    ).map { it.replace("_", "") }.toSet()

    /** 内存变量类型。来源：`custom/logicBooleans/VariableScope.java` getUserType(...)。 */
    private val memoryTypes = setOf(
        "number", "boolean", "string", "unit", "bool", "float", "text",
        "number[]", "float[]", "bool[]", "boolean[]", "unit[]", "string[]", "text[]"
    )

    // ======================================================================
    // 公开入口
    // ======================================================================

    /** 校验当前项目文档（兼容旧调用）。 */
    fun validate(index: ProjectIndex): ValidationReport = validateDoc(index, index.currentDoc)

    /**
     * 逐个校验当前项目全部非原版文档 + 当前文档。
     * 返回 Map：键为文档绝对路径，值为该文档的验证报告。
     * 说明：原版模板基底的解析依赖线路 L 的 `ProjectIndex` 原版索引；当前仅基于现有公开 API，
     * 若某单位引用只能在原版资产中找到，会出 WARNING 而非 ERROR。
     */
    fun validateAll(index: ProjectIndex): Map<String, ValidationReport> {
        val out = LinkedHashMap<String, ValidationReport>()
        val docs = LinkedHashMap<String, IniDocument>()
        docs[index.currentDoc.file.absolutePath] = index.currentDoc
        for (d in index.documents) docs[d.file.absolutePath] = d
        for ((path, doc) in docs) {
            out[path] = validateDoc(index, doc)
        }
        return out
    }

    // ======================================================================
    // 单文档校验
    // ======================================================================

    private fun validateDoc(index: ProjectIndex, doc: IniDocument): ValidationReport {
        val start = System.currentTimeMillis()
        val path = doc.file.absolutePath
        val issues = mutableListOf<ValidationIssue>()
        val unsupported = mutableListOf<ValidationIssue>()

        fun add(sev: IssueSeverity, line: Int, section: String, msg: String, rule: String, targetPath: String = path) {
            issues.add(ValidationIssue(sev, targetPath, line, section, msg, rule))
        }

        issues.addAll(doc.syntaxIssues)

        // 重复节 / 重复键
        val seenSections = mutableMapOf<String, Int>()
        for (s in doc.sections) {
            val firstLine = seenSections[s.name]
            if (firstLine != null) {
                add(IssueSeverity.WARNING, s.line, s.rawName, "重复的节 [${s.rawName}]（第一次出现在第 $firstLine 行），后面的同名节会覆盖前面的值", "duplicate-section")
            } else seenSections[s.name] = s.line
            // 源码 Parser 2427-2429：hiddenAction_/canBuild_ 前缀重复键直接 throw RuntimeException → ERROR；
            // 其余重复键仅日志警告，strictLevel>=1 才转 ConfigParseException（2432-2434）。
            val dupIsStrict = s.name.startsWith("hiddenAction_", true) || s.name.startsWith("canBuild_", true)
            val seenKeys = mutableMapOf<String, Int>()
            for (p in s.props) {
                val first = seenKeys[p.key]
                if (first != null) {
                    val sev = if (dupIsStrict) IssueSeverity.ERROR else IssueSeverity.WARNING
                    add(sev, p.line, s.rawName, "节内重复属性 ${p.rawKey}（第一次出现在第 $first 行），后者覆盖前者", "duplicate-key")
                } else seenKeys[p.key] = p.line
            }
        }

        // copyFrom 目标与循环引用
        checkCopyFrom(index, doc, issues)

        // 合并继承链，后续检查合并后的必要配置
        val merged = mergeInherited(index, doc, mutableSetOf(), mutableListOf())
        // 模板（dont_load: true）不会作为独立单位被游戏加载，原版模板里可以出现不存在的占位图片名
        val isTemplate = merged["core"]?.get("dontload")?.equals("true", ignoreCase = true) == true ||
            merged["core"]?.get("dont_load")?.equals("true", ignoreCase = true) == true

        // 本文件可解析到的动作名（节后缀 + 动作 id）与投射物名；动作名跨文件共用，故从全部已加载文档收集
        val actionNames = mutableSetOf<String>()
        val actionIds = mutableSetOf<String>()
        val projectileNames = mutableSetOf<String>()
        for (d in index.allDocs) {
            for (s in d.sections) {
                when {
                    s.name.startsWith("action_", true) || s.name.startsWith("hiddenAction_", true) -> {
                        val suffix = if (s.name.startsWith("action_", true)) s.name.substring("action_".length)
                        else s.name.substring("hiddenaction_".length)
                        actionNames.add(suffix.lowercase(Locale.ROOT))
                        s.prop("id")?.value?.trim()?.trim('"', '\'')?.let { id -> actionIds.add(id.lowercase(Locale.ROOT)) }
                    }
                    s.name.startsWith("projectile_", true) -> projectileNames.add(s.name.substring("projectile_".length).lowercase(Locale.ROOT))
                }
            }
        }

        // 全部文档的 core `name:` 字段名（单位引用除文件名/路径外也按 name 匹配，覆盖驼峰命名）
        val coreNames = mutableSetOf<String>()
        for (d in index.allDocs) {
            d.section("core")?.value("name")?.trim()?.lowercase(Locale.ROOT)?.let { if (it.isNotEmpty()) coreNames.add(it) }
        }

        // 已声明的内存变量名（含 copyFrom 继承链：沿父模板链直接扫描原始 prop，避免合并键归一化丢 @memory）。
        // 来源：VariableScope.defineVariablesRaw 290-301（逗号分隔「type name」，类型在前、名称在后）；
        // CustomUnitConfigParser 1258-1270（@memory 键：名称在前、冒号后类型）。
        val declaredMemoryAll = collectDeclaredMemoryNames(doc, index)
        val declaredMemory = declaredMemoryAll.toSet()
        val declaredMemoryTypes = collectDeclaredMemoryTypes(doc, index)

        val reportedUnsupported = mutableMapOf<String, Int>()

        for (s in doc.sections) {
            val bucket = bucketFor(s.name)
            val knownKeys = if (bucket != null) knownKeysFor(bucket) else emptySet()
            for (p in s.props) {
                // 词典已还原的中文键（如 质量→mass）按英文键分类；词典未命中则保留原文并由
                // cjkUnmapped 跳过未知键/类型误报。
                val key = if (hasCjk(p.rawKey)) normalizeIniKey(backKey(p.rawKey)) else p.key
                val value = p.value
                val sec = s.rawName
                // 词典未还原的中文原文：跳过数值/布尔/枚举/颜色等硬性类型报错（翻译由加载器在喂引擎前完成），
                // 结构/引用类检查不受影响。
                val cjkUnmapped = isUnmappedCjkKey(p.rawKey)

                // ---- 数值校验（源码解析失败抛异常 → ERROR；范围/整数只按源码 throw 校验）----
                if (key in numericParseKeys || numericRules.containsKey(key)) {
                    val rule = numericRules[key]
                    if (!containsLogicPlaceholder(value) && !cjkUnmapped) {
                        val d = parseValidatorNumber(value)
                        if (d == null) {
                            add(IssueSeverity.ERROR, p.line, sec, "${p.rawKey}（${rule?.label ?: "数值"}）应为数字，当前为「${value.take(40)}」", "numeric-invalid")
                        } else if (rule != null && rule.int && d != d.toInt().toDouble()) {
                            add(IssueSeverity.ERROR, p.line, sec, "${p.rawKey}（${rule.label}）应为整数，当前为「$value」", "numeric-int")
                        } else if (rule != null && rule.min.isFinite() &&
                            ((rule.exclusiveMin && d <= rule.min) || (!rule.exclusiveMin && d < rule.min))
                        ) {
                            add(IssueSeverity.ERROR, p.line, sec, "${p.rawKey}（${rule.label}）取值不合理：$value", "numeric-range")
                        } else if (numericUpperBounds[key] != null && d > numericUpperBounds[key]!!.first) {
                            val (max, label) = numericUpperBounds[key]!!
                            add(IssueSeverity.ERROR, p.line, sec, "${p.rawKey}（$label）取值不合理：$value（上限 ${max.toInt()}）", "numeric-range")
                        } else if (key == "aiupgradepriority" && d != -1.0 && (d < 0.0 || d > 1.0)) {
                            add(IssueSeverity.ERROR, p.line, sec, "${p.rawKey}（AI 升级优先级）必须为 -1（默认）或 0~1，当前为「$value」", "numeric-range")
                        }
                    }
                }

                // ---- 事件名校验 ----
                if (key == "autotriggeronevent") {
                    validateEvents(value, p.line, sec, p.rawKey) { sev, msg, rule -> add(sev, p.line, sec, msg, rule) }
                    if (!parenBalanceOk(value)) {
                        add(IssueSeverity.ERROR, p.line, sec, "autoTriggerOnEvent 表达式括号未配对：${value.take(60)}", "logic-paren")
                    }
                }

                // ---- 纯布尔键 ----
                if (key in booleanKeys && !isPlaceholderValue(value) && key !in logicBooleanKeys && !cjkUnmapped) {
                    val v = value.trim().lowercase(Locale.ROOT)
                    // 源码 CPT:61-69：friendlyFire 先匹配字面量 "only-ignoreEnemy"，成立则置 onlyIgnoreEnemy=true，不走布尔解析
                    val friendlyFireSpecial = key == "friendlyfire" && v == "only-ignoreenemy"
                    if (!friendlyFireSpecial && v !in setOf("true", "false", "1", "0")) {
                        add(IssueSeverity.ERROR, p.line, sec, "${p.rawKey} 应为 true/false（或 1/0），当前为「$value」", "boolean-invalid")
                    }
                }

                // ---- 颜色键 ----
                if (key in colorKeys && !isPlaceholderValue(value) && !cjkUnmapped) {
                    if (!isColorValue(value.trim())) {
                        add(IssueSeverity.ERROR, p.line, sec, "${p.rawKey} 不是合法颜色值：「$value」（支持 #RRGGBB / #AARRGGBB / 0x...）", "color-invalid")
                    }
                }

                // ---- 枚举键 ----
                if (!cjkUnmapped) when (key) {
                    "movementtype" -> if (!isPlaceholderValue(value)) {
                        val mv = value.trim().uppercase(Locale.ROOT)
                        if (mv !in movementTypes) {
                            // 源码 Parser:1883 UnitMovementType.fromString 未匹配抛 IllegalArgumentException → ERROR
                            add(IssueSeverity.ERROR, p.line, sec, "movementType「$value」不在源码枚举内（可选：${movementTypes.joinToString("/")}）", "movement-type-unknown")
                        }
                    }
                    "attackmovement" -> if (!isPlaceholderValue(value)) {
                        val av = value.trim().lowercase(Locale.ROOT)
                        if (av !in attackMovementTypes) {
                            add(IssueSeverity.WARNING, p.line, sec, "attackMovement「$value」不在源码枚举内（可选：${attackMovementTypes.joinToString("/")}）", "attack-movement-unknown")
                        }
                    }
                    "landonground" -> if (!isPlaceholderValue(value)) {
                        val lv = value.trim().lowercase(Locale.ROOT)
                        if (lv !in landOnGroundValues) {
                            add(IssueSeverity.ERROR, p.line, sec, "landOnGround「$value」不合法（可选：true/false/onlyIdle）", "enum-invalid")
                        }
                    }
                    "teamcoloringmode" -> if (!isPlaceholderValue(value)) {
                        val tv = value.trim().lowercase(Locale.ROOT)
                        if (tv !in teamColoringModes) {
                            add(IssueSeverity.ERROR, p.line, sec, "teamColoringMode「$value」不合法（可选：pureGreen/hueAdd/hueShift/disabled）", "enum-invalid")
                        }
                    }
                    "drawlayer" -> if (!isPlaceholderValue(value)) {
                        // 源码 Parser 1561-1577 用 String.equals（大小写敏感），未匹配抛 RuntimeException
                        val dv = value.trim()
                        if (dv !in drawLayers) {
                            add(IssueSeverity.ERROR, p.line, sec, "drawLayer「$value」不合法（可选：${drawLayers.joinToString("/")}）", "enum-invalid")
                        }
                    }
                    "explodetypeondeath" -> if (!isPlaceholderValue(value)) {
                        val ev = value.trim().lowercase(Locale.ROOT)
                        if (ev !in explodeTypes) {
                            add(IssueSeverity.ERROR, p.line, sec, "explodeTypeOnDeath「$value」不合法（可选：${explodeTypes.joinToString("/")}）", "enum-invalid")
                        }
                    }
                    "onnewmapspawn" -> if (!isPlaceholderValue(value)) {
                        // 原版 IniFile.parseEnum 按 Enum.name().equalsIgnoreCase 精确匹配（含下划线，大小写不敏感）
                        val sv = value.trim()
                        if (spawnPointTypes.none { it.equals(sv, ignoreCase = true) }) {
                            add(IssueSeverity.ERROR, p.line, sec, "onNewMapSpawn「$value」不合法（可选：${spawnPointTypes.joinToString("/")}）", "enum-invalid")
                        }
                    }
                    "autotriggercheckrate" -> if (!isPlaceholderValue(value)) {
                        val uv = value.trim().lowercase(Locale.ROOT)
                        if (uv !in updateFrequencies) {
                            add(IssueSeverity.ERROR, p.line, sec, "autoTriggerCheckRate「$value」不合法（可选：everyFrame/every4Frames/every8Frames）", "enum-invalid")
                        }
                    }
                    // 效果节枚举（仅在 [effect_*] 节内校验；投射物节的同名/数值键不在此列）
                    "blendmode" -> if (bucket == "effect" && !isPlaceholderValue(value)) {
                        if (value.trim().lowercase(Locale.ROOT) !in effectBlendModes) {
                            add(IssueSeverity.ERROR, p.line, sec, "blendMode「$value」不合法（可选：alpha/additive）", "enum-invalid")
                        }
                    }
                    "imageanchor" -> if (bucket == "effect" && !isPlaceholderValue(value)) {
                        if (value.trim().lowercase(Locale.ROOT) !in effectImageAnchors) {
                            add(IssueSeverity.ERROR, p.line, sec, "imageAnchor「$value」不合法（可选：top/center/bottom）", "enum-invalid")
                        }
                    }
                    "drawtype" -> if (bucket == "effect" && !isPlaceholderValue(value)) {
                        if (value.trim().lowercase(Locale.ROOT) !in effectDrawTypes) {
                            add(IssueSeverity.ERROR, p.line, sec, "drawType「$value」不合法（可选：normal/displacement）", "enum-invalid")
                        }
                    }
                    "priority" -> if (bucket == "effect" && !isPlaceholderValue(value)) {
                        if (value.trim().lowercase(Locale.ROOT) !in effectPriorities) {
                            add(IssueSeverity.ERROR, p.line, sec, "priority「$value」不合法（可选：${effectPriorities.joinToString("/")}）", "enum-invalid")
                        }
                    }
                }

                // ---- 空 autoTrigger / requireConditional ----
                if ((key == "autotrigger" || key == "requireconditional") && value.isBlank()) {
                    add(IssueSeverity.WARNING, p.line, sec, "条件表达式为空：${p.rawKey}", "autotrigger-empty")
                }

                // ---- 逻辑表达式校验 ----
                if (key in logicBooleanKeys && value.isNotBlank()) {
                    if (!parenBalanceOk(value)) {
                        add(IssueSeverity.ERROR, p.line, sec, "逻辑表达式圆括号未配对：${value.take(60)}", "logic-paren")
                    }
                    if (!braceBalanceOk(value)) {
                        add(IssueSeverity.ERROR, p.line, sec, "逻辑表达式花括号未配对：${value.take(60)}", "logic-brace")
                    }
                    if (!quoteBalanceOk(value)) {
                        add(IssueSeverity.ERROR, p.line, sec, "逻辑表达式引号未闭合：${value.take(60)}", "logic-quote")
                    }
                    // autotriggeronevent 的值是事件列表（由 validateEvents 校验），不是布尔表达式，
                    // 不参与 self./裸函数名校验，避免把事件名误判为未知函数。
                    if (key != "autotriggeronevent") {
    
                        validateLogicFunctionArgs(value, p.line, sec, p.rawKey) { sev, msg, rule -> add(sev, p.line, sec, msg, rule) }
                        checkMemoryReferencesInExpression(declaredMemory, value, p.line, sec, p.rawKey) { sev, msg, rule -> add(sev, p.line, sec, msg, rule) }
                    }
                }

                // ---- 写内存动作：目标内存名必须已声明 ----
                if (key in memoryWriteActionKeys) {
                    checkMemoryWriteTarget(declaredMemory, value, p.line, sec, p.rawKey) { sev, msg, rule -> add(sev, p.line, sec, msg, rule) }
                }

                // ---- 引用校验：动作 / 单位 / 炮塔 / 投射物 ----
                if (key in actionRefKeys) {
                    checkActionRefs(value, actionNames, actionIds) { sev, msg, rule -> add(sev, p.line, sec, msg, rule) }
                }
                if (key in unitRefKeys || Regex("""^(builtfrom|canbuild)\d*name$""").matches(key)) {
                    // 源码 throw 的三类：upgradedFrom(617)、canBuild 目标(716)、overrideAndReplace(833)；其余引用保持 WARNING
                    val strictRef = key == "upgradedfrom" || key == "overrideandreplace" ||
                        Regex("""^(builtfrom|canbuild)\d*name$""").matches(key)
                    // canBuild 特判内置动作 id（setRally/reclaim/repair）不算单位引用；builtFrom 引用仍按单位解析。
                    val skipBuiltinActions = Regex("""^canbuild\d*name$""").matches(key)
                    // 单位引用按「未翻译原文值」校验：翻译层会把中文单位名（如 陆地→LAND）改写掉，导致误报找不到单位。
                    val unitRefRaw = p.rawValue.trim().ifEmpty { value }
                    checkUnitRefs(index, coreNames, unitRefRaw, strictRef, skipBuiltinActions) { sev, msg, rule -> add(sev, p.line, sec, msg, rule) }
                }
                if (key in turretRefKeys) {
                    // 源码 CustomUnitConfigParser.java:2105-2112：未声明任何 [turret*] 节时自动补一个名为 "1" 的默认炮塔
                    val hasTurretSection = doc.sections.any { it.name.equals("turret", true) || it.name.startsWith("turret_", true) }
                    val turretNames = doc.sections.map { it.name } + if (hasTurretSection) emptyList() else listOf("1")
                    checkNamedRefs(value, turretNames, "turret", "turret-ref-missing") { sev, msg, rule -> add(sev, p.line, sec, msg, rule) }
                }
                if (key in projectileRefKeys) {
                    checkNamedRefs(value, projectileNames.map { "projectile_$it" }, "projectile", "turret-projectile-missing") { sev, msg, rule -> add(sev, p.line, sec, msg, rule) }
                }

                // ---- @memory 格式 / 类型 / 重复声明 ----
                if (p.rawKey.startsWith("@memory")) {
                    // 源码 CustomUnitConfigParser 1268：@memory 值含逗号抛 ConfigParseException（单变量声明）→ ERROR。
                    if (value.contains(',')) {
                        add(IssueSeverity.ERROR, p.line, sec, "@memory 每个键只能声明一个变量（源码 1268 行）：「$value」", "memory-format")
                    }
                    val typeToken = value.substringAfter(':', value).trim().substringBefore(' ').lowercase(Locale.ROOT)
                    if (typeToken.isEmpty()) {
                        add(IssueSeverity.WARNING, p.line, sec, "@memory 格式应为「名字: 类型」，当前为「$value」", "memory-format")
                    } else if (typeToken !in memoryTypes) {
                        add(IssueSeverity.WARNING, p.line, sec, "@memory 类型「$typeToken」未识别（常见：number/boolean/string/unit/文本，及对应数组形式）", "memory-type")
                    }
                    val memName = p.rawKey.substringAfter("@memory").trim().substringBefore(':').trim().lowercase(Locale.ROOT)
                    // 源码 VariableScope.addSingleDefine 271-289：同名同类型直接放行；仅同名不同类型抛 RuntimeException。
                    val declaredTypes = declaredMemoryTypes[memName].orEmpty()
                    if (memName.isNotEmpty() && typeToken.isNotEmpty() && (declaredTypes - typeToken).isNotEmpty()) {
                        add(IssueSeverity.ERROR, p.line, sec, "@memory 变量「$memName」重复声明且类型不同（已声明 ${(declaredTypes - typeToken).joinToString("/")}，当前 $typeToken；源码 VariableScope 283-289 行）", "memory-type-conflict")
                    }
                }

                // ---- 图片存在性（SHADOW:/CORE:/SHARED: 等前缀由 ProjectIndex.hasProjectAsset 兜底，依赖线路 L 语义）----
                if (key in imageKeys && !isTexturePlaceholder(value)) {
                    if (!isTemplate && !index.hasProjectAsset(value, doc.file)) {
                        add(IssueSeverity.WARNING, p.line, sec, "${p.rawKey} 指向的图片未找到：$value（相对项目根/单位目录找不到，CORE:/SHARED:/SHADOW: 由内置原版资源兜底）", "image-missing")
                    }
                }

                // ---- hiddenAction 节写 isVisible：源码 Parser 2746 行 throw RuntimeException → ERROR ----
                if (s.name.startsWith("hiddenAction", true) && key == "isvisible") {
                    add(IssueSeverity.ERROR, p.line, sec, "hiddenAction 节写 isVisible 无效（该节定义上就是隐藏动作，不会显示在面板）", "hidden-isvisible")
                }

                if (key == "addactioncooldownapplytoactions" && value.equals("true", true) &&
                    s.prop("addActionCooldownTime") == null) {
                    add(IssueSeverity.WARNING, p.line, sec, "启用了 addActionCooldownApplyToActions，但当前节没有 addActionCooldownTime", "action-cooldown")
                }
                if (key == "alsotriggeractionrepeat" && s.prop("alsoTriggerAction") == null) {
                    add(IssueSeverity.WARNING, p.line, sec, "设置了 alsoTriggerActionRepeat，但当前节没有 alsoTriggerAction", "also-trigger")
                }

                // ---- 未知键（源码 IniFile.checkForUnusedKeys 106/108 行 throw RuntimeException → ERROR）----
                // 豁免（IniFile.java:85/90/92）：template_ 整节；@define / @global 前缀键；值为字面量 IGNORE；
                // 词典未能还原的中文原文（加载器翻译前不硬性报错）。
                val isTemplateSection = s.name.startsWith("template_", true)
                val isDefineGlobal = p.rawKey.startsWith("@define", true) || p.rawKey.startsWith("@global", true)
                val valueIsIgnore = value.trim().equals("IGNORE", true)
                if (bucket != null && !isTemplateSection && !isDefineGlobal && !valueIsIgnore &&
                    !isUnmappedCjkKey(p.rawKey) && !isSpecialKey(p.rawKey, key) && key !in knownKeys &&
                    key !in mediaKeys && key !in unsupportedKeys) {
                    add(IssueSeverity.ERROR, p.line, sec, "未在源码解析表中的键「${p.rawKey}」（可能是拼写错误，或属于尚未被验证器收录的辅助类）", "unknown-key")
                }

                unsupportedKeys[key]?.let { label ->
                    if (reportedUnsupported[key] == null) {
                        reportedUnsupported[key] = p.line
                        unsupported.add(ValidationIssue(IssueSeverity.UNSUPPORTED, path, p.line, sec, "未模拟：$label（验证器可识别，但内置模拟内核不会执行该行为）", "unsupported-$key"))
                    }
                }
                if (key in mediaKeys) {
                    if (reportedUnsupported["media"] == null) {
                        reportedUnsupported["media"] = p.line
                        unsupported.add(ValidationIssue(IssueSeverity.UNSUPPORTED, path, p.line, sec, "未模拟：音效/火焰特效（$p.rawKey）", "unsupported-media"))
                    }
                }
            }
        }

        // 跨节一致性校验（重复节名 / 依赖引用 / 节间冲突 / 缺失必填项），依据原版解析期 throw 规则
        checkCrossSection(index, doc, merged, isTemplate, issues, path)

    // 图形动画参数一致性
    val g = merged["graphics"].orEmpty()
    val totalFrames = g["totalframes"]?.trim()?.toIntOrNull()
    val animStart = g["animationmovingstart"]?.trim()?.toIntOrNull()
    val animEnd = g["animationmovingend"]?.trim()?.toIntOrNull()
    if (totalFrames != null && totalFrames > 0) {
        if (animStart != null && (animStart < 0 || animStart >= totalFrames)) {
            add(IssueSeverity.WARNING, doc.section("graphics")?.prop("animation_moving_start")?.line ?: 1, "graphics", "animation_moving_start=$animStart 超出 total_frames=$totalFrames 范围", "anim-start-range")
        }
        if (animEnd != null && (animEnd < 0 || animEnd >= totalFrames)) {
            add(IssueSeverity.WARNING, doc.section("graphics")?.prop("animation_moving_end")?.line ?: 1, "graphics", "animation_moving_end=$animEnd 超出 total_frames=$totalFrames 范围", "anim-end-range")
        }
        if (animStart != null && animEnd != null && animStart > animEnd) {
            add(IssueSeverity.WARNING, doc.section("graphics")?.prop("animation_moving_start")?.line ?: 1, "graphics", "animation_moving_start=$animStart 大于 animation_moving_end=$animEnd，移动动画区间无效", "anim-range-order")
        }
    }

    // 炮塔投射物引用检查：依据 TurretConfig.java 472-492 行；继承自父模板的投射物由 mergeInherited 合并进 merged
    val projectileNamesMerged = merged.keys.filter { it.startsWith("projectile_") }
        .map { it.substring("projectile_".length) }.toSet()
    for (s in doc.sections) {
        if (!s.name.startsWith("turret_", true)) continue
        checkTurretProjectileRef(s, "projectile", projectileNamesMerged, "turret-projectile-missing") { sev, line, msg, rule -> add(sev, line, s.rawName, msg, rule) }
        checkTurretProjectileRef(s, "altProjectile", projectileNamesMerged, "turret-alt-projectile-missing") { sev, line, msg, rule -> add(sev, line, s.rawName, msg, rule) }
        // TurretConfig.java 493-495 行：配置了 altProjectile 但缺 altProjectileCondition → throw RuntimeException → ERROR
        val altProp = s.prop("altProjectile")
        val condProp = s.prop("altProjectileCondition")
        if (altProp != null && resolveProjectileRef(altProp.value) != null &&
            (condProp == null || condProp.value.isBlank())
        ) {
            add(IssueSeverity.ERROR, altProp.line, s.rawName, "配置了 altProjectile 但缺少 altProjectileCondition（原版要求二者同时给出）", "turret-alt-projectile-condition-missing")
        }
    }

    // 有攻击距离但无炮塔/投射物：源码无炮塔时补默认炮塔（CustomUnitConfigParser.java 2107-2114 行），仅 INFO
    val attackMerged = merged["attack"].orEmpty()
    val attackRange = parseEngineNumber(attackMerged["maxattackrange"])
    val hasTurret = merged.keys.any { it.startsWith("turret_") }
    val hasProjectile = projectileNamesMerged.isNotEmpty()
    val isMelee = attackMerged["ismelee"]?.equals("true", ignoreCase = true) == true
    if (attackRange != null && attackRange > 0 && !hasTurret && !hasProjectile && !isMelee) {
        add(IssueSeverity.INFO, doc.section("attack")?.prop("maxAttackRange")?.line ?: 1, "attack",
            "单位配置了攻击距离但当前（含继承）未定义炮塔或投射物，可能依赖父模板或默认炮塔", "attack-no-turret")
    }

    val sorted = issues.sortedWith(compareBy<ValidationIssue> { severityRank(it.severity) }.thenBy { it.line })
    return ValidationReport(
        issues = sorted,
        unsupported = unsupported.sortedBy { it.line },
        checkedFiles = index.documents.size + 1,
        durationMs = (System.currentTimeMillis() - start).coerceAtLeast(1)
    )
}

    // ======================================================================
    // 辅助校验
    // ======================================================================

    private fun severityRank(s: IssueSeverity): Int = when (s) {
        IssueSeverity.ERROR -> 0
        IssueSeverity.WARNING -> 1
        IssueSeverity.UNSUPPORTED -> 2
        IssueSeverity.INFO -> 3
    }

    private fun containsLogicPlaceholder(v: String): Boolean =
        v.contains("\$") || v.contains("%") || v.startsWith("if ") || v.startsWith("(") ||
            v.contains("self.") || v.contains("(")

    /** 值为占位表达式（$... / %... / 括号表达式）时跳过枚举与数值校验，避免误报。 */
    private fun isPlaceholderValue(v: String): Boolean {
        val t = v.trim()
        return t.isEmpty() || t.startsWith("$") || t.startsWith("%") || t.startsWith("(")
    }

    /**
     * 是否为特殊键（@ 前缀、copyFrom、内嵌 action、builtFrom、canBuild 前缀），不做未知键判定。
     * 注意：Kotlin `Regex.matches()` 要求整串匹配，前缀判断必须用 `startsWith`，不能用 matches。
     */
    private fun isSpecialKey(rawKey: String, normalized: String): Boolean {
        if (rawKey.startsWith("@")) return true
        if (normalized == "copyfrom") return true
        if (normalized.startsWith("action")) return true
        if (normalized.startsWith("builtfrom")) return true
        if (normalized.startsWith("canbuild")) return true
        return false
    }

    /** 颜色：#RGB/#RRGGBB/#AARRGGBB 或 0x...；NONE/空 由调用方跳过。 */
    private fun isColorValue(v: String): Boolean {
        val t = v.trim().trim('"', '\'')
        if (t.equals("none", true) || t.isEmpty()) return true
        return when {
            t.startsWith("#") -> t.substring(1).matches(Regex("^[0-9a-fA-F]{3}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8}$"))
            t.startsWith("0x") -> t.substring(2).matches(Regex("^[0-9a-fA-F]{6}|[0-9a-fA-F]{8}$"))
            else -> false
        }
    }

    /**
     * 校验器本地数值解析：在 Models `parseEngineNumber` 基础上补 `ms` 后缀（源码 IniFile.parseUnitValue
     * 761-768 行接受可选 `s`/`ms` 时间后缀；毫秒值在此按原始数值参与范围校验，不做 tick 换算）。
     */
    private fun parseValidatorNumber(raw: String?): Double? {
        val t = raw?.trim()?.lowercase(Locale.ROOT) ?: return null
        if (t.isEmpty()) return null
        if (t.endsWith("ms")) {
            return t.dropLast(2).trim().toDoubleOrNull()
        }
        return parseEngineNumber(raw)
    }

    /**
     * 阴影/贴图占位值（源码不加载外部贴图）：AUTO/AUTO_ANIMATED 由主贴图自动生成，NONE/空/中文「无」为空阴影。
     * 来源：CustomUnitConfigParser.java 1372-1400 行；这些值不参与图片存在性校验。
     */
    private fun isTexturePlaceholder(v: String): Boolean {
        val t = v.trim().trim('"', '\'')
        return t.isEmpty() || t.equals("AUTO", true) || t.equals("AUTO_ANIMATED", true) ||
            t.equals("NONE", true) || t.equals("无", true)
    }

    /** 表达式圆括号配对（忽略引号内字符）。 */
    private fun parenBalanceOk(v: String): Boolean {
        var depth = 0
        var quote: Char? = null
        for (c in v) {
            if (quote != null) {
                if (c == quote) quote = null
                continue
            }
            when (c) {
                '"', '\'' -> quote = c
                '(' -> depth++
                ')' -> { depth--; if (depth < 0) return false }
            }
        }
        return depth == 0
    }

    /** 花括号配对（忽略引号内字符）。 */
    private fun braceBalanceOk(v: String): Boolean {
        var depth = 0
        var quote: Char? = null
        for (c in v) {
            if (quote != null) { if (c == quote) quote = null; continue }
            when (c) {
                '"', '\'' -> quote = c
                '{' -> depth++
                '}' -> { depth--; if (depth < 0) return false }
            }
        }
        return depth == 0
    }

    /** 引号配对。 */
    private fun quoteBalanceOk(v: String): Boolean {
        var dq = 0
        var sq = 0
        for (c in v) {
            when (c) {
                '"' -> dq++
                '\'' -> sq++
            }
        }
        return dq % 2 == 0 && sq % 2 == 0
    }

    private fun validateEvents(
        raw: String,
        line: Int,
        section: String,
        rawKey: String,
        report: (IssueSeverity, String, String) -> Unit
    ) {
        val parts = splitTopLevel(raw, ',').map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.isEmpty()) {
            // 源码 parseCustomEventEntries：事件列表 0 项抛 ConfigParseException（Parser 2973 行）→ ERROR
            report(IssueSeverity.ERROR, "$rawKey 期望至少 1 个事件选项，当前为空（Parser 2973 行）", "event-empty")
            return
        }
        // 事件参数支持表（Parser 2994-3020 行：未列入的参数 / 事件不支持该参数 → ERROR）
        val paramSupport = mapOf(
            "withtag" to setOf("tookdamage", "newmessage"),
            "withprojectiletag" to setOf("tookdamage"),
            "withactiontag" to setOf("queueitemadded", "queueitemcancelled")
        )
        for (part in parts) {
            val event = normalizeIniKey(part.substringBefore('('))
            if (event.isNotEmpty() && event !in eventNames) {
                // 源码 Parser:2977 IniFile.parseEnum(..., UnitEventType.class) 未匹配抛 ConfigParseException → ERROR
                report(IssueSeverity.ERROR, "$rawKey 中的事件「$event」不在源码 UnitEventType 枚举内（可能是新版本事件或拼写错误）", "event-unknown")
            }
            if (part.contains('(') && !part.endsWith(")")) {
                report(IssueSeverity.ERROR, "$rawKey 事件参数括号未闭合：$part", "event-paren")
            }
            if (part.contains('(')) {
                val inside = part.substringAfter('(').substringBeforeLast(')')
                val params = splitTopLevel(inside, ',').map { it.trim() }.filter { it.isNotEmpty() }
                val seenParams = mutableSetOf<String>()
                for (param in params) {
                    val pk = normalizeIniKey(param.substringBefore('='))
                    val pv = param.substringAfter('=', "").trim()
                    if (!seenParams.add(pk)) {
                        report(IssueSeverity.ERROR, "$rawKey 事件「$event」重复参数「$pk」（Parser 3016 行）", "event-param-duplicate")
                        continue
                    }
                    val allowed = paramSupport[pk]
                    if (allowed == null) {
                        report(IssueSeverity.ERROR, "$rawKey 事件参数「$pk」未被源码识别（Parser 3006 行）", "event-param-unknown")
                        continue
                    }
                    if (event !in allowed) {
                        report(IssueSeverity.ERROR, "$rawKey 事件「$event」不支持参数「$pk」（Parser 3009 行）", "event-param-unsupported")
                    }
                    val quoted = (pv.startsWith("'") && pv.endsWith("'")) ||
                        (pv.startsWith("\"") && pv.endsWith("\""))
                    if (!quoted) {
                        report(IssueSeverity.ERROR, "$rawKey 事件参数「$pk」的值必须用引号包裹：$pv（Parser 3013 行）", "event-param-quoted")
                    }
                }
            }
        }
    }

    /** 逻辑函数名校验：识别 self.<fn>、裸关键字/函数；未知函数 WARNING（原版取不到值按 false/0 处理）。 */
    private fun validateLogicFunctions(
        raw: String,
        line: Int,
        section: String,
        rawKey: String,
        report: (IssueSeverity, String, String) -> Unit
    ) {
        val lower = raw.lowercase(Locale.ROOT)
        val tokens = Regex("[A-Za-z_][A-Za-z0-9_]*").findAll(raw).map { it.value }.toSet()
        for (token in tokens) {
            val tokenLower = token.lowercase(Locale.ROOT)
            if (tokenLower in bareLogicKeywords) continue
            if (tokenLower == "self") continue
            if (Regex("self\\." + Regex.escape(tokenLower)).containsMatchIn(lower)) {
                if (tokenLower !in acceptedLogicNames) {
                    report(IssueSeverity.WARNING, "$rawKey 中的 self.$tokenLower 不在源码取值函数表内", "logic-function-unknown")
                }
                continue
            }
            val followedByParen = Regex(Regex.escape(token) + "\\s*\\(").containsMatchIn(raw)
            if (followedByParen && tokenLower !in acceptedLogicNames) {
                report(IssueSeverity.WARNING, "$rawKey 中的函数「$token」不在源码函数表内", "logic-function-unknown")
            }
        }
    }

    // ----------------------------------------------------------------------
    // 函数参数个数 / 参数名校验（仅对 logicFunctionSpecs 内已建模的函数；嵌套调用递归提取）
    // ----------------------------------------------------------------------

    private data class CallSite(val name: String, val positional: List<String>, val named: Map<String, String>)

    /** 提取表达式内全部 `name(...)` 调用点（含嵌套）；忽略引号内字符。 */
    private fun extractCallSites(raw: String): List<CallSite> {
        val sites = ArrayList<CallSite>()
        var i = 0
        val n = raw.length
        while (i < n) {
            val c = raw[i]
            if (c == '\'' || c == '"') {
                val q = c
                i++
                while (i < n && raw[i] != q) i++
                i++
                continue
            }
            if (c.isLetter() || c == '_' || c == '.') {
                val start = i
                while (i < n && (raw[i].isLetterOrDigit() || raw[i] == '_' || raw[i] == '.')) i++
                val ident = raw.substring(start, i)
                var j = i
                while (j < n && raw[j] == ' ') j++
                if (j < n && raw[j] == '(') {
                    var depth = 0
                    var k = j
                    var quote: Char? = null
                    while (k < n) {
                        val q = raw[k]
                        if (quote != null) { if (q == quote) quote = null; k++; continue }
                        if (q == '\'' || q == '"') { quote = q; k++; continue }
                        if (q == '(') depth++
                        else if (q == ')') { depth--; if (depth == 0) break }
                        k++
                    }
                    val argPart = raw.substring(j + 1, k)
                    val (pos, named) = splitLogicArgs(argPart)
                    sites.add(CallSite(normalizeCallName(ident), pos, named))
                    i = k + 1
                    continue
                }
                i = j
                continue
            }
            i++
        }
        return sites
    }

    /** 去掉 self./game. 前缀后归一化（小写、去下划线），与 spec 表键口径一致。 */
    private fun normalizeCallName(ident: String): String {
        var s = ident.trim().lowercase(Locale.ROOT)
        if (s.startsWith("self.")) s = s.substring(5)
        if (s.startsWith("game.")) s = s.substring(5)
        return normalizeIniKey(s)
    }

    private fun splitLogicArgs(argPart: String): Pair<List<String>, Map<String, String>> {
        val positional = ArrayList<String>()
        val named = HashMap<String, String>()
        for (a in splitTopLevel(argPart, ',')) {
            val t = a.trim()
            if (t.isEmpty()) continue
            val eq = indexOfEqOutside(t)
            if (eq >= 0) {
                named[normalizeIniKey(t.substring(0, eq))] = stripQuotes(t.substring(eq + 1).trim())
            } else {
                positional.add(stripQuotes(t))
            }
        }
        return positional to named
    }

    private fun indexOfEqOutside(s: String): Int {
        var depth = 0
        var quote: Char? = null
        for (i in s.indices) {
            val c = s[i]
            if (quote != null) { if (c == quote) quote = null; continue }
            if (c == '\'' || c == '"') { quote = c; continue }
            when (c) {
                '(', '[', '{' -> depth++
                ')', ']', '}' -> depth--
                '=' -> if (depth == 0) return i
            }
        }
        return -1
    }

    /** 仅返回布尔值的属性名（归一化小写）；出现在数值函数参数位置属类型混用（源码 parseNumberBlock 抛 BooleanParseException）。 */
    private val boolOnlyPropertyNames = setOf(
        "isalive", "alive", "isdead", "dead", "completed", "ismoving", "isattacking",
        "overwater", "isoverwater", "overliquid", "isoverliquid"
    )

    /** 已知函数参数个数 / 参数名校验；未收录进 spec 的已知函数不做强校验。 */
    private fun validateLogicFunctionArgs(
        raw: String,
        line: Int,
        section: String,
        rawKey: String,
        report: (IssueSeverity, String, String) -> Unit
    ) {
        for (site in extractCallSites(raw)) {
            val spec = logicFunctionSpecs[site.name] ?: continue
            if (site.positional.size < spec.minArgs || site.positional.size > spec.maxArgs) {
                report(
                    IssueSeverity.ERROR,
                    "$rawKey 函数「${site.name}」位置参数个数 ${site.positional.size} 不符（源码 ${spec.source}：需要 ${spec.minArgs} 个）",
                    "logic-arg-count"
                )
            }
            for (key in site.named.keys) {
                if (key !in spec.namedParams) {
                    report(
                        IssueSeverity.ERROR,
                        "$rawKey 函数「${site.name}」含未知参数名「${key}」（源码 ${spec.source} 允许：${spec.namedParams.joinToString("/")}）",
                        "logic-arg-name"
                    )
                }
            }
            // 类型混用：布尔属性作为数值函数参数。布尔属性表为逆向归纳、未逐条对照 VariableScope 全集，
            // 命中为启发式，按 WARNING 处理（避免漏列布尔名时误报）。
            for (arg in site.positional) {
                val bare = normalizeIniKey(arg.removePrefix("self.").removePrefix("game."))
                if (bare in boolOnlyPropertyNames) {
                    report(
                        IssueSeverity.WARNING,
                        "$rawKey 函数「${site.name}」把布尔属性「$bare」用作数值参数（源码 parseNumberBlock 要求数值）",
                        "logic-type-mix"
                    )
                }
            }
        }
    }

    // ----------------------------------------------------------------------
    // 内存变量声明检查
    // ----------------------------------------------------------------------

    /** 表达式内引用的内存变量：self.memory.<name>、memory(<name>)、readUnitMemory(<name>)。 */
    private fun checkMemoryReferencesInExpression(
        declared: Set<String>,
        raw: String,
        line: Int,
        section: String,
        rawKey: String,
        report: (IssueSeverity, String, String) -> Unit
    ) {
        Regex("self\\.memory\\.([A-Za-z_][A-Za-z0-9_]*)", RegexOption.IGNORE_CASE).findAll(raw).forEach {
            val name = it.groupValues[1].lowercase(Locale.ROOT)
            if (name !in declared) {
                report(IssueSeverity.ERROR, "$rawKey 引用了未声明的内存变量「$name」（源码 VariableScope 1197 行：未知变量抛 RuntimeException）", "memory-undeclared")
            }
        }
        for (site in extractCallSites(raw)) {
            if (site.name != "readunitmemory" && site.name != "memory") continue
            val rawName = stripArrayIndex(stripQuotes(site.positional.firstOrNull() ?: site.named["name"] ?: "")).lowercase(Locale.ROOT)
            if (rawName.isEmpty() || rawName.startsWith("self.") || rawName.startsWith("$")) continue
            if (rawName !in declared) {
                report(IssueSeverity.ERROR, "$rawKey 引用了未声明的内存变量「$rawName」（源码 VariableScope 1197/1241 行）", "memory-undeclared")
            }
        }
    }

    /** 写内存动作的目标内存名必须已声明（setUnitMemory/updateUnitMemory=名称=表达式；shrinkArrays=名称列表）。 */
    private fun checkMemoryWriteTarget(
        declared: Set<String>,
        raw: String,
        line: Int,
        section: String,
        rawKey: String,
        report: (IssueSeverity, String, String) -> Unit
    ) {
        if (normalizeIniKey(rawKey) == "shrinkarrays") {
            for (tok in splitCsv(raw)) {
                val name = stripArrayIndex(stripQuotes(tok.trim()))
                if (name.isNotEmpty() && name !in declared) {
                    report(IssueSeverity.ERROR, "$rawKey 引用了未声明的内存变量「$name」（源码 MemoryAction 53 行）", "memory-undeclared")
                }
            }
            return
        }
        for (item in splitTopLevel(raw, ',')) {
            val t = item.trim()
            if (t.isEmpty()) continue
            val eq = indexOfEqOutside(t)
            val head = if (eq >= 0) t.substring(0, eq) else t
            val name = stripArrayIndex(stripQuotes(head.trim())).lowercase(Locale.ROOT)
            if (name.isNotEmpty() && name !in declared) {
                report(IssueSeverity.ERROR, "$rawKey 写入了未声明的内存变量「$name」（源码 MemoryAction 44 / VariableScope 1241 行）", "memory-undeclared")
            }
        }
    }

    private fun stripArrayIndex(name: String): String {
        val idx = name.indexOf('[')
        return if (idx >= 0) name.substring(0, idx).trim() else name
    }

    private fun stripQuotes(text: String): String {
        val t = text.trim()
        if (t.length >= 2 && ((t.first() == '\'' && t.last() == '\'') || (t.first() == '"' && t.last() == '"'))) {
            return t.substring(1, t.length - 1).trim()
        }
        return t
    }

    /** 提取逗号分隔引用 token；占位表达式（$/%/self./unitRef/带括号/嵌套引用）不按字面单位名解析。 */
    private fun refTokens(raw: String): List<String> =
        splitTopLevel(raw, ',').map { it.trim().trim('"', '\'') }.filter {
            it.isNotEmpty() && !it.equals("NONE", true) && !it.equals("IGNORE", true) &&
                !it.contains("$") && !it.contains("%") && !it.startsWith("self.") &&
                !it.startsWith("unitRef") && !it.contains("(") && !it.contains(")") && !it.contains(" ")
        }

    private fun checkActionRefs(raw: String, actionNames: Set<String>, actionIds: Set<String>, report: (IssueSeverity, String, String) -> Unit) {
        for (token in refTokens(raw)) {
            val lower = token.lowercase(Locale.ROOT)
            if (lower !in actionNames && lower !in actionIds) {
                report(IssueSeverity.WARNING, "联动动作「$token」未匹配到本文件的 action_/hiddenAction_ 节或动作 id", "action-ref-missing")
            }
        }
    }

    private fun checkUnitRefs(index: ProjectIndex, coreNames: Set<String>, raw: String, strict: Boolean, skipBuiltinActions: Boolean = false, report: (IssueSeverity, String, String) -> Unit) {
    for (rawToken in refTokens(raw)) {
        // 原版 CustomUnitSpawnList / UnitSpawner / UnitSpawnList：条目格式 name*count(属性)，实际单位名取 '(' 前、'*' 前
        val token = rawToken.substringBefore('(').trim().substringBefore('*').trim()
        if (token.isEmpty()) continue
        val lower = token.lowercase(Locale.ROOT)
        // 原版 UnitReference.parseUnitReference:119：空串 / NONE 表示无引用（中文“无”经翻译还原为 NONE），不判缺失
        if (token.isBlank() || token.equals("NONE", ignoreCase = true) || token == "无") continue
        // canBuild_*_name 特判内置动作 id（Parser:659/676/693）：setRally/repair/reclaim 不解析为单位，不判缺失。
        if (skipBuiltinActions && lower in canBuildBuiltinActionIds) continue
        // 名称引用按 unitByName（区分大小写 + altNames）；路径式引用退回 copyFrom 路径解析；内置枚举短名（UnitTypeEnum）不判缺失
        val unresolved = !index.isBuiltinUnit(token) && index.unitByName(token) == null && index.resolveUnitRef(token) == null && lower !in coreNames
        if (unresolved) {
            // strict：upgradedFrom / canBuild 目标 / overrideAndReplace 源码加载期 throw ConfigParseException（Parser 617/716/833）→ ERROR；
            // 其余运行期单位引用保持 WARNING。目标可能由原版/其他模组提供，索引解析不到时不升级为 ERROR。
            val sev = if (strict) IssueSeverity.ERROR else IssueSeverity.WARNING
            report(sev, "引用的单位「$token」未在当前项目中找到（可能依赖原版/其他模组）", "unit-ref-missing")
        }
    }
}

    private fun checkNamedRefs(raw: String, sectionNames: List<String>, kind: String, ruleId: String, report: (IssueSeverity, String, String) -> Unit) {
        val names = sectionNames.map { it.lowercase(Locale.ROOT) }.toSet()
        for (token in refTokens(raw)) {
            val lower = token.lowercase(Locale.ROOT)
            val match = names.any { it == lower || it.endsWith("_$lower") }
            if (!match) {
                report(IssueSeverity.WARNING, "引用的$kind「$token」未找到对应节", ruleId)
            }
        }
    }

    /** 提取炮塔 projectile/altProjectile 引用；占位表达式返回 null。 */
    private fun resolveProjectileRef(raw: String?): String? {
        val v = raw?.trim() ?: return null
        if (v.isEmpty()) return null
        if (v.startsWith("$") || v.startsWith("%") || v.startsWith("(")) return null
        val token = v.substringBefore(',').trim().trim('"', '\'')
        return token.ifEmpty { null }
    }

    private fun checkTurretProjectileRef(
        section: IniSection,
        keyRaw: String,
        projectileNames: Set<String>,
        ruleId: String,
        report: (IssueSeverity, Int, String, String) -> Unit
    ) {
        val prop = section.prop(keyRaw) ?: return
        val token = resolveProjectileRef(prop.value) ?: return
        if (token == "0") return
        if (token.lowercase(Locale.ROOT) !in projectileNames) {
            report(IssueSeverity.ERROR, prop.line, "炮塔 ${section.rawName} 引用的投射物「$token」未找到对应的 [projectile_$token] 节", ruleId)
        }
    }

    private fun splitTopLevel(s: String, delimiter: Char): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var depth = 0
        var quote: Char? = null
        for (c in s) {
            if (quote != null) {
                sb.append(c)
                if (c == quote) quote = null
                continue
            }
            when (c) {
                '\'', '"' -> { quote = c; sb.append(c) }
                '(', '[', '{' -> { depth++; sb.append(c) }
                ')', ']', '}' -> { if (depth > 0) depth--; sb.append(c) }
                delimiter -> if (depth == 0) { out.add(sb.toString()); sb.clear() } else sb.append(c)
                else -> sb.append(c)
            }
        }
        out.add(sb.toString())
        return out
    }

    private fun checkCopyFrom(index: ProjectIndex, doc: IniDocument, issues: MutableList<ValidationIssue>) {
        // 1) [core] copyFrom：文件级继承。多父按 "," 拆分（reverse 优先级在 Loader 合并层实现）；
        //    路径解析复用 ProjectIndex.resolveCopyFromPath（ROOT:/CORE:/SHARED:/裸路径，:332-375）。
        val copyProp = doc.section("core")?.prop("copyFrom")
        val raw = copyProp?.value?.trim().orEmpty()
        if (raw.isNotEmpty()) {
            // 逐行对齐 CustomUnitConfigParser.reloadSingleUnitConfig:332-375：
            // 读 core:copyFrom → split(",") → 逆序遍历 trim → 空串跳过 → 含".."拒绝 →
            // 目标缺失抛 RuntimeException → 递归层数 i>10 抛 "copyFrom can only be 10 levels deep, maybe you have a loop?"。
            // 原版不维护 visited 集合：同一父模板从不同分支重复到达合法，只有递归深度超过 10 层才判环。
            fun walk(cur: IniDocument, depth: Int) {
                val cp = cur.section("core")?.prop("copyFrom") ?: return
                val cv = cp.value.trim()
                if (cv.isEmpty()) return
                if (depth > 10) {
                    issues.add(ValidationIssue(
                        IssueSeverity.ERROR, cur.file.absolutePath, cp.line, "core",
                        "copyFrom can only be 10 levels deep, maybe you have a loop?（${cur.file.name}）", "copyfrom-cycle"
                    ))
                    return
                }
                for (tok0 in splitCsv(cv).reversed()) {
                    val tok = tok0.trim()
                    if (tok.isEmpty()) continue
                    if (tok.contains("..")) {
                        issues.add(ValidationIssue(
                            IssueSeverity.ERROR, cur.file.absolutePath, cp.line, "core",
                            "'..' not supported in copyFrom（$tok）", "copyfrom-missing"
                        ))
                        continue
                    }
                    val target = index.resolveCopyFromPath(cur, tok)
                    if (target == null) {
                        val suffix = if (depth == 0) "" else " (while loading: ${cur.file.absolutePath})"
                        issues.add(ValidationIssue(
                            IssueSeverity.ERROR, cur.file.absolutePath, cp.line, "core",
                            "Could not find copyFrom target: $tok$suffix", "copyfrom-missing"
                        ))
                        continue
                    }
                    walk(target, depth + 1)
                }
            }
            walk(doc, 0)
        }
        // 2) 节内 @copyFromSection：指向同一文件内的另一个节（节名精确匹配，:378-401）。
        for (s in doc.sections) {
            val cp = s.prop("@copyFromSection") ?: continue
            for (tok in splitCsv(cp.value)) {
                val target = doc.sections.firstOrNull { it.name == tok.trim().lowercase(Locale.ROOT) }
                if (target == null) {
                    issues.add(ValidationIssue(
                        IssueSeverity.ERROR, doc.file.absolutePath, cp.line, s.rawName,
                        "节内 @copyFromSection 指向同文件的节「$tok」未找到（节名需精确匹配）", "copyfrom-section-missing"
                    ))
                }
            }
        }
    }

    /**
     * 跨节一致性校验：重复节名、依赖引用、节间冲突、必填项。
     * 定级对齐原版解析期行为：源码 `throw RuntimeException / ConfigParseException` 的出 ERROR；
     * 仅回退默认/运行期再解析的不在此拦截。每条规则注释标注源码文件与行号。
     */
    private fun checkCrossSection(
        index: ProjectIndex,
        doc: IniDocument,
        merged: Map<String, Map<String, String>>,
        isTemplate: Boolean,
        issues: MutableList<ValidationIssue>,
        path: String
    ) {
        fun mergedVal(sec: String, key: String): String? =
            merged[sec]?.get(normalizeIniKey(key)) ?: doc.section(sec)?.value(key)

        fun lineOf(sec: String, key: String): Int =
            doc.section(sec)?.prop(key)?.line ?: doc.section(sec)?.line ?: 1

        fun err(sec: String, line: Int, msg: String, rule: String) {
            issues.add(ValidationIssue(IssueSeverity.ERROR, path, line, sec, msg, rule))
        }

        val turretSections = doc.sections.filter { it.name.startsWith("turret_", true) }
        val projectileSections = doc.sections.filter { it.name.startsWith("projectile_", true) }
        val actionSections = doc.sections.filter {
            it.name.startsWith("action_", true) || it.name.startsWith("hiddenAction_", true)
        }
        val effectSections = doc.sections.filter { it.name.startsWith("effect_", true) }
        val turretNames = (turretSections.map { it.name.substring("turret_".length).lowercase(Locale.ROOT) } + merged.keys.filter { it.startsWith("turret_", true) }.map { it.substring("turret_".length).lowercase(Locale.ROOT) }).toMutableSet().also { if (it.isEmpty()) it.add("1") }
        val projectileNames = projectileSections.map { it.name.substring("projectile_".length).lowercase(Locale.ROOT) }.toSet()
        val effectNames = effectSections.map { it.name.substring("effect_".length).lowercase(Locale.ROOT) }.toSet()

        fun refMissing(token: String, names: Set<String>): Boolean {
            val t = token.trim().trim('"', '\'')
            if (t.isEmpty() || t.equals("0", true) || t.equals("NONE", true) || t.equals("IGNORE", true)) return false
            val l = t.lowercase(Locale.ROOT)
            return names.none { it == l || it.endsWith("_$l") }
        }

        // ---- 重复的投射物 / 炮塔节名（Parser 2060 / 2097 行 throw RuntimeException）----
        fun duplicateSuffix(sections: List<IniSection>, prefix: String, ruleId: String, label: String) {
            val seen = mutableMapOf<String, Int>()
            for (s in sections) {
                val suffix = s.name.substring(prefix.length).lowercase(Locale.ROOT)
                val first = seen[suffix]
                if (first != null) {
                    err(s.rawName, s.line, "重复的${label}节「$suffix」（第一次出现在第 $first 行），同名节会覆盖前者", ruleId)
                } else seen[suffix] = s.line
            }
        }
        duplicateSuffix(projectileSections, "projectile_", "duplicate-projectile", "投射物")
        duplicateSuffix(turretSections, "turret_", "duplicate-turret", "炮塔")

        // ---- 重复的动作节名（含 action_ 与 hiddenAction_ 之间重名；Parser 2216/2223 行 throw）----
        val actionByName = mutableMapOf<String, Int>()
        for (s in actionSections) {
            val suffix = if (s.name.startsWith("action_", true)) {
                s.name.substring("action_".length)
            } else {
                s.name.substring("hiddenAction_".length)
            }.lowercase(Locale.ROOT)
            val first = actionByName[suffix]
            if (first != null) {
                err(s.rawName, s.line, "重复的动作节「$suffix」（action_/hiddenAction_ 之间重名，第一次出现在第 $first 行）", "duplicate-action")
            } else actionByName[suffix] = s.line
        }

        // ---- 必填键：源码 strict getter 缺失即 throw（沿继承链合并后判断；仅当对应节存在时校验）----
        // 文档含词典未能还原的中文键时，必填键/枚举类型检查无法按英文键名求值，跳过必填缺失判定（翻译由加载器在喂引擎前完成）。
        // dont_load: true 模板在 Parser:1183-1185 直接 return null，不作为单位加载，strict getter 不会执行，跳过全部必填校验。
        val docHasUnmappedCjk = doc.sections.any { sec -> sec.props.any { isUnmappedCjkKey(it.rawKey) } }
        fun requireKey(sec: String, key: String, rule: String, source: String) {
            if (docHasUnmappedCjk || isTemplate) return
            if (doc.section(sec) == null) return
            val v = mergedVal(sec, key)
            if (v == null || v.isBlank()) {
                err(sec, lineOf(sec, key), "缺少必填键 $key（$source）", rule)
            }
        }
        requireKey("core", "maxHp", "required-core", "Parser:1680 getIntStrict")
        requireKey("core", "mass", "required-core", "Parser:1488 getIntStrict")
        requireKey("core", "radius", "required-core", "Parser:1695 getIntStrict")
        requireKey("movement", "movementType", "required-movement", "Parser:1883 getValueStrict")
        requireKey("attack", "canAttack", "required-attack", "Parser:2280 getBooleanStrict")
        if (!docHasUnmappedCjk && !isTemplate) for (s in projectileSections) {
            // 读继承合并后的值（父模板同节键经 mergeUnit 合入 merged），避免把继承 life 误判为缺失。
            val life = mergedVal(s.rawName, "life")
            if (life == null || life.isBlank()) {
                err(s.rawName, s.line, "投射物缺少必填键 life（CPT:76 getFloatStrict）", "required-projectile")
            }
        }

        // ---- 资源节代号：非法字符 / 重名（Parser 1456/1459/1464 行 throw RuntimeException）----
        val resourceSections = doc.sections.filter {
            it.name.startsWith("resource_", true) || it.name.startsWith("global_resource_", true)
        }
        val resourceNames = mutableSetOf<String>()
        for (s in resourceSections) {
            val suffix = if (s.name.startsWith("resource_", true)) {
                s.name.substring("resource_".length)
            } else {
                s.name.substring("global_resource_".length)
            }.trim()
            if (suffix.any { it in resourceNameIllegalChars }) {
                err(s.rawName, s.line, "资源代号「$suffix」含不允许的字符（空格 / =|:,()<>$）", "resource-name-invalid")
            }
            if (!resourceNames.add(suffix.lowercase(Locale.ROOT))) {
                err(s.rawName, s.line, "资源代号「$suffix」在本文件内重复定义", "resource-duplicate")
            }
        }

        // ---- core / graphics / movement / attack / ai 级校验 ----
        val nameVal = mergedVal("core", "name")?.trim()
        if (!nameVal.isNullOrEmpty()) {
            if (nameVal.equals("self", true)) {
                err("core", lineOf("core", "name"), "单位名「$nameVal」是源码保留名（Parser 1228 行）", "unit-name-reserved")
            }
            if (nameVal.startsWith("self.", true)) {
                err("core", lineOf("core", "name"), "单位名不能以 self. 开头（Parser 1231 行）", "unit-name-prefix")
            }
        }

        // 主单位贴图必填（Parser 1347 行 getValueStrict 后 baseTexture 为 null 抛 ConfigParseException）；模板除外
        if (!isTemplate && mergedVal("graphics", "image").isNullOrBlank()) {
            err("graphics", lineOf("graphics", "image"), "缺少 graphics 节的 image（主单位贴图为必填项，Parser 1347 行）", "image-required")
        }

        // teamColoringMode 与 teamColorsUseHue 不可同时使用（Parser 1324 行 throw）
        if (!mergedVal("graphics", "teamColoringMode").isNullOrBlank() &&
            parseBool(mergedVal("graphics", "teamColorsUseHue"))
        ) {
            err("graphics", lineOf("graphics", "teamColoringMode"), "teamColoringMode 与 teamColorsUseHue 不能同时使用（Parser 1324 行）", "conflict-team-color")
        }

        // streamingCost 与 switchPriceWithStreamingCost=true 互斥（Parser 1498 行 throw）
        val switchPrice = parseBool(mergedVal("core", "switchPriceWithStreamingCost"))
        if (switchPrice && !mergedVal("core", "streamingCost").isNullOrBlank() &&
            !mergedVal("core", "streamingCost").equals("NONE", true)
        ) {
            err("core", lineOf("core", "switchPriceWithStreamingCost"), "streamingCost 与 switchPriceWithStreamingCost=true 不能同时使用（Parser 1498 行）", "conflict-streaming-cost")
        }
        // resourceRate 与 switchPriceWithStreamingCost=true 互斥（Parser 1547 行 throw）
        if (switchPrice && !mergedVal("core", "resourceRate").isNullOrBlank()) {
            err("core", lineOf("core", "resourceRate"), "resourceRate 不能与 switchPriceWithStreamingCost=true 同时使用（Parser 1547 行）", "conflict-resource-rate")
        }

        // autoTriggerCooldownTime：未开 allowDangerousHighCPU 时 <5 抛 RuntimeException（Parser 1483 行）
        val cooldown = parseEngineNumber(mergedVal("core", "autoTriggerCooldownTime"))
        if (cooldown != null && cooldown < 5.0f &&
            !parseBool(mergedVal("core", "autoTriggerCooldownTime_allowDangerousHighCPU"))
        ) {
            err("core", lineOf("core", "autoTriggerCooldownTime"),
                "autoTriggerCooldownTime 在未开 allowDangerousHighCPU 时不能小于 5（Parser 1483 行）", "cooldown-too-low")
        }

        // scaleTurretImagesTo>0 必须先设置 image_turret（Parser 1421 行 throw RuntimeException）
        val scaleTurret = parseEngineNumber(mergedVal("graphics", "scaleTurretImagesTo"))
        if (scaleTurret != null && scaleTurret > 0.0f &&
            mergedVal("graphics", "imageTurret").isNullOrBlank()
        ) {
            err("graphics", lineOf("graphics", "scaleTurretImagesTo"),
                "scaleTurretImagesTo>0 要求先设置 image_turret（Parser 1421 行）", "scale-turret-no-image")
        }

        // canNotBeDirectlyAttacked 与 canOnlyBeAttackedByUnitsWithTags 互斥（Parser 1742 行 throw）
        if (parseBool(mergedVal("core", "canNotBeDirectlyAttacked")) &&
            !mergedVal("core", "canOnlyBeAttackedByUnitsWithTags").isNullOrBlank()
        ) {
            err("core", lineOf("core", "canNotBeDirectlyAttacked"),
                "canNotBeDirectlyAttacked 与 canOnlyBeAttackedByUnitsWithTags 不能同时使用（Parser 1742 行）", "conflict-direct-attack-tags")
        }

        // 回收/维修限定标签要求具备维修能力（Parser 1812/1815 行 throw）
        val hasRepair = parseBool(mergedVal("core", "canRepairUnits")) || parseBool(mergedVal("core", "canRepairBuildings"))
        if (!hasRepair && (!mergedVal("core", "canReclaimUnitsOnlyWithTags").isNullOrBlank() ||
            !mergedVal("core", "canRepairUnitsOnlyWithTags").isNullOrBlank())
        ) {
            err("core", lineOf("core", "canRepairUnitsOnlyWithTags"),
                "canReclaimUnitsOnlyWithTags / canRepairUnitsOnlyWithTags 要求 canRepairUnits 或 canRepairBuildings 为 true（Parser 1812/1815 行）", "requires-repair")
        }

        // AI useAsBuilder 要求 isBuilder（Parser 1903 行 throw）
        val isBuilderRaw = mergedVal("core", "isBuilder")
        // Parser 1888-1905：isBuilder 缺省时继承 useAsBuilder，仅显式 isBuilder=false 与 useAsBuilder=true 冲突
        if (parseBool(mergedVal("ai", "useAsBuilder")) && isBuilderRaw != null && !parseBool(isBuilderRaw)) {
            err("ai", lineOf("ai", "useAsBuilder"), "useAsBuilder=true 但单位不是 builder（缺 isBuilder:true，Parser 1903 行）", "ai-builder-mismatch")
        }

        val movementType = mergedVal("movement", "movementType")?.trim()?.uppercase(Locale.ROOT)
        val isBuildingUnit = movementType == "BUILDING" || parseBool(mergedVal("core", "isBuilding"))

        // ignoreMoveOrders 校验（Parser 1969/1972 行 throw）
        val ignoreRaw = mergedVal("movement", "ignoreMoveOrders")
        if (!ignoreRaw.isNullOrBlank()) {
            if (parseBool(ignoreRaw)) {
                val ms = parseEngineNumber(mergedVal("movement", "moveSpeed"))
                if (ms != null && ms > 0) {
                    err("movement", lineOf("movement", "ignoreMoveOrders"), "ignoreMoveOrders=true 要求 moveSpeed=0（Parser 1969 行）", "move-orders-mismatch")
                }
            } else if (isBuildingUnit) {
                err("movement", lineOf("movement", "ignoreMoveOrders"), "建筑单位不支持 ignoreMoveOrders=false（Parser 1972 行）", "move-orders-building")
            }
        }

        // meleeEngangementDistance 仅在 isMelee 时可用（Parser 2054 行 throw）
        if (!mergedVal("attack", "meleeEngangementDistance").isNullOrBlank() &&
            !parseBool(mergedVal("attack", "isMelee"))
        ) {
            err("attack", lineOf("attack", "meleeEngangementDistance"), "meleeEngangementDistance 只能配合 isMelee:true 使用（Parser 2054 行）", "melee-distance-mismatch")
        }

        // limitingRange 小于 maxAttackRange（Parser 2190 行 throw；前提是全部炮塔都配了 limitingRange）
        val rawMaxRange = doc.section("attack")?.prop("maxAttackRange")?.value
        val maxRange = rawMaxRange?.let { parseEngineNumber(it) }
        val turretLimits = turretSections.map { s -> s.prop("limitingRange")?.value?.let { parseEngineNumber(it) } }
        if (maxRange != null && turretLimits.isNotEmpty() && turretLimits.all { it != null }) {
            val minLimit = turretLimits.filterNotNull().minOrNull()!!
            if (minLimit < maxRange) {
                err("attack", lineOf("attack", "maxAttackRange"), "炮塔 limitingRange 小于 maxAttackRange（Parser 2190 行）", "limiting-range")
            }
        }

        // notPassivelyTargetedByOtherUnits 不支持可攻击单位（Parser 2324 行 throw）
        val canAttack = parseBool(mergedVal("attack", "isMelee")) || turretSections.isNotEmpty() || projectileSections.isNotEmpty()
        if (parseBool(mergedVal("ai", "notPassivelyTargetedByOtherUnits")) && canAttack) {
            err("ai", lineOf("ai", "notPassivelyTargetedByOtherUnits"), "notPassivelyTargetedByOtherUnits 不能用于可攻击单位（Parser 2324 行）", "ai-target-mismatch")
        }

        // recommendedInEachBaseNum / PriorityIfUnmet 仅建筑可用（Parser 2338/2341 行 throw）
        if (!isBuildingUnit && (!mergedVal("ai", "recommendedInEachBaseNum").isNullOrBlank() ||
            !mergedVal("ai", "recommendedInEachBasePriorityIfUnmet").isNullOrBlank())
        ) {
            err("ai", lineOf("ai", "recommendedInEachBaseNum"), "recommendedInEachBaseNum / PriorityIfUnmet 仅建筑单位可用（Parser 2338/2341 行）", "ai-recommended-building-only")
        }
        val recNum = parseEngineNumber(mergedVal("ai", "recommendedInEachBaseNum"))
        val maxEach = parseEngineNumber(mergedVal("ai", "maxEachBase"))
        if (recNum != null && maxEach != null && maxEach < recNum) {
            err("ai", lineOf("ai", "recommendedInEachBaseNum"), "recommendedInEachBaseNum 不能小于 maxEachBase（Parser 2334 行）", "ai-recommended-range")
        }

        // ---- 炮塔级校验（TurretConfig.java / Parser 2126/2138 行）----
        for (s in turretSections) {
            val suffix = s.name.substring("turret_".length).lowercase(Locale.ROOT)
            fun tv(key: String): String? = s.prop(key)?.value?.trim()

            val copyFrom = tv("copyFrom")
            if (!copyFrom.isNullOrBlank() && refMissing(copyFrom, turretNames)) {
                err(s.rawName, s.prop("copyFrom")!!.line, "炮塔 copyFrom 目标「$copyFrom」未找到对应炮塔节（TurretConfig.java 352 行）", "turret-copyfrom-missing")
            }
            val link = tv("linkDelayWithTurret")
            if (!link.isNullOrBlank() && refMissing(link, turretNames)) {
                err(s.rawName, s.prop("linkDelayWithTurret")!!.line, "linkDelayWithTurret 目标「$link」未找到对应炮塔节（TurretConfig.java 373 行）", "turret-link-missing")
            }
            val attach = tv("attachedTo")
            if (!attach.isNullOrBlank()) {
                if (refMissing(attach, turretNames)) {
                    err(s.rawName, s.prop("attachedTo")!!.line, "attachedTo 目标「$attach」未找到对应炮塔节（TurretConfig.java 417 行）", "turret-attach-missing")
                }
                if (attach.lowercase(Locale.ROOT) == suffix) {
                    err(s.rawName, s.prop("attachedTo")!!.line, "炮塔不能 attachedTo 自身（TurretConfig.java 420 行）", "turret-attach-self")
                }
                val parent = turretSections.firstOrNull {
                    it.name.substring("turret_".length).lowercase(Locale.ROOT) == attach.lowercase(Locale.ROOT)
                }
                if (parent != null && !parent.prop("attachedTo")?.value.isNullOrBlank()) {
                    err(s.rawName, s.prop("attachedTo")!!.line, "炮塔不能挂接到一个本身已挂接的炮塔（TurretConfig.java 420 / Parser 2126 行）", "turret-attach-depth")
                }
            }
            if (parseBool(tv("slave")) && attach.isNullOrBlank()) {
                err(s.rawName, s.prop("slave")!!.line, "slave=true 必须同时通过 attachedTo 指定从属炮塔（TurretConfig.java 460 行）", "turret-slave-orphan")
            }
            if (tv("canShoot") != null && tv("canAttack") != null) {
                err(s.rawName, s.prop("canShoot")!!.line, "canShoot 与 canAttack 同义，不能同时使用（TurretConfig.java 442 行）", "conflict-can-shoot")
            }
            if (tv("barrelY") != null && tv("size") != null) {
                err(s.rawName, s.prop("barrelY")!!.line, "barrelY 与 size 同义，不能同时使用（TurretConfig.java 504 行）", "conflict-barrel")
            }
            val sweepAngle = parseEngineNumber(tv("idleSweepAngle"))
            if (sweepAngle != null && sweepAngle < 0) {
                err(s.rawName, s.prop("idleSweepAngle")!!.line, "idleSweepAngle 不能为负（TurretConfig.java 569 行）", "numeric-range")
            }
            val sweepRand = parseEngineNumber(tv("idleSweepAddRandomAngle"))
            if (sweepRand != null && sweepRand < 0) {
                err(s.rawName, s.prop("idleSweepAddRandomAngle")!!.line, "idleSweepAddRandomAngle 不能为负（TurretConfig.java 566 行）", "numeric-range")
            }
        }
        if (turretSections.size > 31) {
            err("attack", 1, "炮塔数量超出上限 31（Parser 2138 行），当前 ${turretSections.size} 个", "turret-count")
        }

        // 炮塔 / 投射物引用（原版解析期缺失即 throw，按 ERROR）
        val mainTurret = mergedVal("attack", "setMainTurretAs")
        if (!mainTurret.isNullOrBlank() && refMissing(mainTurret, turretNames)) {
            err("attack", lineOf("attack", "setMainTurretAs"), "setMainTurretAs 炮塔「$mainTurret」未找到（Parser 2197 行）", "turret-ref-missing")
        }
        val deathTurret = mergedVal("core", "fireTurretXAtSelfOnDeath")
        if (!deathTurret.isNullOrBlank() && refMissing(deathTurret, turretNames)) {
            err("core", lineOf("core", "fireTurretXAtSelfOnDeath"), "fireTurretXAtSelfOnDeath 炮塔「$deathTurret」未找到（Parser 2273 行）", "turret-ref-missing")
        }

        // ---- 投射物级校验（CustomProjectileTemplate.java）----
        for (s in projectileSections) {
            fun pv(key: String): String? = s.prop(key)?.value?.trim()
            val inheritedProjectile = s.prop("@copyFromSection") != null || s.prop("copyFrom") != null
            if (!inheritedProjectile && pv("directDamage").isNullOrBlank() && pv("areaDamage").isNullOrBlank()) {
                err(s.rawName, s.line, "投射物必须设置 directDamage 或 areaDamage（CPT:47 行）", "projectile-no-damage")
            }
            val beam = pv("beamImage")
            if ((pv("beamImageStart") != null || pv("beamImageEnd") != null) && beam.isNullOrBlank()) {
                err(s.rawName, s.prop("beamImageStart")?.line ?: s.line, "beamImageStart / beamImageEnd 要求先设置 beamImage（CPT:103/111 行）", "beam-image-missing")
            }
            val reuse = parseBool(pv("instantReuseLast"))
            if ((parseBool(pv("instantReuseLastAlsoChangeTurretAim")) || parseBool(pv("instantReuseLastAcrossTurrets"))) && !reuse) {
                err(s.rawName, s.prop("instantReuseLastAlsoChangeTurretAim")?.line ?: s.line,
                    "instantReuseLast_alsoChangeTurretAim / instantReuseLast_acrossTurrets 要求 instantReuseLast（CPT:131/136 行）", "instant-reuse-missing")
            }
            if ((parseBool(pv("lightingEffect")) || parseBool(pv("laserEffect"))) && parseBool(pv("targetGround"))) {
                err(s.rawName, s.prop("targetGround")!!.line, "lightingEffect / laserEffect 不能用于 targetGround 投射物（CPT:186/189 行）", "effect-target-ground")
            }
            val ratioSrc = pv("teamColorRatioSourceRatio")
            if (!ratioSrc.isNullOrBlank() && parseEngineNumber(pv("teamColorRatio")) == 0.0) {
                err(s.rawName, s.prop("teamColorRatioSourceRatio")!!.line, "teamColorRatio_sourceRatio 要求先设置 teamColorRatio（CPT:219 行）", "team-color-ratio")
            }
        }

        // ---- 效果节校验（EffectTemplate.java）----
        for (s in effectSections) {
            fun ev(key: String): String? = s.prop(key)?.value?.trim()
            val createLiquid = ev("createWhenOverLiquid")?.let { parseBool(it) } ?: true
            val createLand = ev("createWhenOverLand")?.let { parseBool(it) } ?: true
            if (!createLiquid && !createLand) {
                err(s.rawName, s.line, "createWhenOverLiquid 与 createWhenOverLand 不能同时为 false（效果将永不生成，EffectTemplate:382 行）", "effect-create-never")
            }
            val strip = ev("stripIndex")
            if (!strip.isNullOrBlank() && !strip.matches(Regex("^[0-9]+$")) && !effectNames.contains(strip.lowercase(Locale.ROOT)) && strip.lowercase(Locale.ROOT) !in builtinEffectStrips) {
                err(s.rawName, s.prop("stripIndex")!!.line, "stripIndex「$strip」未找到对应 [effect_*] 节（EffectTemplate:471 行）", "effect-strip-missing")
            }
            if (parseBool(ev("shadow")) && ev("image") != null && ev("imageShadow").isNullOrBlank()) {
                err(s.rawName, s.prop("shadow")!!.line, "shadow:true 且有 image 时必须提供 imageShadow（EffectTemplate:516 行）", "effect-shadow-missing")
            }
            val totalF = parseEngineNumber(ev("totalFrames"))
            val end = parseEngineNumber(ev("animateFrameEnd"))
            if (totalF != null && totalF < 1.0) {
                err(s.rawName, s.prop("totalFrames")!!.line, "TOTAL_FRAMES 必须 >=1（EffectTemplate:488 行）", "anim-frame-range")
            }
            if (totalF != null && end != null && end > totalF) {
                err(s.rawName, s.prop("animateFrameEnd")!!.line, "animateFrameEnd 不能大于 TOTAL_FRAMES（EffectTemplate:527 行）", "anim-frame-range")
            }
        }

        // ---- 腿/臂节校验（LegConfig.java）----
        for (s in doc.sections) {
            if (!s.name.startsWith("leg_", true) && !s.name.startsWith("arm_", true)) continue
            fun lv(key: String): String? = s.prop(key)?.value?.trim()
            if (parseBool(lv("drawUnderAllUnits")) && parseBool(lv("drawOverBody"))) {
                err(s.rawName, s.prop("drawUnderAllUnits")!!.line,
                    "drawUnderAllUnits 与 drawOverBody 不能同时为 true（LegConfig:293 行）", "leg-draw-conflict")
            }
        }

        // ---- 动作级校验（Parser 2685-2895 行）----
        val actionById = mutableSetOf<String>()
        for (s in actionSections) {
            fun av(key: String): String? = s.prop(key)?.value?.trim()
            val id = av("id")
            if (!id.isNullOrBlank()) {
                if (id.any { it == ' ' || it == ',' || it == ':' || it == '(' } || id.length > 15) {
                    err(s.rawName, s.prop("id")!!.line, "动作 id「$id」含非法字符或超过 15 字符（Parser 2685-2700 行）", "action-id-invalid")
                }
                if (!actionById.add(id.lowercase(Locale.ROOT))) {
                    err(s.rawName, s.prop("id")!!.line, "动作 id「$id」重复定义（Parser 2705 行）", "action-id-duplicate")
                }
            }
            if (!av("guiBuildUnit").isNullOrBlank() && !av("convertTo").isNullOrBlank()) {
                err(s.rawName, s.prop("guiBuildUnit")!!.line, "guiBuildUnit 与 convertTo 不能用于同一动作（Parser 2787 行）", "conflict-gui-build")
            }
            // 动作内 switchPriceWithStreamingCost=true 与 streamingCost 互斥（Parser 2717 行 throw）
            if (parseBool(av("switchPriceWithStreamingCost")) && !av("streamingCost").isNullOrBlank()) {
                err(s.rawName, s.prop("streamingCost")!!.line, "streamingCost 与 switchPriceWithStreamingCost=true 不能同时使用（Parser 2717 行）", "conflict-action-streaming")
            }
            if (!av("unitShownInUI").isNullOrBlank() && !av("iconImage").isNullOrBlank()) {
                err(s.rawName, s.prop("unitShownInUI")!!.line, "unitShownInUI 与 iconImage 不能同时使用（Parser 2801 行）", "conflict-unit-ui")
            }
            if (!av("guiBuildUnit").isNullOrBlank() && !av("fireTurretXAtGround").isNullOrBlank() &&
                av("fireTurretXAtGround_withOffset").isNullOrBlank()
            ) {
                err(s.rawName, s.prop("fireTurretXAtGround")!!.line, "guiBuildUnit 与无偏移的 fireTurretXAtGround 不能用于同一动作（Parser 2895 行）", "conflict-fire-ground")
            }
            if (parseBool(av("whenBuildingRotateToOrBackwards")) && !av("whenBuildingRotateToRotateTurretX").isNullOrBlank()) {
                err(s.rawName, s.prop("whenBuildingRotateToOrBackwards")!!.line, "rotateTo_orBackwards:true 不能与 rotateTo_rotateTurretX 同时使用（Parser 2832 行）", "conflict-rotate-backwards")
            }
            // 动作内炮塔 / 投射物引用（Parser 2829 / 2879 行 throw）
            val turretRef = av("whenBuildingRotateToRotateTurretX")
            if (!turretRef.isNullOrBlank() && refMissing(turretRef, turretNames)) {
                err(s.rawName, s.prop("whenBuildingRotateToRotateTurretX")!!.line, "rotateTo_rotateTurretX 炮塔「$turretRef」未找到（Parser 2829 行）", "turret-ref-missing")
            }
            val groundTurret = av("fireTurretXAtGround")
            if (!groundTurret.isNullOrBlank() && refMissing(groundTurret, turretNames)) {
                err(s.rawName, s.prop("fireTurretXAtGround")!!.line, "fireTurretXAtGround 炮塔「$groundTurret」未找到（Parser 2889 行）", "turret-ref-missing")
            }
            val groundProj = av("fireTurretXAtGround_withProjectile")
            if (!groundProj.isNullOrBlank() && refMissing(groundProj, projectileNames)) {
                err(s.rawName, s.prop("fireTurretXAtGround_withProjectile")!!.line, "fireTurretXAtGround_withProjectile 投射物「$groundProj」未找到（Parser 2879 行）", "projectile-ref-missing")
            }
        }
    }

    /**
     * 收集当前单位及其 copyFrom 继承链上声明的内存变量名（归一化小写）。
     * 直接扫原始 prop（rawKey 保留 `@memory` 前缀），不依赖合并后键归一化，避免父模板声明丢失。
     */
    private fun collectDeclaredMemoryNames(doc: IniDocument, index: ProjectIndex): List<String> {
        // 原版把 @memory 与 [core]defineUnitMemory 注册进同一 variableMapping（Parser:1251-1270），
        // copyFrom 合并后继承来的声明同样生效；直接读取原版加载路径产出的合并结果，避免只跟单父链漏声明。
        val out = mutableListOf<String>()
        val merged = index.mergeUnit(doc).sections
        for ((_, props) in merged) {
            for ((rawKey, value) in props) {
                when {
                    rawKey.startsWith("@memory") -> {
                        val n = rawKey.substringAfter("@memory").trim().substringBefore(':').trim()
                        if (n.isNotEmpty()) out.add(n.lowercase(Locale.ROOT))
                    }
                    rawKey == "defineunitmemory" -> {
                        for (tok in splitCsv(value)) {
                            val parts = tok.trim().split(Regex("\\s+"), 2)
                            if (parts.size == 2) out.add(parts[1].lowercase(Locale.ROOT))
                        }
                    }
                }
            }
        }
        // 原文 @memory（保留大小写/下划线）也并入，兼容合并键归一化后前缀判断
        for (s in doc.sections) for (p in s.props) {
            if (p.rawKey.startsWith("@memory")) {
                val n = p.rawKey.substringAfter("@memory").trim().substringBefore(':').trim()
                if (n.isNotEmpty()) out.add(n.lowercase(Locale.ROOT))
            }
        }
        return out
    }
    /** 收集合并继承链上每个 @memory/defineUnitMemory 的 (变量名 -> 类型集合)，用于原版 addSingleDefine 的同类型放行/异类型报错。 */
    private fun collectDeclaredMemoryTypes(doc: IniDocument, index: ProjectIndex): Map<String, Set<String>> {
        val out = mutableMapOf<String, MutableSet<String>>()
        fun put(name: String, type: String) {
            if (name.isBlank()) return
            out.getOrPut(name.trim().lowercase(Locale.ROOT)) { mutableSetOf() }.add(type.trim().lowercase(Locale.ROOT))
        }
        val merged = index.mergeUnit(doc).sections
        for ((_, props) in merged) {
            for ((rawKey, value) in props) {
                when {
                    rawKey.startsWith("@memory") -> {
                        val n = rawKey.substringAfter("@memory").trim().substringBefore(':').trim()
                        put(n, value.substringAfter(':', value).trim().substringBefore(' '))
                    }
                    rawKey == "defineunitmemory" -> {
                        for (tok in splitCsv(value)) {
                            val parts = tok.trim().split(Regex("\\s+"), 2)
                            if (parts.size == 2) put(parts[1], parts[0])
                        }
                    }
                }
            }
        }
        for (s in doc.sections) for (p in s.props) {
            if (p.rawKey.startsWith("@memory")) {
                val n = p.rawKey.substringAfter("@memory").trim().substringBefore(':').trim()
                put(n, p.value.substringAfter(':', p.value).trim().substringBefore(' '))
            }
        }
        return out
    }
    fun mergeInherited(
        index: ProjectIndex,
        doc: IniDocument,
        stack: MutableSet<String>,
        errors: MutableList<ValidationIssue>
    ): Map<String, Map<String, String>> {
        val merged = index.mergeUnit(doc)
        merged.errors.forEach { e ->
            errors.add(ValidationIssue(
                IssueSeverity.WARNING, doc.file.absolutePath, 1, "core", e, "copyfrom-chain"
            ))
        }
        return merged.sections
    }
}
