package com.camring

import com.camring.bridge.LinkBridge
import com.camring.net.NovatekClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 相机 `cmd=3015` 的返回体解析。
 *
 * 参数核对自 `libadselink.so`(arm64) 的 `Nvt_GetFileList`（`0xce2a8`）：
 * 两个 vsnprintf 模板都是 `cmd=3015`，四参形态带 `str/offset/count/order`。
 * 解析器在 `0xd0c60`，`mxmlFindElement` 的标签址全是立即数，读的是
 * `File`（`0x288903`）而不是 `ALLFile`。两种都兼容，所以这里两个都测。
 */
class NovatekParseTest {

    /** so 里真实读的形态：`<File>` 直接平铺，不带 `<ALLFile>` 外层。 */
    private val xmlNoWrapper = """
        <?xml version="1.0" encoding="UTF-8" ?>
        <Function>
        <Cmd>3015</Cmd>
        <Status>0</Status>
        <File>
        <NAME>100_0001.JPG</NAME>
        <FPATH>A:\DCIM\100PTDC\100_0001.JPG</FPATH>
        <SIZE>4194304</SIZE>
        <TIMECODE>1730000000</TIMECODE>
        <TIME>2026/10/31 13:00:00</TIME>
        <ATTR>0</ATTR>
        </File>
        <File>
        <NAME>100_0002.JPG</NAME>
        <FPATH>A:\DCIM\100PTDC\100_0002.JPG</FPATH>
        <SIZE>2097152</SIZE>
        <TIMECODE>1730000100</TIMECODE>
        <ATTR>0</ATTR>
        <LIVMOVPATH>A:\DCIM\100PTDC\100_0002.MOV</LIVMOVPATH>
        <MOVSIZE>1200000</MOVSIZE>
        </File>
        <File>
        <NAME>100_0003.MP4</NAME>
        <FPATH>A:\DCIM\100PTDC\100_0003.MP4</FPATH>
        <SIZE>19503104</SIZE>
        <TIMECODE>1730000200</TIMECODE>
        <ATTR>0</ATTR>
        </File>
        </Function>
    """.trimIndent()

    /** 回执里的旧形态：`<ALLFile>` 外层。留着防换固件版本。 */
    private val xml = """
        <?xml version="1.0" encoding="UTF-8" ?>
        <ALLFile>
        <File>
        <NAME>100_0001.JPG</NAME>
        <FPATH>\DCIM\100PTDC\100_0001.JPG</FPATH>
        <SIZE>4194304</SIZE>
        <TIMECODE>1730000000</TIMECODE>
        <TIME>2026/10/31 13:00:00</TIME>
        <ATTR>0</ATTR>
        </File>
        <File>
        <NAME>100_0002.JPG</NAME>
        <FPATH>\DCIM\100PTDC\100_0002.JPG</FPATH>
        <SIZE>2097152</SIZE>
        <TIMECODE>1730000100</TIMECODE>
        <TIME>2026/10/31 13:01:40</TIME>
        <ATTR>0</ATTR>
        <LIVMOVPATH>\DCIM\100PTDC\100_0002.MOV</LIVMOVPATH>
        <MOVSIZE>1200000</MOVSIZE>
        </File>
        <File>
        <NAME>100_0003.MP4</NAME>
        <FPATH>\DCIM\100PTDC\100_0003.MP4</FPATH>
        <SIZE>19503104</SIZE>
        <TIMECODE>1730000200</TIMECODE>
        <TIME>2026/10/31 13:03:20</TIME>
        <ATTR>0</ATTR>
        </File>
        </ALLFile>
    """.trimIndent()

    @Test
    fun parsesThreeFiles() {
        assertEquals(3, NovatekClient.parseList("192.168.1.254", xml).size)
    }

