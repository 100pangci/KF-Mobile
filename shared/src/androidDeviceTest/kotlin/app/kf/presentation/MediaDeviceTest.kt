package app.kf.presentation

import android.content.ClipboardManager
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.kf.data.AccountRecords
import app.kf.data.ImagePolicy
import app.kf.domain.Problem
import app.kf.ui.KfApp
import app.kf.ui.ExportFile
import app.kf.ui.LocalExport
import app.kf.ui.LocalMediaClient
import app.kf.ui.LocalShare
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Rule
import java.lang.ref.WeakReference
import kotlin.test.*

class MediaDeviceTest {
    @get:Rule val ui = createComposeRule()
    private val forum = OfflineForum().apply { customPage = { _, _ -> MEDIA_PAGE } }
    private val images = OfflineImages()
    private lateinit var host: android.view.View

    private val legacyDecoder = android.os.Build.VERSION.SDK_INT < 28
    private var sampledMotion = false

    @After fun close() {
        // MovieDrawable invalidates every draw on Oreo. Stop the visible lifecycle before
        // ActivityScenario.close waits for the main looper's idle handler.
        if (legacyDecoder && sampledMotion) InstrumentationRegistry.getInstrumentation().uiAutomation
            .performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME)
        forum.close()
    }

    private fun start(narrow: Boolean = false, share: ((String) -> Unit)? = null, export: ExportFile? = null): Reader {
        val reader = runBlocking { withTimeout(15_000) { forum.signIn() } }
        ui.setContent {
            host = LocalView.current
            val density = LocalDensity.current
            CompositionLocalProvider(LocalMediaClient provides images.client, LocalExport provides export, LocalShare provides share,
                LocalDensity provides if (narrow) Density(density.density, 2f) else density) {
                Box(if (narrow) Modifier.width(320.dp) else Modifier) { KfApp(forum.model, handleBack = { _, _ -> }) }
            }
        }
        ui.runOnIdle { reader.open(forum.topic) }
        ui.waitUntil(10_000) { reader.reading.state.value.value != null }
        if (!legacyDecoder || !sampledMotion) ui.waitForIdle()
        return reader
    }

    private fun waitFor(matcher: SemanticsMatcher) {
        ui.waitUntil(10_000) { ui.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun policy(label: String) {
        ui.onNodeWithContentDescription("阅读操作").performClick()
        ui.onNodeWithText("图片加载").performClick()
        ui.onNodeWithText(label).performClick()
    }

    private fun external() = images.paths.filterNot { it.startsWith("/000/post/") }

    // Espresso's idle check never completes while MovieDrawable is visible. Advance Compose's
    // test clock and use the actual accessibility tree for gestures during those frames.
    private fun motionNode(label: String, click: Boolean = false): Rect {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val bounds = Rect()
        // Android 8 does not index virtual Compose children in findAccessibilityNodeInfosByText.
        fun find(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
            if (node.isVisibleToUser && (node.text?.toString() == label || node.contentDescription?.toString() == label)) return node
            for (index in 0 until node.childCount) node.getChild(index)?.let { find(it) }?.let { return it }
            return null
        }
        ui.waitUntil("Visible motion control: $label", 12_000) {
            val node = automation.rootInActiveWindow?.let(::find) ?: return@waitUntil false
            node.getBoundsInScreen(bounds)
            if (!click) return@waitUntil !bounds.isEmpty
            val button = generateSequence(node) { it.parent }.firstOrNull { it.isClickable }
            button?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        }
        return bounds
    }

    private fun assertAnimated(label: String) {
        if (legacyDecoder) {
            // Only one animated face is present. The larger picture appears alongside it.
            if (label == "表情") assertDialogPlays() else assertDialogPlays(area = motionNode(label))
            return
        }
        val node = ui.onNodeWithContentDescription(label, useUnmergedTree = true)
        var red = false
        var blue = false
        ui.waitUntil(8_000) {
            val pixels = node.captureToImage().toPixelMap()
            val sample = pixels[pixels.width / 2, pixels.height / 2]
            red = red || sample.red > .85f && sample.blue < .15f
            blue = blue || sample.blue > .85f && sample.red < .15f
            red && blue
        }
    }

    // The full-screen dialog continuously redraws while playing. Sample the display independently
    // of Compose's idle detection so a live animation cannot hold the test open indefinitely.
    private fun assertDialogPlays(centerOnly: Boolean = false, area: Rect? = null) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val deadline = android.os.SystemClock.elapsedRealtime() + 12_000
        val colors = mutableSetOf<Int>()
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            if (legacyDecoder) ui.mainClock.advanceTimeBy(48)
            // Oreo's WindowManager can reject a screenshot when the logical display is
            // taller than the panel. screencap reads the same visible frame from SurfaceFlinger.
            val screen = automation.takeScreenshot() ?: if (legacyDecoder) {
                ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("screencap -p")).use {
                    requireNotNull(BitmapFactory.decodeStream(it)) { "Cannot capture the test display" }
                }
            } else continue
            try {
                val readable = if (screen.config == android.graphics.Bitmap.Config.HARDWARE)
                    screen.copy(android.graphics.Bitmap.Config.ARGB_8888, false) else screen
                val w = readable.width
                val h = readable.height
                val sample = when {
                    area != null -> Rect(area).apply { check(intersect(0, 0, w, h)) }
                    centerOnly -> Rect(w / 2 - 20, h / 2 - 20, w / 2 + 20, h / 2 + 20)
                    else -> Rect(0, 0, w, h)
                }
                val width = sample.width()
                val height = sample.height()
                val pixels = IntArray(width * height)
                readable.getPixels(pixels, 0, width, sample.left, sample.top, width, height)
                if (readable !== screen) readable.recycle()
                var red = 0
                var blue = 0
                for (row in 0 until height step 4) for (col in 0 until width step 4) {
                    when (pixels[row * width + col]) {
                        android.graphics.Color.RED -> red++
                        android.graphics.Color.BLUE -> blue++
                    }
                }
                if (red >= 24 && blue == 0) colors.add(1)
                if (blue >= 24 && red == 0) colors.add(2)
                if (colors.size == 2) return
            } finally { screen.recycle() }
            android.os.SystemClock.sleep(83)
        }
        fail("Expected two visible GIF frames, saw ${colors.size}")
    }

    @Test fun changingGifFramesInQuoteBodyAndGalleryReuseTheSameDownload() {
        sampledMotion = true
        forum.customPage = { _, _ -> """<h1 class=k_head_title>动图</h1><div class=k_flr id=pidtpc><div class=k_flr_body>
            <blockquote>表情<img src='000/post/motion.gif'></blockquote><img src='https://images.example.org/motion.gif'></div></div>""" }
        start()
        ui.waitUntil(10_000) { "/000/post/motion.gif" in images.paths }
        assertAnimated("表情")
        assertTrue(external().isEmpty())
        if (legacyDecoder) motionNode("加载图片", click = true) else {
            ui.onNodeWithText("加载图片").performClick()
            waitFor(hasContentDescription("预览图片"))
        }
        assertAnimated("预览图片")
        if (legacyDecoder) {
            motionNode("预览图片", click = true)
            motionNode("大图")
        } else ui.onNodeWithContentDescription("预览图片").performClick()
        assertDialogPlays(centerOnly = true)
        InstrumentationRegistry.getInstrumentation().uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
        assertEquals(listOf("/motion.gif"), external())
        assertFalse(images.receivedCredentials)
    }

    @Test fun editorPlaysTheSelectedFaceAndLocalGifWithoutSubmittingOrFetchingExternalMedia() {
        sampledMotion = true
        forum.community = true
        forum.customPage = null
        val reader = start()
        ui.runOnIdle {
            reader.back()
            reader.composer.open(app.kf.domain.Target(app.kf.domain.Operation.New, board = 1))
        }
        ui.waitUntil(12_000) { reader.composer.state.value?.defaults != null }
        ui.onNodeWithContentDescription("表情").performClick()
        ui.waitUntil(12_000) { images.paths.any { it.endsWith("/em01.gif") } }
        assertDialogPlays()
        if (legacyDecoder) motionNode("插入表情 10", click = true) else ui.onNodeWithContentDescription("插入表情 10").performClick()
        ui.onNodeWithText("预览").performClick()
        if (legacyDecoder) motionNode("继续编辑") else {
            waitFor(hasText("继续编辑"))
            ui.onAllNodesWithContentDescription("表情", useUnmergedTree = true).apply {
                ui.waitUntil(10_000) { fetchSemanticsNodes().size == 1 }
            }
        }
        assertDialogPlays()
        if (legacyDecoder) motionNode("继续编辑", click = true) else ui.onNodeWithText("继续编辑").performClick()
        ui.runOnIdle {
            val draft = checkNotNull(reader.composer.state.value).draft
            assertEquals(" [s:10] ", draft.body)
            reader.composer.edit(draft.copy(body = "本机附件", files = 1),
                app.kf.domain.Extras(uploads = listOf(app.kf.domain.Upload("gif", motionGif()))))
        }
        ui.onNodeWithText("预览").performClick()
        if (legacyDecoder) motionNode("附件 1 预览") else ui.onNodeWithContentDescription("附件 1 预览").assertIsDisplayed()
        assertDialogPlays()
        assertTrue(images.paths.all { it.startsWith("/0000000000/post/smile/") })
        assertFalse(images.receivedCredentials)
        assertEquals(0, forum.submissions.get())
    }

    @Test fun messageAndMemberSignaturePlayEmoticonsWithoutFetchingExternalImages() {
        sampledMotion = true
        forum.community = true
        val reader = start()
        ui.runOnIdle { reader.back(); reader.select(Tab.Messages) }
        waitFor(hasText("周六观星的集合时间"))
        ui.onNodeWithText("周六观星的集合时间").performClick()
        ui.waitUntil(12_000) { reader.navigation.value.panel?.state?.value?.page?.content?.isNotEmpty() == true }
        assertAnimated("表情")
        ui.runOnUiThread { reader.show(app.kf.domain.CommunityRoute(app.kf.domain.Section.Member, app.kf.domain.MemberRef(82))) }
        ui.waitUntil(12_000) { reader.navigation.value.panel?.state?.value?.page?.content?.isNotEmpty() == true }
        if (legacyDecoder) motionNode("日均发帖")
        assertAnimated("表情")
        assertTrue(external().isEmpty())
        assertFalse(images.receivedCredentials)
    }

    @Test fun longPressSharesOnlyTheVisibleFloorTextWithoutFollowingLinks() {
        val shared = mutableListOf<String>()
        val reader = start(share = { shared.add(it) })
        val session = reader.journey.session
        val calls = forum.readRequests.toList()
        val author = ui.onNodeWithText("远山")
        val y = author.assertIsDisplayed().fetchSemanticsNode().positionInRoot.y
        author.performTouchInput { longClick() }
        ui.onNodeWithText("分享本楼文字").assertIsDisplayed().performClick()
        ui.waitForIdle()
        val text = shared.single()
        assertTrue(text.startsWith("山间的傍晚\n沿着山脊走到日落"))
        assertTrue("[表情][表情]" in text && "[图片]" in text && "拍摄笔记" in text)
        for (hidden in listOf("慢快门", "不可见", "喜欢第一张", "https://", "sf=")) assertFalse(hidden in text)
        assertSame(session, reader.journey.session)
        assertEquals(y, author.assertIsDisplayed().fetchSemanticsNode().positionInRoot.y, 1f)
        assertEquals(calls, forum.readRequests.toList())
        assertTrue(external().isEmpty())
    }

    @Test fun tappingAnInlinePhotoAfterResumeAndRevalidationOpensTheSelectedOccurrence() {
        forum.customPage = { _, _ -> MEDIA_PAGE.replace("retry.png", "dusk.png") }
        val reader = start()
        ui.waitUntil(10_000) { reader.journey.session?.last != null }
        ui.runOnIdle { reader.back() }
        ui.waitUntil(10_000) { 2L in reader.library.data.value.positions }
        val count = forum.readRequests.size
        ui.runOnIdle { reader.resume(forum.topic) }
        ui.waitUntil(10_000) { forum.readRequests.size > count && !reader.reading.state.value.busy }
        ui.onAllNodesWithText("加载图片")[1].performScrollTo().performClick()
        waitFor(hasContentDescription("预览图片"))
        ui.onNodeWithContentDescription("预览图片").performScrollTo().performTouchInput { click() }
        ui.onNodeWithText("2 / 3").assertIsDisplayed()
        ui.onNodeWithContentDescription("上一张").performClick()
        ui.onNodeWithText("1 / 3").assertIsDisplayed()
        ui.onNode(hasAnyAncestor(isDialog()) and hasText("加载图片")).assertIsDisplayed()
        ui.onNodeWithContentDescription("关闭预览").performClick()
        assertEquals(listOf("/dusk.png"), external())
        assertFalse(images.receivedCredentials)
    }

    @Test fun draggingDownAtFitClosesOnlyTheGalleryAndKeepsTheAnchor() {
        val reader = start()
        ui.onAllNodesWithText("加载图片")[0].performClick()
        waitFor(hasContentDescription("预览图片"))
        val anchor = ui.onNodeWithText("第一张 · 暮色").fetchSemanticsNode().positionInRoot.y
        ui.onNodeWithContentDescription("预览图片").performClick()
        val image = ui.onNodeWithContentDescription("大图")
        image.performTouchInput { doubleClick() }
        image.performTouchInput { swipeDown() }
        ui.onNodeWithText("200%").assertIsDisplayed().performClick()
        image.performTouchInput { swipeDown() }
        ui.waitUntil(5000) { ui.onAllNodesWithContentDescription("大图").fetchSemanticsNodes().isEmpty() }
        assertEquals(anchor, ui.onNodeWithText("第一张 · 暮色").fetchSemanticsNode().positionInRoot.y)
        assertEquals(listOf("/dusk.png"), external())
        assertEquals(forum.topic.ref, reader.navigation.value.topic?.ref)
    }

    @Test fun tallImageFillsWidthOnDoubleTapAndVerticalPanningDoesNotDismiss() {
        forum.customPage = { _, _ -> MEDIA_PAGE.replace("dusk.png", "panorama.png") }
        start()
        ui.onAllNodesWithText("加载图片")[0].performClick()
        waitFor(hasContentDescription("预览图片"))
        ui.onNodeWithContentDescription("预览图片").performClick()
        val image = ui.onNodeWithContentDescription("大图")
        image.performTouchInput { doubleClick() }
        ui.onNodeWithText("100%").assertDoesNotExist()
        ui.onNodeWithText("200%").assertDoesNotExist()
        image.performTouchInput { swipeDown() }
        image.assertIsDisplayed().performTouchInput { swipeUp() }
        image.performTouchInput { doubleClick() }
        ui.onNodeWithText("100%").assertIsDisplayed()
        ui.onNodeWithContentDescription("关闭预览").performClick()
        assertEquals(listOf("/panorama.png"), external())
        assertFalse(images.receivedCredentials)
    }

    @Test fun savingAnOriginalRequiresFreshConsentAndReportsTheDestinationResult() {
        var writes = 0
        start(export = { file, bytes, report ->
            assertEquals("image/png", file.mime)
            assertTrue(bytes.size > 8)
            writes++
            report(null)
        })
        ui.onAllNodesWithText("加载图片")[0].performClick()
        waitFor(hasContentDescription("预览图片"))
        ui.onNodeWithContentDescription("预览图片").performClick()
        ui.onNodeWithText("保存原图").performClick()
        ui.onNodeWithText("取消").performClick()
        assertEquals(0, writes)
        assertEquals(listOf("/dusk.png"), external())
        ui.onNodeWithText("保存原图").performClick()
        ui.onNodeWithText("读取文件").performClick()
        waitFor(hasText("已取消保存"))
        assertEquals(1, writes)
        assertEquals(listOf("/dusk.png", "/dusk.png"), external())
        assertFalse(images.receivedCredentials)
        ui.onNodeWithText("完成").performClick()
        ui.onNodeWithContentDescription("大图").assertIsDisplayed()
    }

    @Test fun previewRequiresAnExplicitLoadPerImageAndPreservesTheScrolledParagraph() {
        val reader = start()
        ui.waitUntil(10_000) { images.paths.distinct().size >= 2 }
        assertEquals(setOf("/000/post/one.png", "/000/post/two.png"), images.paths.toSet())
        ui.onAllNodesWithText("加载图片")[0].performClick()
        waitFor(hasContentDescription("预览图片"))
        ui.onNode(hasScrollToIndexAction()).performSemanticsAction(SemanticsActions.ScrollBy) { assertTrue(it(0f, 380f)) }
        ui.waitForIdle()
        fun stop() = ui.onNodeWithText("第一张 · 暮色").assertIsDisplayed().fetchSemanticsNode().positionInRoot.y
        val y = stop()
        val before = ui.runOnIdle { reader.journey.session!!.last }
        ui.onNodeWithContentDescription("预览图片").performClick()
        val photo = ui.onNodeWithContentDescription("大图")
        photo.assertIsDisplayed().performTouchInput { doubleClick() }
        ui.onNodeWithText("200%").performClick()
        ui.onNodeWithText("100%").assertIsDisplayed()
        photo.performTouchInput {
            pinch(start0 = center - Offset(90f, 0f), end0 = center - Offset(260f, 0f),
                start1 = center + Offset(90f, 0f), end1 = center + Offset(260f, 0f))
        }
        ui.onNodeWithText("100%").assertDoesNotExist()
        photo.performTouchInput { swipeLeft() }
        ui.onNodeWithText("1 / 3").assertIsDisplayed()
        ui.onNodeWithText("%", substring = true).performClick()
        photo.performTouchInput { swipeLeft() }
        ui.onNodeWithText("2 / 3").assertIsDisplayed()
        assertEquals(listOf("/dusk.png"), external())
        ui.onNode(isDialog().not() and hasAnyAncestor(isDialog()) and hasText("加载图片")).performClick()
        waitFor(hasText("图片加载失败，重试"))
        ui.onNodeWithText("图片加载失败，重试").performClick()
        waitFor(hasContentDescription("大图"))
        ui.onNodeWithContentDescription("下一张").performClick()
        ui.onNodeWithText("3 / 3").assertIsDisplayed()
        assertEquals(listOf("/dusk.png", "/retry.png", "/retry.png"), external())
        ui.onNodeWithContentDescription("上一张").performClick()
        ui.onNodeWithContentDescription("上一张").performClick()
        ui.onNodeWithContentDescription("大图").assertIsDisplayed()
        ui.onNodeWithContentDescription("关闭预览").performClick()
        assertEquals(y, stop(), 1f)
        assertEquals(before, ui.runOnIdle { reader.journey.session!!.last })
        assertEquals(3, external().size)
        assertFalse(images.receivedCredentials)
        println("Media return paragraph $y to ${stop()}, external requests ${external()}")
    }

    @Test fun repeatedZoomAndExitReleasesTheReadingSessionWithoutExtraImageRequests() {
        forum.customPage = { _, _ -> MEDIA_PAGE.replace("retry.png", "daylight.png") }
        val reader = start()
        val sessions = mutableListOf<WeakReference<ReadingSession>>()
        val rounds = InstrumentationRegistry.getArguments().getString("kfMediaRounds", "20").toInt()
        require(rounds >= 20)
        fun sample(phase: String) {
            // Consistent post-GC sampling only in this stress test, outside timing benchmarks.
            val runtime = Runtime.getRuntime()
            runtime.gc()
            System.runFinalization()
            runtime.gc()
            val memory = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
            println("Synthetic media $phase KiB PSS=${memory.totalPss} " +
                "managed=${(runtime.totalMemory() - runtime.freeMemory()) / 1024} " +
                "native=${Debug.getNativeHeapAllocatedSize() / 1024} graphics=${memory.getMemoryStat("summary.graphics")} " +
                "reachable=${sessions.count { it.get() != null }}")
        }
        repeat(rounds) { round ->
            if (round > 0) ui.runOnIdle { reader.open(forum.topic) }
            waitFor(hasText("加载图片"))
            ui.onAllNodesWithText("加载图片")[0].performClick()
            waitFor(hasContentDescription("预览图片"))
            ui.runOnIdle { sessions.add(WeakReference(checkNotNull(reader.journey.session))) }
            ui.onNodeWithContentDescription("预览图片").performClick()
            ui.onNodeWithContentDescription("大图").performTouchInput { doubleClick() }
            ui.onNodeWithText("200%").assertIsDisplayed().performClick()
            ui.onNodeWithContentDescription("下一张").performClick()
            ui.onNodeWithText("2 / 3").assertIsDisplayed()
            ui.onNode(hasAnyAncestor(isDialog()) and hasText("加载图片")).performClick()
            waitFor(hasContentDescription("大图"))
            ui.onNodeWithContentDescription("上一张").performClick()
            ui.onNodeWithText("1 / 3").assertIsDisplayed()
            ui.onNodeWithContentDescription("大图").assertIsDisplayed()
            ui.onNodeWithContentDescription("关闭预览").performClick()
            ui.onNodeWithContentDescription("返回").performClick()
            ui.waitForIdle()
            ui.runOnIdle {
                assertNull(reader.journey.session)
                assertTrue(reader.reading.state.value.pages.isEmpty())
            }
            sample("exit ${round + 1}")
        }
        if (rounds > 20) {
            // Optional extended run also records whether native allocations fall back at rest.
            android.os.SystemClock.sleep(30_000)
            sample("idle30s")
        }
        assertEquals(List(rounds) { listOf("/dusk.png", "/daylight.png") }.flatten(), external())
        assertFalse(images.receivedCredentials)
        // The latest frame may still be retained by Compose during disposal.
        assertTrue(sessions.dropLast(1).all { it.get() == null })
    }

    @Test fun automaticAndTextOnlyModesRespectFoldsRedirectsAndEncryptedPreferences() {
        val reader = start()
        policy("自动加载")
        ui.waitUntil(10_000) { external().containsAll(listOf("/dusk.png", "/retry.png")) }
        // The inline pictures make the first post taller. The LazyColumn may dispose the
        // second post before it loads, so explicitly bring its redirect into the viewport.
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("喜欢第一张。"))
        ui.onNodeWithText("喜欢第一张。").assertIsDisplayed()
        ui.waitUntil(10_000) { "/redirect.png" in external() }
        ui.waitForIdle()
        assertEquals(setOf("/dusk.png", "/retry.png", "/redirect.png"), external().toSet())
        ui.onNodeWithText("拍摄笔记").performScrollTo().performClick()
        ui.waitUntil(10_000) { "/inside.png" in external() }
        assertFalse("/locked.png" in external())
        assertFalse("/unrequested.png" in external())
        assertFalse(images.receivedCredentials)
        policy("纯文字")
        ui.waitUntil(10_000) { reader.library.imagePolicy.value == ImagePolicy.TextOnly }
        ui.onAllNodesWithText("[图片]")[0].assertExists()
        val profile = runBlocking { AccountRecords(forum.files, forum.files.accountSlot(71)).read() }
        assertEquals(ImagePolicy.TextOnly, profile.preferences.images)
        images.paths.clear()
        ui.runOnIdle { reader.open(forum.topic) }
        ui.waitUntil(10_000) { reader.reading.state.value.value != null }
        ui.onNodeWithText("[表情][表情]", substring = true).assertIsDisplayed()
        assertTrue(images.paths.isEmpty())
        policy("按需加载")
        ui.waitUntil(10_000) { reader.library.imagePolicy.value == ImagePolicy.OnDemand }
        ui.onAllNodesWithText("加载图片")[0].assertIsDisplayed()
        assertTrue(external().isEmpty())
    }

    @Test fun inlineLinksCopyAndRefreshRespectVisibilityAndKeepTheLastGoodSnapshot() {
        val reader = start()
        val ciAvd = InstrumentationRegistry.getArguments().getString("kfCiAvd") == "true"
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        if (ciAvd && !ui.runOnUiThread { host.hasWindowFocus() }) {
            automation.waitForSystemProcess()
            // The disposable emulator can leave the launcher or notification shade on top
            // of a resumed activity. Only move this instrumentation's own task to the front.
            val collapse = automation.executeShellCommand("cmd statusbar collapse")
            android.os.ParcelFileDescriptor.AutoCloseInputStream(collapse).use { stream ->
                while (stream.read() != -1) { /* Drain the command before requesting focus. */ }
            }
            ui.runOnUiThread {
                val manager = requireNotNull(host.context.getSystemService(android.app.ActivityManager::class.java))
                manager.appTasks.singleOrNull { it.taskInfo?.topActivity?.packageName == host.context.packageName }?.moveToFront()
            }
        }
        fun copy(): String {
            // Android can return a null primary clip while the foreground window is gaining focus.
            // Click only once and require a new, non-empty system clip before examining its contents.
            try {
                ui.waitUntil(10_000) { ui.runOnUiThread { host.hasWindowFocus() } }
            } catch (e: ComposeTimeoutException) {
                val state = ui.runOnUiThread {
                    val power = host.context.getSystemService(android.os.PowerManager::class.java)
                    val guard = host.context.getSystemService(android.app.KeyguardManager::class.java)
                    "interactive=${power?.isInteractive}, locked=${guard?.isKeyguardLocked}, attached=${host.isAttachedToWindow}, visible=${host.isShown}"
                }
                val root = automation.rootInActiveWindow
                val window = when (val name = root?.packageName?.toString()) {
                    null -> "none"
                    host.context.packageName -> "test"
                    "android", "com.android.launcher3", "com.android.systemui", "com.android.permissioncontroller" -> name
                    else -> "other"
                }
                val anr = root?.findAccessibilityNodeInfosByViewId("android:id/aerr_wait")?.isNotEmpty()
                val owner = if (ciAvd && anr == true) automation.focusedAnrOwner() else "unavailable"
                throw AssertionError("Clipboard window lost focus ($state, foreground=$window, anr=$anr, owner=$owner)", e)
            }
            val clipboard = ui.runOnIdle { requireNotNull(host.context.getSystemService(ClipboardManager::class.java)) }
            val previous = ui.runOnIdle { clipboard.primaryClipDescription?.timestamp }
            ui.onAllNodesWithContentDescription("复制本楼正文")[0].assertIsDisplayed().performClick()
            var copied: String? = null
            ui.waitUntil(10_000) {
                copied = ui.runOnUiThread {
                    clipboard.primaryClip?.takeIf { it.itemCount > 0 && it.description.timestamp != previous }
                        ?.getItemAt(0)?.text?.toString()
                }
                !copied.isNullOrEmpty()
            }
            return assertNotNull(copied)
        }
        val first = copy()
        assertTrue(first.startsWith("沿着山脊走到日落，差点错过刚好赶上！[表情][表情]\n也欢迎去示例版看看。"))
        assertTrue("光线变化得真快。\n日落后再等一会儿。\n山谷里还留着一点暖色。" in first)
        assertTrue("慢快门" !in first && "不可见" !in first && "https" !in first)
        ui.onNodeWithText("拍摄笔记").performClick()
        assertTrue("拍摄笔记\n慢快门，使用三脚架。\n[图片]\n权限不足" in copy())
        ui.onNodeWithText("外部参考", substring = true).performScrollTo().performFirstLinkClick()
        ui.onNodeWithText("https://example.org/notes").assertIsDisplayed()
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText("也欢迎去", substring = true).performScrollTo().performFirstLinkClick()
        ui.waitUntil(10_000) { reader.listing.state.value.value != null }
        assertEquals(1L, reader.navigation.value.board?.id)
        ui.onNodeWithContentDescription("返回").performClick()
        ui.waitUntil(10_000) { reader.reading.state.value.value != null }
        ui.onNodeWithText("第一张 · 暮色").assertIsDisplayed()
        val cached = reader.reading.state.value.value
        forum.customPage = { _, _ -> MEDIA_PAGE.replace("k_flr_body", "changed_body") }
        ui.onNodeWithContentDescription("刷新").performClick()
        ui.waitUntil(10_000) { reader.reading.state.value.problem == Problem.Changed }
        assertEquals(cached, reader.reading.state.value.value)
        assertTrue(external().isEmpty())
    }

    @Test fun longLinkAndNestedQuotesWrapAt320DpWithDoubleFontSize() {
        val long = "word".repeat(45)
        forum.customPage = { _, _ -> MEDIA_PAGE.replace("第一张 · 暮色", "<a href='https://example.org/'>$long</a>") }
        start(narrow = true)
        for (part in listOf("沿着山脊", "日落后", long)) {
            val layouts = mutableListOf<TextLayoutResult>()
            ui.onNodeWithText(part, substring = true).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
            val layout = layouts.single()
            assertFalse(layout.didOverflowWidth)
            assertTrue(layout.size.width <= (320 * ui.density.density).toInt())
            if (part == long) assertTrue(layout.lineCount >= 5)
        }
        assertTrue(external().isEmpty())
    }
}
