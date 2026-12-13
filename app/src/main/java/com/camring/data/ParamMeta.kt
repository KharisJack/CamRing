package com.camring.data

/**
 * 参数的中文名 / 分组 / 取值翻译。
 *
 * ## 为什么这张表可以手写
 *
 * 参数**有哪几项、每项有哪些值**全部来自相机的 `cmd=3031` 菜单树，
 * 这一层一个字都不写死（见 `CameraSession.loadParams`）。这里只补两件
 * 相机不会给的事：
 *
 * 1. **中文名**：相机只给 `WB` / `COLOR_EFFECT` 这种语义名；
 * 2. **走哪个分组**：D9 Ultra 手机 App 里这些项是分栏摆在「画质 / 色彩 /
 *    拍摄 / 机身」四处的，手表上一屏根本放不下 16 行，必须跟着分组走。
 *
 * 键必须对得上真机回包的 `<Cmd>`。对不上时 `of()` 会退回相机的语义名，
 * 页面照样能看，只是英文 —— 不会因为这里少写一行就少一项功能。
 */
object ParamMeta {

    enum class Group(val title: String) {
        IMAGE("画质"),
        COLOR("色彩"),
        SHOOT("拍摄"),
        BODY("机身"),
    }

    data class Meta(
        val label: String,
        val group: Group,
        /** 一句话说明，用在二级页标题下面。空则显示「n 个可选值」。 */
        val hint: String = "",
        /** 取值 `Id` → 中文。没收录的原样显示。 */
        val values: Map<String, String> = emptyMap(),
        /** 是否两态开关，直接在列表里切换，不用进二级页。 */
        val toggle: Boolean = false,
    )

    /** 30 种滤镜的中文名。D9 Ultra 的滤镜名是品牌方定的，不是直译。 */
    private val FILTERS = mapOf(
        "NORMAL" to "原图",
        "VIVID" to "鲜艳",
        "JAPAN" to "日系",
        "DOPAMINE" to "多巴胺",
        "LOLITA_STYLE" to "洛丽塔",
        "CCD_EXPOSURE" to "CCD 胶片",
        "FOREST_GREEN" to "森林绿",
        "CREAM" to "奶油",
        "INS_KOREAN_STYLE" to "韩系",
        "RETRO" to "复古",
        "NOSTALGIA" to "怀旧",
        "TWILIGHT" to "暮光",
        "Y2K_STYLE" to "Y2K",
        "OLYMPUS_BLUE" to "奥林巴斯蓝",
        "WARM" to "暖调",
        "VIBRANT_FOOD" to "美食",
        "MILKY_GREEN" to "奶绿",
        "FILM_MOVIE" to "电影",
        "COLD" to "冷调",
        "TIPSY_PINK" to "微醺粉",
        "TRANSLUCENT_WHITE_SKIN" to "冷白皮",
        "HONG_KONG_STYLE" to "港风",
        "CYBER_STYLE" to "赛博",
        "SILENT_FILM" to "默片",
        "FRESH" to "清新",
        "PIXEL_YELLOW" to "像素黄",
        "RETRO_GRAY" to "复古灰",
        "TRENDY_TOY_RED" to "潮玩红",
        "ELECTRIC_BLUE" to "电光蓝",
        "LIGHT_SPEED_PURPLE" to "光速紫",
    )

    private val WB = mapOf(
        "AUTO" to "自动",
        "DAYLIGHT" to "日光",
        "CLOUDY" to "阴天",
        "FLUORESCENT" to "荧光灯",
        "TUNGSTEN" to "白炽灯",
    )

    private val PHOTO_SIZE = mapOf(
        "64M" to "6400 万",
        "48M" to "4800 万",
        "48M(HD)" to "4800 万·高清",
        "36M" to "3600 万",
        "32M(HD)" to "3200 万·高清",
        "21M" to "2100 万",
        "16M" to "1600 万",
        "16M(HD)" to "1600 万·高清",
        "12M" to "1200 万",
        "12M(HD)" to "1200 万·高清",
        "8M" to "800 万",
        "5M" to "500 万",
    )

    private val ONOFF = mapOf("OFF" to "关", "ON" to "开")

    private val QUALITY = mapOf("ECONOMY" to "经济", "NORMAL" to "标准", "FINE" to "精细")

    private val SHARPNESS = mapOf("STRONG" to "强", "NORMAL" to "标准", "SOFT" to "柔和")

    private val METERING = mapOf(
        "MATRIX" to "矩阵",
        "AVERAGE" to "平均",
        "SPOT" to "点测光",
        "CENTER" to "中央重点",
    )

