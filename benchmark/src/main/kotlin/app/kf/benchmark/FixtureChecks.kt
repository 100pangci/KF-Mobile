package app.kf.benchmark

import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Test

/** Out-of-trace checks. Never run dumpsys or force a GC during a timing measurement. */
class FixtureChecks {
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())

    private fun report(sample: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply { putString("kfSample", sample) })
    }

    private fun start() {
        device.executeShellCommand("am force-stop $TARGET")
        device.executeShellCommand("am start -W -n $TARGET/app.kf.bench.BenchActivity")
        device.requireNode(By.text(TITLE))
    }

    @Test fun createLegacyBookmark() {
        start()
        check(device.stats().saved == 0)
        // The memory run may outlive the home TTL. Start the upgrade from a fresh snapshot.
        device.waitForIdle()
        if (device.hasObject(By.desc("刷新"))) device.refresh()
        device.openTopic()
        // v1.1 starts its first inventory read as the topic appears. The icon can be briefly
        // enabled before that effect runs. Wait for the list and the following UI update.
        device.waitForIdle()
        if (device.hasObject(By.desc("加入收藏"))) {
            val deadline = SystemClock.elapsedRealtime() + 5_000
            while (device.stats().favoriteReads == 0 && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
            check(device.stats().favoriteReads > 0)
            device.waitForIdle()
            val action = By.desc("加入收藏").enabled(true)
            device.tap(action)
        } else device.tap(By.desc("收藏到本机"))
        device.requireNode(By.desc("取消收藏"))
        device.returnHome()
        check(device.stats().saved == 1)
    }

    @Test fun verifyMigration() = verifySavedData(legacyTicket = true)

    @Test fun verifyReaderUpgrade() = verifySavedData(legacyTicket = false)

    private fun verifySavedData(legacyTicket: Boolean) {
        repeat(2) { launch ->
            start()
            val expected = if (legacyTicket && launch == 0) 1 else 0
            val before = device.stats()
            check(before.calls == expected && before.favoriteReads == 0) { "Unexpected requests before opening the library: $before" }
            device.library()
            device.requireNode(By.text("我的收藏"))
            device.requireNode(By.text(TITLE))
            device.requireNode(By.desc("同步收藏"))
            if (device.executeShellCommand("dumpsys package $TARGET").contains("versionName=0.6.0-bench")) {
                check(before.saved == 1)
                device.requireNode(By.desc("管理$TITLE"))
                check(!device.hasObject(By.textContains("合并到论坛")))
            } else device.requireNode(By.textContains("合并到论坛"))
            val after = device.stats()
            check(after.pages == 0 && after.saved == 1 && after.favoriteReads == 1 && after.calls == expected + 1) {
                "Unexpected upgrade state on launch $launch: $after"
            }
            report("upgrade launch=$launch verification=$expected favorites=${after.favoriteReads} saved=${after.saved}")
        }
    }

    // Accessibility can become idle while the list is still flinging. A tap during that
    // interval stops the fling instead of selecting a topic. Sample the row before tapping.
    private fun selectRow(title: BySelector): Int {
        val x = device.displayWidth / 2
        val h = device.displayHeight
        for (attempt in 0..6) {
            val row = device.findObject(title)?.visibleBounds
            if (row != null && row.height() >= h / 60 && row.bottom < h * 9 / 10) {
                SystemClock.sleep(200)
                if (row != device.findObject(title)?.visibleBounds) continue
                check(device.click(row.centerX(), row.centerY()))
                check(device.wait(Until.hasObject(By.desc("返回")), 5_000)) { "Tap did not open $title" }
                return row.top
            }
            check(device.swipe(x, h * 3 / 4, x, h * 3 / 5, 55))
            device.waitForIdle()
        }
        error("Could not position $title")
    }

    @Test fun thirtyTopicsWithRefreshRotationAndSlowResponses() {
        start()
        device.prepare()
        val initial = device.stats().calls
        var expected = initial
        try {
            for (id in 1..30) {
                val title = By.text("山间游记 $id")
                val before = selectRow(title)
                if (id != 1) expected++ // The setup visit primed only topic one.
                if (id % 10 == 7) {
                    device.requireNode(By.desc("正在加载内容"))
                    check(!device.hasObject(By.textStartsWith("旅途记录")))
                    device.setOrientationLeft()
                }
                val post = By.textStartsWith("旅途记录 $id · 段落 0")
                device.requireNode(post)
                if (id % 10 == 7) {
                    device.setOrientationNatural()
                    device.requireNode(post)
                }
                if (id % 6 == 0) {
                    device.refresh()
                    expected++
                    device.requireNode(post)
                }
                val posts = device.findObjects(By.textStartsWith("旅途记录"))
                check(posts.isNotEmpty() && posts.all { it.text.startsWith("旅途记录 $id ·") })
                device.tap(By.desc("返回"))
                check(device.wait(Until.hasObject(By.text("社区动态")), 5_000))
                device.waitForIdle()
                val after = device.requireNode(title).visibleBounds.top
                check(kotlin.math.abs(before - after) <= 1) { "Topic $id returned at $after, expected $before" }
                val (pages, calls) = device.stats()
                check(pages == 0 && calls == expected) { "Topic $id has $pages pages and $calls requests, expected $expected" }
            }
            report("navigation topics=30 refresh=5 rotations=3 requests=${expected - initial}")
        } finally {
            device.setOrientationNatural()
            device.unfreezeRotation()
        }
    }

    @Test fun memorySamples() {
        start()
        device.prepare()
        val initial = device.stats().calls
        fun sample(phase: String, pages: Int) {
            device.waitForIdle()
            val (active, calls) = device.stats()
            check(active == pages && calls == initial) { "Unexpected state: $phase, $active pages, $calls requests" }
            val dump = device.executeShellCommand("dumpsys meminfo $TARGET")
            val pss = checkNotNull(Regex("TOTAL PSS:\\s*(\\d+)").find(dump)).groupValues[1]
            report("$phase pssKiB=$pss pages=$active requests=${calls - initial}")
        }
        sample("home", 0)
        repeat(10) { round ->
            device.openTopic()
            val h = device.displayHeight
            val x = device.displayWidth / 2
            repeat(3) { check(device.swipe(x, h * 4 / 5, x, h / 4, 65)) }
            sample("scroll$round", 1)
            device.returnHome()
            sample("back$round", 0)
        }
        SystemClock.sleep(5_000)
        sample("idle5s", 0)
        SystemClock.sleep(25_000)
        sample("idle30s", 0)
    }
}