    /**
     * 最关键的一条：so 的解析器读 `<File>`，<Function> 外壳里直接平铺也能解。
     * 之前只认 `<ALLFile><File>`，若相机真的不回外层，列表就恒为 0 张。
     */
    @Test
    fun parsesFileWithoutAllFileWrapper() {
        val files = NovatekClient.parseList("192.168.1.254", xmlNoWrapper)
        assertEquals(3, files.size)
        assertEquals("100_0001.JPG", files[0].name)
        assertEquals("http://192.168.1.254/DCIM/100PTDC/100_0001.JPG", files[0].downloadUrl)
        assertEquals(LinkBridge.TYPE_LIVE, files[1].type)
        assertEquals("http://192.168.1.254/DCIM/100PTDC/100_0002.MOV", files[1].liveVideoUrl)
        assertEquals(LinkBridge.TYPE_VIDEO, files[2].type)
    }

    /** `TIME` 和 `TIMECODE` 是同一字段的两个标签名（`0xd0cdc` / `0xd0d00`）。 */
    @Test
    fun timeTagFallsBackToTimecode() {
        val onlyTime = """
            <File><NAME>a.jpg</NAME><FPATH>A:\x\a.jpg</FPATH><TIME>1700000000</TIME></File>
        """.trimIndent()
        assertEquals(1700000000L, NovatekClient.parseList("h", onlyTime)[0].timestamp)
    }

    @Test
    fun fatPathBecomesUrl() {
        val f = NovatekClient.parseList("192.168.1.254", xml)[0]
        assertEquals("100_0001.JPG", f.name)
        assertEquals(4194304L, f.size)
        assertEquals(1730000000L, f.timestamp)
        assertEquals("http://192.168.1.254/DCIM/100PTDC/100_0001.JPG", f.downloadUrl)
        assertEquals(LinkBridge.TYPE_PHOTO, f.type)
    }

    /** 缩略图走 `cmd=4003`（so 里 `%s%s` 现拼的），不能拿 1920×1080 原图当缩略图。 */
    @Test
    fun thumbUsesCmd4001() {
        val f = NovatekClient.parseList("192.168.1.254", xml)[0]
        assertTrue("缩略图应走 cmd=4001: ${f.thumbUrl}", f.thumbUrl.contains("cmd=4001"))
        assertTrue("缩略图要带源路径: ${f.thumbUrl}", f.thumbUrl.contains("/DCIM/100PTDC/100_0001.JPG"))
        assertFalse("4003 是删文件，不许出现: ${f.thumbUrl}", f.thumbUrl.contains("4003"))
    }

    @Test
    fun livePhotoCarriesCompanionVideo() {
        val f = NovatekClient.parseList("192.168.1.254", xml)[1]
        assertEquals(LinkBridge.TYPE_LIVE, f.type)
        assertTrue(f.livePhoto)
        assertEquals("http://192.168.1.254/DCIM/100PTDC/100_0002.MOV", f.liveVideoUrl)
        assertEquals(1200000L, f.liveVideoLength)
    }

    @Test
    fun videoByExtension() {
        val f = NovatekClient.parseList("192.168.1.254", xml)[2]
        assertEquals(LinkBridge.TYPE_VIDEO, f.type)
    }

    /**
     * 回执给的 FPATH 实际样例带盘符：`A:\DCIM\100PTDC\100_0001.JPG`
     * （格式串 `0x7fe2c4`，`%c:\%s\%s` + `%03d_%04d`）。
     * `/A:/DCIM/...` 也能过，但冒号可能被当主机分隔符，所以一律剥掉。
     */
    @Test
    fun driveLetterIsStripped() {
        val withDrive = xml.replace("\\DCIM", "A:\\DCIM")
        val f = NovatekClient.parseList("192.168.1.254", withDrive)[0]
        assertEquals("http://192.168.1.254/DCIM/100PTDC/100_0001.JPG", f.downloadUrl)
    }

    /** 反斜杠换成正斜杠（不编码成 `%5C`），中文与空格才走 percent-encode。 */
    @Test
    fun backslashBecomesSlashNotEscaped() {
        val u = NovatekClient.urlOf("192.168.1.254", "\\DCIM\\100PTDC\\照 1.JPG", "x.JPG")
        assertTrue("不该出现 %5C: $u", !u.contains("%5C"))
        assertTrue("路径分隔符应是 /: $u", u.startsWith("http://192.168.1.254/DCIM/100PTDC/"))
    }

