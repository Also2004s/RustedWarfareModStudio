package com.rwmodstudio.feature.engine

import java.util.Locale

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
    // 枚举真值表（来源：RWX 逆向源码）
    // ======================================================================

    /**
     * 事件名枚举。来源：`custom/UnitEventType.java` 6-23 行（18 项）；
     * 解析入口 `CustomUnitConfigParser.java` 2977 行 `IniFile.parseEnum(..., UnitEventType.class)`。
     * 注：源码 parseEnum 未匹配会抛 ConfigParseException；但既有冒烟约定 `event-unknown` 为 WARNING，
     * 与 `BuiltInEngineSmokeTest.validatorCatchesBrokenCode` 保持一致，不随意改动级别。
     */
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
     * 既有约定 `movement-type-unknown` 为 WARNING。
     */
    private val movementTypes = setOf(
        "NONE", "LAND", "BUILDING", "AIR", "WATER", "HOVER", "OVER_CLIFF", "OVER_CLIFF_WATER"
    )

    /**
     * 攻击机动行为枚举。来源：`game/units/UnitBehaviorType.java`；
     * ini 键 `attackMovement`（`CustomUnitConfigParser.java` 2016-2026 行），忽略大小写。
     * 既有约定 `attack-movement-unknown` 为 WARNING。
     */
    private val attackMovementTypes = setOf("normal", "strafing", "moveaway", "bomber")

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
    private val spawnPointTypes = setOf(
        "emptyresourcepoolsasneutral", "emptyoroccupiedresourcepoolsasneutral",
        "mapcenterasneutral", "mapcentereachactiveteam", "spawnpointeachactiveteam"
    )

    /**
     * `[core]autoTriggerCheckRate` 合法值。来源：`custom/UpdateFrequency.java` 5-9 行；
     * 解析入口 `CustomUnitConfigParser.java` 1486 行 `getEnum(..., UpdateFrequency.class)` → ERROR。
     */
    private val updateFrequencies = setOf("everyframe", "every4frames", "every8frames")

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

    /** 裸布尔/逻辑关键字（非函数）。来源：`LogicBooleanLoader.java` 74-101 行运算符与字面量。 */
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
        "generationdelay", "generationactive", "resourcerate", "updateunitmemory", "updateunitmemoryrate",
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
        "dieonattack", "removeonattack", "isfixedfiring"
    )

    /** `[ai]` 键。来源：`CustomUnitConfigParser.java` 1889-1919 行。 */
    private val aiKeys = setOf(
        "useasbuilder", "useasattacker", "useasharvester", "useastransport", "aiupgradepriority", "buildpriority",
        "maxeachbase", "maxglobal", "noneglobalextrapriority", "noneinbaseextrapriority", "nonglobalextrapriority",
        "noninbaseextrapriority", "recommendedineachbasenum", "recommendedineachbasepriorityifunmet", "upgradedfrom",
        "lowprioritytargetforotherunits", "notpassivelytargetedbyotherunits", "aitags"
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
        "directdamage", "speed", "speedspread", "targetspeed", "targetspeedacceleration", "life", "drawsize", "drawtype",
        "frame", "sweepoffset", "sweepoffsetfromtargetradius", "sweepspeed", "areadamage", "arearadius", "areaexpandtime",
        "areahitairandlandatsametime", "areahitunderwateralways", "areaignoreunitscloserthan", "armourignoreamount",
        "ballistic", "ballisticdelaymoveheight", "ballisticheight", "beamimage", "beamimagestart", "beamimageend",
        "beamimageoffsetrate", "buildingdamagemultiplier", "color", "converthittosourceteam", "deflectionpower",
        "disableleadtargeting", "effectoncreate", "explodeeffect", "explodeeffectonshield", "flameweapon", "friendlyfire",
        "gravity", "hitsound", "image", "initialunguidedspeedheight", "initialunguidedspeedx", "initialunguidedspeedy",
        "instant", "instantreuselast", "instantreuselastacrossturrets", "instantreuselastalsochangeturretaim",
        "instantreuselastkeepareadamagelist", "interceptprojectileremovetargetlifeonly", "invisible", "largehiteffect",
        "lasereffect", "leadtargetingspeedcalculation", "lightcastonground", "lightcolor", "lightingeffect", "lightsize",
        "movewithparent", "mutator", "nukeweapon", "pushforce", "pushvelocity", "retargetinginflight", "retargetinginflightsearchdelay",
        "retargetinginflightsearchlead", "retargetinginflightsearchrange", "shadowframe", "shielddamagemultiplier",
        "shielddefectionmultiplier", "shouldrevealfog", "tags", "targetground", "targetgroundheightoffset",
        "targetgroundincludetargetheight", "targetgroundspread", "teamcolorratio", "teamcolorratiosourceratio",
        "teleportsource", "traileffect", "traileffectrate", "turnspeed", "turnspeedwhennear", "unloaduptoxunitsfromsource",
        "wobbleamplitude", "wobblefrequency", "autotargetingondeadtarget", "autotargetingondeadtargetlead",
        "autotargetingondeadtargetrange", "alwaysvisibleinfog", "ignoreparentshootdamagemultiplier", "spawnprojectilesonendoflife",
        "spawnunit"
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
        "targetheight", "targetheightrelative", "x", "y", "imagefoot", "imagefootshadow", "imageleg", "imageend", "imageendshadow"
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
        "unitshowninuiwithhpbbar", "unitshowninuiwithprogressbar", "displaytype", "displayremainingstockpile", "text",
        "textaddunitname", "textpostfix", "descriptionaddfromunit", "descriptionaddunitstats", "description", "buildspeed",
        "buildspeedignorefactoryspeedmodifiers", "whenbuildingcannotmove", "whenbuildingplayanimation", "whenbuildingrotateto",
        "whenbuildingrotatetoorbackwards", "whenbuildingrotatetowaittillrotated", "whenbuildingrotatetoaimatactiontarget",
        "whenbuildingrotatetorotaturretx", "whenbuildingtriggeraction", "converttokeepcurrenttags", "converttokeepcurrentfields",
        "extralaghidinginui", "tech", "forcenano", "addactioncooldowntime", "addactioncooldownapplytoactions", "addallactioncooldowntime",
        "clearallactioncooldowns", "addallactioncooldownstime", "setunitmemory", "updateunitmemory", "clearunitmemory", "setunitstats", "resettodefaultstats",
        "spawnunits", "produceunits", "sendmessageto", "sendmessagewithdata", "sendmessagewithtags", "resourceamount",
        "resourceamountsetvalue", "resourceamountaddotherresource", "resourceamountmultiplyby", "setresourceswithlogic",
        "addresourceswithlogic", "takeresources", "takeresourcesdiscardcollected", "takeresourcesincludeparent",
        "takeresourcesincludeunitsintransport", "takeresourcesincludeunitswithinrange", "takeresourcesexcludeunitswithoutallresources",
        "takeresourcesexcludeunitswithouttags", "takeresourcesexcludeunitswiththeseresources", "takeresourceskeepresourcesontarget",
        "takeresourcesmaxunits", "takeresourcesdirecttransferstoppingatzero", "takeresourcetriggeractionforeach",
        "takeresourcetriggeractionifanycollected", "takeresourcetriggeractionifnonecollected", "takeresourcessearchonly",
        "takeresourcesexcludeunitswithoutcustomtarget1equalto", "takeresourcessavefirstunittocustomtarget1", "takeresourcessavefirstunittocustomtarget2",
        "deleteself", "setbuilt", "teleportto", "teleporttoactiontarget", "playanimation", "playanimationifnotplaying",
        "playanimationlowpriority", "stoplastanimation", "finishplayinglastanimation", "addunitsintotransport", "spawnunit",
        "attachmentsaddnewunits", "attachmentsdeletenumunits", "attachmentsdisconnect", "attachmentsunload", "addwaypoint",
        "addwaypointpositionfromaction", "addwaypointpositionoffsetfromself", "addwaypointpositionrandomoffsetfromself",
        "addwaypointpositionrelativeoffsetfromself", "addwaypointtargetfromreference", "addwaypointtargetnearestunitmaxrange",
        "addwaypointtargetnearestunittagged", "addwaypointtargetrandomunitmaxrange", "addwaypointtargetrandomunittagged",
        "addwaypointprepend", "addwaypointmaxtime", "addwaypointtriggeractioniffailed", "addwaypointtriggeractionifmatched",
        "clearactivewaypoint", "clearallwaypoints", "switchtoteam", "switchtoneutralteam", "switchtoaggressiveteam",
        "addglobalteamtags", "removeglobalteamtags", "temporarilyaddtags", "temporarilyremovetags", "setbodyrotation", "setheight",
        "setcustomtarget1", "setcustomtarget2", "swapcustomtarget1and2", "offsetselfabsolute", "shrinkarrays", "transporttargetnow",
        "startunloadingtransport", "forceunloadtransportnow", "forceunloadtransportnowonlyonslot", "oncreatespawnunitof",
        "autotrigger", "autotriggeronevent", "autotriggeroneventrecursionlimit"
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
        "name", "pos", "tech", "forcenano", "isvisible", "islocked", "extralaghidinginui"
    )

    /** `[attachment_*]` 键。来源：`custom/hooks/AttachmentManagerHook.java`。 */
    private val attachmentKeys = setOf(
        "addtransportedunits", "alwaysallowedtoattackparentsmaintarget", "attachment", "canattack", "canbeattackedanddamaged",
        "createincompleteifparentis", "deattachifwantingtomove", "freezelegmovement", "height", "hidden", "hidehp", "idledir",
        "idledirreversing", "isunselectable", "isunselectableastarget", "isvisible", "keepalivewhenparentdies",
        "keepwaypointsneedingmovement", "lockdir", "locklegmovement", "lockrotation", "onconvertkeepexistingunitinsameslot",
        "oncreatespawnunitof", "onlyattackparentsmaintarget", "onparentteamchangekeepcurrentteam", "prioritizeparentsmaintarget",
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
        "unitshowninuiwithhpbbar", "unitshowninuiwithprogressbar", "displayremainingstockpile", "buildspeedignorefactoryspeedmodifiers",
        "whenbuildingcannotmove", "whenbuildingrotatetoorbackwards", "whenbuildingrotatetoaimatactiontarget",
        "converttokeepcurrenttags", "forcenano", "showrangeuiguide", "friendlyfire", "flameweapon", "instant", "nukeweapon",
        "invisible", "alwaysvisibleinfog", "disableleadtargeting", "movewithparent", "teleportsource", "shouldrevealfog",
        "isfixedfiring", "dieonattack", "removeonattack"
    )

    /** 颜色键（源码用 `iniFile.getColorAsInt(...)`，非法颜色原版抛异常 → ERROR）。 */
    private val colorKeys = setOf("shootlight", "iconextracolor", "color", "lightcolor", "displaycolor")

    /** 引用：单位名（可解析到当前项目或原版/其他模组）。未解析到 → WARNING（UnitTypeReference 运行期再解析）。 */
    private val unitRefKeys = setOf(
        "convertto", "whenbuildingtemporarilyconvertto", "guibuildunit", "aiconsidersameasbuilding", "unitshowninui",
        "descriptionaddfromunit", "descriptionaddunitstats", "textaddunitname", "spawnunits", "produceunits",
        "unitsspawnedondeath", "spawnunit", "addunitsintotransport", "oncreatespawnunitof"
    )

    /** 引用：炮塔名（解析到本文件 [turret_*] 节）。 */
    private val turretRefKeys = setOf("setmainturretas", "whenbuildingrotatetorotaturretx", "fireturretxatground", "fireturretxatselfondeath")

    /** 引用：投射物名（解析到本文件 [projectile_*] 节）。 */
    private val projectileRefKeys = setOf("projectile", "altprojectile", "fireturretxatgroundwithprojectile")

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
        "moveyaxisscaling"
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
        "moveyaxisscaling" to NumericRule(min = 0.0, exclusiveMin = true, int = false, label = "Y 轴缩放")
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
            val seenKeys = mutableMapOf<String, Int>()
            for (p in s.props) {
                val first = seenKeys[p.key]
                if (first != null) {
                    add(IssueSeverity.WARNING, p.line, s.rawName, "节内重复属性 ${p.rawKey}（第一次出现在第 $first 行），后者覆盖前者", "duplicate-key")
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

        // 已声明的 @memory 变量名
        val declaredMemory = mutableSetOf<String>()
        for (s in doc.sections) {
            for (p in s.props) {
                if (p.rawKey.startsWith("@memory")) {
                    val memName = p.rawKey.substringAfter("@memory").trim().substringBefore(':').trim()
                    if (memName.isNotEmpty()) declaredMemory.add(memName.lowercase(Locale.ROOT))
                }
            }
        }

        val reportedUnsupported = mutableMapOf<String, Int>()

        for (s in doc.sections) {
            val bucket = bucketFor(s.name)
            val knownKeys = if (bucket != null) knownKeysFor(bucket) else emptySet()
            for (p in s.props) {
                val key = p.key
                val value = p.value
                val sec = s.rawName

                // ---- 数值校验（源码解析失败抛异常 → ERROR；范围/整数只按源码 throw 校验）----
                if (key in numericParseKeys || numericRules.containsKey(key)) {
                    val rule = numericRules[key]
                    if (!containsLogicPlaceholder(value)) {
                        val d = parseEngineNumber(value)
                        if (d == null) {
                            add(IssueSeverity.ERROR, p.line, sec, "${p.rawKey}（${rule?.label ?: "数值"}）应为数字，当前为「${value.take(40)}」", "numeric-invalid")
                        } else if (rule != null && rule.int && d != d.toInt().toDouble()) {
                            add(IssueSeverity.ERROR, p.line, sec, "${p.rawKey}（${rule.label}）应为整数，当前为「$value」", "numeric-int")
                        } else if (rule != null && rule.min.isFinite() &&
                            ((rule.exclusiveMin && d <= rule.min) || (!rule.exclusiveMin && d < rule.min))
                        ) {
                            add(IssueSeverity.ERROR, p.line, sec, "${p.rawKey}（${rule.label}）取值不合理：$value", "numeric-range")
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
                if (key in booleanKeys && !isPlaceholderValue(value) && key !in logicBooleanKeys) {
                    val v = value.trim().lowercase(Locale.ROOT)
                    if (v !in setOf("true", "false", "1", "0")) {
                        add(IssueSeverity.ERROR, p.line, sec, "${p.rawKey} 应为 true/false（或 1/0），当前为「$value」", "boolean-invalid")
                    }
                }

                // ---- 颜色键 ----
                if (key in colorKeys && !isPlaceholderValue(value)) {
                    if (!isColorValue(value.trim())) {
                        add(IssueSeverity.ERROR, p.line, sec, "${p.rawKey} 不是合法颜色值：「$value」（支持 #RRGGBB / #AARRGGBB / 0x...）", "color-invalid")
                    }
                }

                // ---- 枚举键 ----
                when (key) {
                    "movementtype" -> if (!isPlaceholderValue(value)) {
                        val mv = value.trim().uppercase(Locale.ROOT)
                        if (mv !in movementTypes) {
                            add(IssueSeverity.WARNING, p.line, sec, "movementType「$value」不在源码枚举内（可选：${movementTypes.joinToString("/")}）", "movement-type-unknown")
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
                        val dv = value.trim().lowercase(Locale.ROOT)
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
                        val sv = value.trim().lowercase(Locale.ROOT)
                        if (sv !in spawnPointTypes) {
                            add(IssueSeverity.ERROR, p.line, sec, "onNewMapSpawn「$value」不合法（可选：${spawnPointTypes.joinToString("/")}）", "enum-invalid")
                        }
                    }
                    "autotriggercheckrate" -> if (!isPlaceholderValue(value)) {
                        val uv = value.trim().lowercase(Locale.ROOT)
                        if (uv !in updateFrequencies) {
                            add(IssueSeverity.ERROR, p.line, sec, "autoTriggerCheckRate「$value」不合法（可选：everyFrame/every4Frames/every8Frames）", "enum-invalid")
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
                        validateLogicFunctions(value, p.line, sec, p.rawKey) { sev, msg, rule -> add(sev, p.line, sec, msg, rule) }
                    }
                }

                // ---- 引用校验：动作 / 单位 / 炮塔 / 投射物 ----
                if (key in actionRefKeys) {
                    checkActionRefs(value, actionNames, actionIds) { sev, msg, rule -> add(sev, p.line, sec, msg, rule) }
                }
                if (key in unitRefKeys || Regex("""^(builtfrom|canbuild)\d*name$""").matches(key)) {
                    checkUnitRefs(index, coreNames, value) { sev, msg, rule -> add(sev, p.line, sec, msg, rule) }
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
                    val typeToken = value.substringAfter(':', value).trim().substringBefore(' ').lowercase(Locale.ROOT)
                    if (typeToken.isEmpty()) {
                        add(IssueSeverity.WARNING, p.line, sec, "@memory 格式应为「名字: 类型」，当前为「$value」", "memory-format")
                    } else if (typeToken !in memoryTypes) {
                        add(IssueSeverity.WARNING, p.line, sec, "@memory 类型「$typeToken」未识别（常见：number/boolean/string/unit/文本，及对应数组形式）", "memory-type")
                    }
                    val memName = p.rawKey.substringAfter("@memory").trim().substringBefore(':').trim().lowercase(Locale.ROOT)
                    if (memName.isNotEmpty() && declaredMemory.count { it == memName } > 1) {
                        add(IssueSeverity.WARNING, p.line, sec, "@memory 变量「${p.rawKey}」重复声明", "memory-duplicate")
                    }
                }

                // ---- 图片存在性（SHADOW:/CORE:/SHARED: 等前缀由 ProjectIndex.hasProjectAsset 兜底，依赖线路 L 语义）----
                if (key in imageKeys) {
                    if (!isTemplate && !index.hasProjectAsset(value)) {
                        add(IssueSeverity.WARNING, p.line, sec, "${p.rawKey} 指向的图片未找到：$value（相对项目根/单位目录找不到，CORE:/SHARED:/SHADOW: 由内置原版资源兜底）", "image-missing")
                    }
                }

                // ---- hiddenAction 节写 isVisible 无效（源码 2745-2749 行：抛异常）----
                if (s.name.startsWith("hiddenAction", true) && key == "isvisible") {
                    add(IssueSeverity.WARNING, p.line, sec, "hiddenAction 节写 isVisible 无效（该节定义上就是隐藏动作，不会显示在面板）", "hidden-isvisible")
                }

                if (key == "addactioncooldownapplytoactions" && value.equals("true", true) &&
                    s.prop("addActionCooldownTime") == null) {
                    add(IssueSeverity.WARNING, p.line, sec, "启用了 addActionCooldownApplyToActions，但当前节没有 addActionCooldownTime", "action-cooldown")
                }
                if (key == "alsotriggeractionrepeat" && s.prop("alsoTriggerAction") == null) {
                    add(IssueSeverity.WARNING, p.line, sec, "设置了 alsoTriggerActionRepeat，但当前节没有 alsoTriggerAction", "also-trigger")
                }

                // ---- 未知键（源码静默忽略未识别键 → WARNING）；媒体/未模拟键不在此拦截 ----
                if (bucket != null && !isSpecialKey(p.rawKey, key) && key !in knownKeys &&
                    key !in mediaKeys && key !in unsupportedKeys) {
                    add(IssueSeverity.WARNING, p.line, sec, "未在源码解析表中的键「${p.rawKey}」（可能是拼写错误，或属于尚未被验证器收录的辅助类）", "unknown-key")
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
            report(IssueSeverity.WARNING, "$rawKey 为空", "event-empty")
            return
        }
        for (part in parts) {
            val event = normalizeIniKey(part.substringBefore('('))
            if (event.isNotEmpty() && event !in eventNames) {
                report(IssueSeverity.WARNING, "$rawKey 中的事件「$event」不在源码 UnitEventType 枚举内（可能是新版本事件或拼写错误）", "event-unknown")
            }
            if (part.contains('(') && !part.endsWith(")")) {
                report(IssueSeverity.ERROR, "$rawKey 事件参数括号未闭合：$part", "event-paren")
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

    private fun checkUnitRefs(index: ProjectIndex, coreNames: Set<String>, raw: String, report: (IssueSeverity, String, String) -> Unit) {
    for (token in refTokens(raw)) {
        val lower = token.lowercase(Locale.ROOT)
        if (index.resolveUnitRef(token) == null && lower !in coreNames) {
            report(IssueSeverity.WARNING, "引用的单位「$token」未在当前项目中找到（可能依赖原版/其他模组）", "unit-ref-missing")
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
        // 1) [core] copyFrom：文件级继承，指向另一个单位/模板文件
        val copyProp = doc.section("core")?.prop("copyFrom")
        val raw = copyProp?.value?.trim().orEmpty()
        if (raw.isNotEmpty()) {
            val target = index.resolveUnitRef(raw)
            if (target == null) {
                issues.add(ValidationIssue(
                    IssueSeverity.ERROR, doc.file.absolutePath, copyProp!!.line, "core",
                    "copyFrom 指向的模板/单位「$raw」未在项目中找到（检查文件名、路径或是否缺少原版/其他模组依赖）", "copyfrom-missing"
                ))
            } else {
                val visited = mutableSetOf(doc.file.absolutePath.lowercase(Locale.ROOT), target.file.absolutePath.lowercase(Locale.ROOT))
                var cur: IniDocument? = target
                var guard = 0
                while (cur != null && guard++ < 16) {
                    val nextRaw = cur.copyFromValue()?.trim().orEmpty()
                    if (nextRaw.isEmpty()) break
                    val next = index.resolveUnitRef(nextRaw)
                    if (next == null) {
                        issues.add(ValidationIssue(
                            IssueSeverity.WARNING, cur.file.absolutePath, cur.section("core")?.prop("copyFrom")?.line ?: 1, "core",
                            "继承链中的 copyFrom「$nextRaw」未找到（来自 ${cur.file.name}）", "copyfrom-chain-missing"
                        ))
                        break
                    }
                    if (!visited.add(next.file.absolutePath.lowercase(Locale.ROOT))) {
                        issues.add(ValidationIssue(
                            IssueSeverity.ERROR, cur.file.absolutePath, cur.section("core")?.prop("copyFrom")?.line ?: 1, "core",
                            "copyFrom 继承链存在循环引用（涉及 ${next.file.name}）", "copyfrom-cycle"
                        ))
                        break
                    }
                    cur = next
                }
            }
        }

        // 2) 普通节里的 copyFrom：指向同一个文件内的另一个节
        for (s in doc.sections) {
            if (s.name == "core") continue
            val cp = s.prop("copyFrom") ?: continue
            val target = resolveLocalSection(doc, s, cp.value)
            if (target == null) {
                issues.add(ValidationIssue(
                    IssueSeverity.ERROR, doc.file.absolutePath, cp.line, s.rawName,
                    "节内 copyFrom 指向同文件的节「${cp.value}」未找到（按完整节名或 _后缀 匹配）", "copyfrom-section-missing"
                ))
            } else {
                val seen = mutableSetOf(s.name)
                var cur: IniSection? = target
                var guard = 0
                while (cur != null && guard++ < 16) {
                    if (!seen.add(cur.name)) {
                        issues.add(ValidationIssue(
                            IssueSeverity.ERROR, doc.file.absolutePath, cp.line, s.rawName,
                            "节内 copyFrom 存在循环引用：[${s.rawName}] -> [${cur.rawName}]", "copyfrom-section-cycle"
                        ))
                        break
                    }
                    val next = cur.prop("copyFrom") ?: break
                    cur = resolveLocalSection(doc, cur, next.value)
                }
            }
        }
    }

    fun resolveLocalSection(doc: IniDocument, from: IniSection, rawValue: String): IniSection? {
        val v = rawValue.trim().trim('"', '\'').lowercase(Locale.ROOT)
        if (v.isEmpty()) return null
        val candidates = doc.sections.filter { it.name != from.name && (it.name == v || it.name.endsWith("_$v")) }
        return candidates.lastOrNull()
    }

    fun mergeInherited(
        index: ProjectIndex,
        doc: IniDocument,
        stack: MutableSet<String>,
        errors: MutableList<ValidationIssue>
    ): Map<String, Map<String, String>> {
        val key = doc.file.absolutePath.lowercase(Locale.ROOT)
        if (!stack.add(key)) return emptyMap()
        val parentMerged: Map<String, Map<String, String>> = doc.copyFromValue()?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { index.resolveUnitRef(it) }
            ?.takeIf { it.file.absolutePath.lowercase(Locale.ROOT) != key }
            ?.let { mergeInherited(index, it, stack, errors) }
            ?: emptyMap()

        val result = linkedMapOf<String, MutableMap<String, String>>()
        for ((sec, props) in parentMerged) result[sec] = props.toMutableMap()

        val localCache = mutableMapOf<String, MutableMap<String, String>>()
        val visiting = mutableSetOf<String>()
        fun resolveSection(s: IniSection): MutableMap<String, String> {
            localCache[s.name]?.let { return it }
            if (!visiting.add(s.name)) return linkedMapOf()
            val m = linkedMapOf<String, String>()
            parentMerged[s.name]?.let { m.putAll(it) }
            if (s.name != "core") {
                val cp = s.prop("copyFrom")
                if (cp != null) {
                    val src = resolveLocalSection(doc, s, cp.value)
                    if (src != null && src.name != s.name) m.putAll(resolveSection(src))
                }
            }
            for (p in s.props) {
                if (p.key != "copyfrom") m[p.key] = p.value
            }
            visiting.remove(s.name)
            localCache[s.name] = m
            return m
        }
        for (s in doc.sections) {
            result[s.name] = resolveSection(s)
        }
        stack.remove(key)
        return result
    }
}
