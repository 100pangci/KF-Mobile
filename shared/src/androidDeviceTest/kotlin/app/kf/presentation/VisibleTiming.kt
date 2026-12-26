package app.kf.presentation

import android.os.Bundle
import android.os.SystemClock
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.isDisplayed
import androidx.test.platform.app.InstrumentationRegistry

/** Optional offline observation. Includes gesture dispatch and Compose test synchronization. */
internal fun timedGesture(name: String, progress: SemanticsNodeInteraction, result: SemanticsNodeInteraction, perform: () -> Unit) {
    if (InstrumentationRegistry.getArguments().getString("kfVisibleTiming") != "true") return perform()
    val start = SystemClock.elapsedRealtime()
    perform()
    var first: Long? = null
    while (SystemClock.elapsedRealtime() - start < 20_000) {
        if (first == null && progress.isDisplayed()) first = SystemClock.elapsedRealtime() - start
        if (result.isDisplayed()) {
            val elapsed = SystemClock.elapsedRealtime() - start
            InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
                putString("kfVisible", "$name progress=${first ?: -1} result=$elapsed")
            })
            return
        }
        SystemClock.sleep(16)
    }
    error("No visible result for $name")
}