    /** `cmd=3020` 的状态字 → 人话。回执标注除 -21 外都是「高」。 */
    @Test
    fun recStatusWords() {
        assertEquals("空闲", NovatekClient.recText(0))
        assertEquals("录制中", NovatekClient.recText(1))
        assertEquals("忙/未就绪", NovatekClient.recText(2))
        assertEquals("卡满", NovatekClient.recText(-6))
        assertEquals("写错误", NovatekClient.recText(-7))
        assertEquals("卡慢", NovatekClient.recText(-8))
        assertEquals("无响应", NovatekClient.recText(-9999))
    }

    @Test
    fun emptyListDoesNotThrow() {
        assertTrue(NovatekClient.parseList("192.168.1.254", "<ALLFile></ALLFile>").isEmpty())
        assertTrue(NovatekClient.parseList("192.168.1.254", "<html>dir</html>").isEmpty())
        assertTrue(NovatekClient.parseList("192.168.1.254", "").isEmpty())
    }

    /**
     * 命令号必须钉死。这些数字全部来自 arm64 so 的立即数，
     * 任何一次「顺手改回去」都会让相册重新变成 0 张。
     */
    @Test
    fun commandNumbersMatchDisassembly() {
        assertEquals(3015, NovatekClient.CMD_FILE_LIST)
        assertEquals(3031, NovatekClient.CMD_MENU_LIST)
        assertEquals(3014, NovatekClient.CMD_STATUS)
        assertEquals(3020, NovatekClient.CMD_REC_STATE)
        assertEquals(4001, NovatekClient.CMD_THUMB)
        assertEquals(4002, NovatekClient.CMD_SCREEN)
        assertEquals(4003, NovatekClient.CMD_DELETE_ONE)
        assertEquals(4004, NovatekClient.CMD_DELETE_ALL)
        assertEquals(3001, NovatekClient.CMD_MODE)
        assertEquals(2016, NovatekClient.CMD_REC_TIME)
        assertEquals(1001, NovatekClient.CMD_TAKE_PHOTO)
        assertEquals(2017, NovatekClient.CMD_SNAPSHOT)
    }

    /** hfs 回目录页时的兜底：至少要把文件链接抠出来。 */
    @Test
    fun htmlListingFallback() {
        val html = """
            <html><body><table>
            <tr><td><a href="/DCIM/100MEDIA/100_0001.JPG">100_0001.JPG</a></td></tr>
            <tr><td><a href="/DCIM/100MEDIA/100_0002.MP4">100_0002.MP4</a></td></tr>
            <tr><td><a href="/?del=1">删除</a></td></tr>
            <tr><td><a href="/DCIM/">返回上级</a></td></tr>
            </table></body></html>
        """.trimIndent()
        val files = NovatekClient.parseHtmlListing("192.168.1.254", html)
        assertEquals(2, files.size)
        assertEquals("100_0001.JPG", files[0].name)
        assertEquals("http://192.168.1.254/DCIM/100MEDIA/100_0001.JPG", files[0].downloadUrl)
        assertEquals(com.camring.bridge.LinkBridge.TYPE_VIDEO, files[1].type)
    }

    // ────────────────────────── 菜单树（cmd=3031） ──────────────────────────

    /**
     * 真机 21:31:56 的原文节选。字段顺序就是相机吐的顺序，
     * 不要为了好看重排 —— 这个测试的意义就是锁住真格式。
     */
    private val menuXml = """
<?xml version="1.0" encoding="UTF-8" ?>
<LIST>
<Item>
<Cmd>1002</Cmd>
<Name>PHOTO_SIZE</Name>
<MenuList>
<Option>
<Index>0</Index>
<Id>64M</Id>
</Option>
<Option>
<Index>1</Index>
<Id>48M</Id>
</Option>
</MenuList>
</Item>
<Item>
<Cmd>9991</Cmd>
<Name>WB</Name>
<MenuList>
<Option>
<Index>0</Index>
<Id>AUTO</Id>
</Option>
<Option>
<Index>2</Index>
<Id>DAYLIGHT</Id>
</Option>
<Option>
<Index>3</Index>
<Id>CLOUDY</Id>
</Option>
</MenuList>
</Item>
</LIST>
"""