    private val MIRROR = mapOf("OFF" to "关", "MIRROR_X" to "水平镜像", "MIRROR_Y" to "垂直翻转")

    private val DATE_IMPRINT = mapOf("OFF" to "关", "ON" to "开", "DATETIME" to "日期时间")

    private val POWER_OFF = mapOf(
        "OFF" to "不关", "3MIN" to "3 分钟", "5MIN" to "5 分钟", "10MIN" to "10 分钟",
    )

    private val BACKLIGHT = mapOf(
        "OFF" to "常亮", "1MIN" to "1 分钟", "3MIN" to "3 分钟",
        "5MIN" to "5 分钟", "10MIN" to "10 分钟",
    )

    private val LANGUAGE = mapOf(
        "EN" to "英文", "SC" to "简体中文", "TC" to "繁体中文", "FR" to "法语",
        "DE" to "德语", "ES" to "西班牙语", "IT" to "意大利语", "RU" to "俄语",
    )

    private val TABLE: Map<Int, Meta> = linkedMapOf(
        1002 to Meta("照片尺寸", Group.IMAGE, "越大越占空间，64M 单张约 20MB", PHOTO_SIZE),
        9987 to Meta("照片画质", Group.IMAGE, "压缩率，精细最不易看出压缩痕", QUALITY),
        9990 to Meta("ISO 感光度", Group.IMAGE, "自动以外越高越亮、噪点越多", emptyMap()),
        2005 to Meta("曝光补偿", Group.IMAGE, "整体提亮或压暗，不改快门", emptyMap()),
        9893 to Meta("测光方式", Group.IMAGE, "决定按哪块区域算亮度", METERING),
        9991 to Meta("白平衡", Group.COLOR, "色温倾向，自动在室内常偏黄", WB),
        9986 to Meta("滤镜", Group.COLOR, "机内直出色彩风格", FILTERS),
        9985 to Meta("锐度", Group.COLOR, "机内加锐强度", SHARPNESS),
        5992 to Meta("实况照片", Group.SHOOT, "按下前后各录一段视频", ONOFF, toggle = true),
        2023 to Meta("镜像翻转", Group.SHOOT, "自拍时常用水平镜像", MIRROR),
        2008 to Meta("视频日期水印", Group.SHOOT, "烧进画面的时间戳", DATE_IMPRINT),
        // ── 录像档的独立一套（真机 3031 里 5996–6000 就是 9985–9990 的录像版）──
        // 名字前面加「录像·」，因为这两套在同一页上并存时会看起来像重复项；
        // 实际上拍照档只显示 9985–9991，录像档只显示 5996–6000。
        5998 to Meta("录像·白平衡", Group.COLOR, "只影响视频，拍照用的是另一档", WB),
        6000 to Meta("录像·滤镜", Group.COLOR, "机内直出色彩风格（视频）", FILTERS),
        5996 to Meta("录像·锐度", Group.COLOR, "机内加锐强度（视频）", SHARPNESS),
        5999 to Meta("录像·曝光", Group.IMAGE, "只影响视频的亮度补偿", emptyMap()),
        5997 to Meta("录像·ISO", Group.IMAGE, "只影响视频的感光度", emptyMap()),
        2013 to Meta("录像码率", Group.IMAGE, "越高越清楚，文件也越大", emptyMap()),
        2002 to Meta("录像分辨率", Group.IMAGE, "视频画幅由它决定（16:9）", emptyMap()),
        3103 to Meta("防闪烁", Group.BODY, "室内灯下有条纹就换一档", emptyMap()),
        3105 to Meta("按键音", Group.BODY, "", ONOFF, toggle = true),
        9992 to Meta("屏幕息屏", Group.BODY, "相机自己屏幕的熄灭时间", BACKLIGHT),
        3007 to Meta("自动关机", Group.BODY, "闲置多久自动断电", POWER_OFF),
        3008 to Meta("相机语言", Group.BODY, "只改相机屏幕，不影响本 App", LANGUAGE),
    )

    /** 显示顺序：分组内按这里的顺序，未收录的按相机给的顺序排在组尾。 */
    val ORDER: Map<Int, Int> = TABLE.keys.withIndex().associate { (i, cmd) -> cmd to i }

    fun of(cmd: Int, fallbackKey: String): Meta =
        TABLE[cmd] ?: Meta(fallbackKey.ifBlank { "参数 $cmd" }, Group.BODY)

    /** 取值 `Id` → 中文；没收录就原样返回（数字型参数走这条路）。 */
    fun translate(meta: Meta, id: String): String = meta.values[id] ?: id
}
