package app.kf.benchmark

import android.os.SystemClock
import androidx.benchmark.macro.*
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.*
import org.junit.Rule
import org.junit.Test

internal const val TARGET = "app.kf.mobile.bench"
internal const val TITLE = "山间游记 1"
internal val firstPost get() = By.textContains("旅途记录 1 · 段落 0")

internal data class Stats(val pages: Int, val calls: Int, val saved: Int, val busy: Boolean, val favoriteReads: Int)

internal fun UiDevice.stats(): Stats {
    val dump = executeShellCommand("dumpsys activity $TARGET")
    val pattern = Regex("KFStats pages=(\\d+) requests=(\\d+) saved=(\\d+) busy=(true|false) favoriteReads=(\\d+)")
    val (pages, calls, saved, busy, reads) = checkNotNull(pattern.find(dump)).destructured
    return Stats(pages.toInt(), calls.toInt(), saved.toInt(), busy.toBooleanStrict(), reads.toInt())
}

// Only in setup or in the separate navigation test. Wait for the SQLite replacement too.
internal fun UiDevice.refresh() {
    val before = stats().also { check(!it.busy) }
    tap(By.desc("刷新"))
    val deadline = SystemClock.elapsedRealtime() + 5_000
    do {
        SystemClock.sleep(50)
        val now = stats()
        if (!now.busy && now.calls == before.calls + 1) return
    } while (SystemClock.elapsedRealtime() < deadline)
    error("Expected a single completed refresh")
}

internal fun UiDevice.requireNode(selector: BySelector): UiObject2 =
    checkNotNull(wait(Until.findObject(selector), 15_000)) { "Missing $selector in $currentPackageName" }

internal fun UiDevice.tap(selector: BySelector) {
    val point = requireNode(selector).visibleCenter
    check(click(point.x, point.y))
}

internal fun UiDevice.openTopic() {
    tap(By.text(TITLE))
    requireNode(firstPost)
}

internal fun UiDevice.returnHome() {
    tap(By.desc("返回"))
    requireNode(By.text("社区动态"))
    requireNode(By.text(TITLE))
}

internal fun UiDevice.library() {
    if (hasObject(By.desc("收藏"))) tap(By.desc("收藏")) else tap(By.text("收藏"))
}

// Pause recording through the public UI so opening the same cached topic is one tap in both versions.
internal fun UiDevice.prepare() {
    requireNode(By.text(TITLE))
    if (!executeShellCommand("dumpsys package $TARGET").contains("versionName=0.1.0-bench")) {
        library()
        tap(By.text("阅读历史"))
        requireNode(By.textContains("记录"))
        if (hasObject(By.text("暂停记录"))) tap(By.text("暂停记录"))
        requireNode(By.text("恢复记录"))
        if (hasObject(By.desc("返回"))) tap(By.desc("返回")) else tap(By.text("动态"))
    }
    openTopic()
    returnHome()
}

@OptIn(ExperimentalMetricApi::class)
class ReaderBenchmark {
    @get:Rule val rule = MacrobenchmarkRule()
    private val count = InstrumentationRegistry.getArguments().getString("kfIterations", "10").toInt().also { require(it > 0) }
    private val requests get() = TraceSectionMetric("KFRequest", TraceSectionMetric.Mode.Count)

    @Test fun coldStart() = rule.measureRepeated(
        packageName = TARGET,
        metrics = listOf(StartupTimingMetric(), requests),
        compilationMode = CompilationMode.Full(),
        startupMode = StartupMode.COLD,
        iterations = count,
        setupBlock = {
            if (iteration == 0) {
                startActivityAndWait()
                device.prepare()
            }
            // Renew the 120 s disk entry out of trace, including on slow devices.
            device.refresh()
            pressHome()
        },
    ) {
        startActivityAndWait()
        device.requireNode(By.text(TITLE))
        device.waitForIdle()
    }

    @Test fun openTopic() = measure("KFOpen", inTopic = false) { device.openTopic() }

    @Test fun backToList() = measure("KFBack", inTopic = true) { device.returnHome() }

    @Test fun scrollTopic() = measure(null, inTopic = true) {
        val x = device.displayWidth / 2
        val h = device.displayHeight
        repeat(3) { check(device.swipe(x, h * 4 / 5, x, h / 4, 65)) }
        device.waitForIdle()
        check(!device.hasObject(firstPost))
        device.requireNode(By.textContains("旅途记录 1 · 段落"))
    }

    private fun measure(section: String?, inTopic: Boolean, block: MacrobenchmarkScope.() -> Unit) = rule.measureRepeated(
        packageName = TARGET,
        metrics = listOfNotNull(FrameTimingMetric(), requests, section?.let { TraceSectionMetric(it, TraceSectionMetric.Mode.First) }),
        compilationMode = CompilationMode.Full(),
        iterations = count,
        setupBlock = {
            if (iteration == 0) {
                startActivityAndWait()
                device.prepare()
            } else if (device.hasObject(By.desc("返回"))) device.returnHome()
            if (inTopic) device.openTopic() else device.requireNode(By.text(TITLE))
            device.waitForIdle()
        },
        measureBlock = block,
    )
}