    @Test
    fun parsesMenuItemsWithCmdAndOptions() {
        val items = NovatekClient.parseMenu(menuXml)
        assertEquals(2, items.size)

        assertEquals(1002, items[0].cmd)
        assertEquals("PHOTO_SIZE", items[0].name)
        assertEquals(2, items[0].options.size)
        assertEquals("64M", items[0].options[0].id)

        // 索引不是连续的（WB 没有 1）—— 设值时必须发相机给的 Index，
        // 不能拿列表下标顶替，否则「日光」会设成「多云」。
        assertEquals(9991, items[1].cmd)
        assertEquals(listOf(0, 2, 3), items[1].options.map { it.index })
        assertEquals("DAYLIGHT", items[1].options[1].id)
    }

    @Test
    fun menuWithErrorBodyYieldsNothing() {
        // 缺参数时真机回的就是这串，别把它当成「相机没有菜单」以外的东西
        val body = "<?xml version=\"1.0\" encoding=\"UTF-8\" ?>\n<Function>\n" +
            "<Cmd>3014</Cmd>\n<Status>-21</Status>\n</Function>"
        assertTrue(NovatekClient.parseMenu(body).isEmpty())
    }

    @Test
    fun menuItemWithoutOptionsIsDropped() {
        // 没有可选值的 Item 对参数页没用，留着只会渲染出一个空转轮
        val body = "<LIST><Item><Cmd>1234</Cmd><Name>X</Name><MenuList></MenuList></Item></LIST>"
        assertTrue(NovatekClient.parseMenu(body).isEmpty())
    }

    // ───────────────────── 3014 当前参数值表 ─────────────────────

    /**
     * 真机 21:31:56 的 `cmd=3014` 回包（1397 字节的节选）。
     *
     * 这份回包推翻了我此前几版的读法：**`<Status>` 是参数值，不是结果码**。
     * 之前 `Resp.status` 取第一个 `<Status>`，于是 3014 回包第一个是
     * `<Cmd>1002</Cmd><Status>7</Status>`（照片尺寸=第7项），被当成「相机状态码 7」
     * 显示给用户 —— 一直是错的。这个测试把这个读法钉死。
     */
    private val statusXml = """
<?xml version="1.0" encoding="UTF-8" ?>
<Function>
<Cmd>1002</Cmd>
<Status>7</Status>
<Cmd>9991</Cmd>
<Status>0</Status>
<Cmd>9986</Cmd>
<Status>0</Status>
<Cmd>2005</Cmd>
<Status>3</Status>
<Cmd>9985</Cmd>
<Status>1</Status>
<Cmd>9990</Cmd>
<Status>0</Status>
<Cmd>2001</Cmd>
<Status>0</Status>
<Cmd>2023</Cmd>
<Status>0</Status>
</Function>
"""

    @Test
    fun statusPairsAreCurrentValuesNotResultCodes() {
        val v = NovatekClient.parseStatusValues(statusXml)
        assertEquals(8, v.size)
        assertEquals(7, v[1002])   // PHOTO_SIZE = 第 7 项（16M(HD)）
        assertEquals(0, v[9991])   // WB = AUTO
        assertEquals(3, v[2005])   // EV = 中间档
        assertEquals(1, v[9985])   // SHARPNESS = NORMAL
        assertEquals(0, v[2023])   // 实况照片关
    }

    @Test
    fun duplicateCmdKeepsLastValue() {
        // 相机偶发把同一 cmd 吐两遍（卡上那份 xml 与内存里的值不一致时）。
        // 取后出现的那个 —— 后写的一定是它最终认的值。
        val body = "<Function><Cmd>1002</Cmd><Status>3</Status>" +
            "<Cmd>1002</Cmd><Status>7</Status></Function>"
        assertEquals(7, NovatekClient.parseStatusValues(body)[1002])
    }

    @Test
    fun statusValuesSurviveWhitespaceVariants() {
        val body = "<Function>\n <Cmd>1002</Cmd>\n\t<Status>7</Status>\n</Function>"
        assertEquals(7, NovatekClient.parseStatusValues(body)[1002])
    }

    @Test
    fun negativeValueIsKept() {
        // 有些 Lars/DV 项会回负值。以前用 toIntOrNull 之外的地方做过 coerce，
        // 负值会被抹成 0，参数页就显示错了。
        val body = "<Function><Cmd>2005</Cmd><Status>-3</Status></Function>"
        assertEquals(-3, NovatekClient.parseStatusValues(body)[2005])
    }

    @Test
    fun liveLinkIsAbsentOnThisFirmware() {
        // D9 Ultra 的 3014 里没有 <MovieLiveViewLink>（它没把 xml 落卡上）。
        // 这时候必须返回空串，让上层回退到 xxx.mov —— 不能返回一个瞎编的地址。
        assertTrue(NovatekClient.parseLiveLink(statusXml).isEmpty())
    }

    @Test
    fun liveLinkIsPickedUpWhenPresent() {
        // 固件在 0x0ED200 参数 != 1 时给 RTSP 变体，==1 时给 http MJPEG 变体。
        // 有了这个字段就用它，不必猜端口。
        assertEquals(
            "rtsp://192.168.1.254/xxx.mov",
            NovatekClient.parseLiveLink(
                "<MovieLiveViewLink>rtsp://192.168.1.254/xxx.mov</MovieLiveViewLink>"
            )
        )
        assertEquals(
            "http://192.168.1.254:8192",
            NovatekClient.parseLiveLink(
                "<MovieLiveViewLink>http://192.168.1.254:8192</MovieLiveViewLink>"
            )
        )
    }

    // ───────────────────── 危险命令黑名单 ─────────────────────

    @Test
    fun formatCommandsAreNeverProbable() {
        // 3005/3006/3010 挂在 WiFiCmd_OnExeFormat 上。误发一次就是清空卡，
        // 这种错误的代价和用户 MD5 不对不是一个量级。
        assertFalse(NovatekClient.isSafeToProbe(3005))
        assertFalse(NovatekClient.isSafeToProbe(3006))
        assertFalse(NovatekClient.isSafeToProbe(3010))
    }

    /**
     * 相机自己菜单树里的项，一条都不能误判成危险命令。
     *
     * 上一版把 `5992–6000 / 9893 / 3103 / 3105` 全禁了，而它们全都是真机
     * `3031` 菜单树里的正式参数（实况/测光/防闪烁/按键音）。表现就是参数页
     * 上那几行能点、点了没反应。判据顺序应该是「相机菜单树 > 反汇编猜测」。
     */
    @Test
    fun menuTreeCommandsAreNeverBlocked() {
        for (c in intArrayOf(5992, 9893, 3103, 3105, 3007, 3008, 2008, 2023, 9992)) {
            assertTrue("cmd=$c 在菜单树里，不该被黑名单挡住", NovatekClient.isSafeToProbe(c))
        }
    }

    /**
     * 缩略图的写法定死：**路径在前、命令在后**，而且只有 4001/4002 两种。
     *
     * 上一版写成 `/?custom=1&cmd=4003&str=<路径>`，真机满屏 IOException；
     * 更糟的是 `4003` 在固件里根本不是缩略图，是**删除单个文件**（`4004` 删除全部）。
     * 最后那个「原图兜底」也必须去掉 —— 它让每格缩略图都在下一张 4.4MB 原图。
     */
    @Test
    fun thumbUsesPathFirstAndOnlyThumbCommands() {
        val urls = NovatekClient.thumbUrls(
            "192.168.1.254", "A:\\DCIM\\100MEDIA\\100_0001.JPG", "100_0001.JPG",
        )
        assertTrue("应只有 4001/4002 两种候选，实际 ${urls.size}", urls.size == 2)
        assertTrue("首个是 4001 缩略图: ${urls[0]}", urls[0].endsWith("100_0001.JPG?custom=1&cmd=4001"))
        assertTrue("第二个是 4002 预览图: ${urls[1]}", urls[1].endsWith("100_0001.JPG?custom=1&cmd=4002"))
        for (u in urls) {
            assertFalse("不许再出现 4003（删文件）: $u", u.contains("cmd=4003"))
            assertFalse("不许把原图当缩略图: $u", !u.contains("custom=1"))
        }
    }

    /** 删除类命令必须永远进不了探测/设值路径。 */
    @Test
    fun deleteCommandsAreForbidden() {
        assertFalse(NovatekClient.isSafeToProbe(NovatekClient.CMD_DELETE_ONE))
        assertFalse(NovatekClient.isSafeToProbe(NovatekClient.CMD_DELETE_ALL))
        assertFalse(NovatekClient.isSafeToProbe(3010))
    }

    @Test
    fun realPhotoParamsAreNotBlocked() {
        // 这一条是和拆包方建议的**刻意分歧**。他把 9985–9992 归为「产测区」，
        // 但真机菜单树和 3014 都证实这几个就是锐度/滤镜/ISO/白平衡。
        // 它们的 handler 地址与 5996–6000 相同，只是共用同一个设值入口。
        // 真机回包 > 反汇编猜测。
        assertTrue(NovatekClient.isSafeToProbe(9985))
        assertTrue(NovatekClient.isSafeToProbe(9986))
        assertTrue(NovatekClient.isSafeToProbe(9990))
        assertTrue(NovatekClient.isSafeToProbe(9991))
    }

    @Test
    fun everyStatusQueryInWhitelistIsSafe() {
        // 自动扫描那条路径上发的每一条命令都要过黑名单，不能有漏网
        for (c in intArrayOf(3016, 3017, 3019, 3020, 3022, 3024)) {
            assertTrue("cmd=$c 不该在黑名单里", NovatekClient.isSafeToProbe(c))
        }
    }

    /**
     * `2016` 的秒数在 `<Value>` 里，不在 `<Status>` 里。
     *
     * 真机原文（`CamRing-log-1101-1106.txt` 11:05:50 段）：
     * ```
     * <Function><Cmd>2016</Cmd><Status>0</Status><Value>17</Value></Function>
     * ```
     * `<Status>0</Status>` 是「命令执行成功」。v5.1 之前 `recTime()` 读的是
     * `status`，于是永远返回 0：相机明明在录，App 判定「没开录」，
     * 快门不红、没有计时，还反复重发 `2001` —— 用户看到的就是
     * 「点录像 App 没反应，但相机确实在录」。这条测试钉死这个字段。
     */
    @Test
    fun recSecondsLiveInValueNotStatus() {
        val body = "<?xml version=\"1.0\" encoding=\"UTF-8\" ?>\n" +
            "<Function>\n<Cmd>2016</Cmd>\n<Status>0</Status>\n<Value>17</Value>\n</Function>"
        val r = NovatekClient.Resp(200, body, 0)
        assertEquals("派工状态", 0, r.status)
        assertEquals("录像秒数", 17, r.value)
        assertTrue("命令回的是成功", r.ack)

        // 没在录的时候是 0，不是「没这个标签」
        val idle = NovatekClient.Resp(
            200,
            "<Function><Cmd>2016</Cmd><Status>0</Status><Value>0</Value></Function>",
            0,
        )
        assertEquals(0, idle.value)
    }

    /** 不回 `<Value>` 的命令（3020/3014 之类）不能被误当成 0 秒。 */
    @Test
    fun valueIsSentinelWhenTagMissing() {
        val r = NovatekClient.Resp(
            200,
            "<Function><Cmd>3020</Cmd><Status>-256</Status></Function>",
            0,
        )
        assertEquals(-9999, r.value)
        assertFalse(r.ack)
    }
}
