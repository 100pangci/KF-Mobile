package app.kf.presentation

import android.app.UiAutomation
import android.os.ParcelFileDescriptor
import android.view.accessibility.AccessibilityNodeInfo
import kotlin.test.Test
import kotlin.test.assertEquals

private val focusedAnr = Regex("""mCurrentFocus=Window\{[0-9a-fA-F]+ u0 Application Not Responding: ([a-zA-Z0-9._:]+)\}""")

// API 36 AppNotRespondingDialog sets this WindowManager title from the process name.
// Seeing package "android" alone is not sufficient: Android also owns the dialog for a stalled test.
private fun owner(lines: Sequence<String>): String {
    val focus = lines.map { it.trim() }.filter { it.startsWith("mCurrentFocus=") }.singleOrNull() ?: return "unknown"
    val process = focusedAnr.matchEntire(focus)?.groupValues?.get(1) ?: return "unknown"
    return when (process) {
        "android", "system", "com.android.systemui", "com.android.launcher3", "com.android.phone",
        "com.android.inputmethod.latin", "com.android.permissioncontroller", "com.android.settings" -> "system"
        else -> if (process.startsWith("app.kf.")) "test" else "unknown"
    }
}

internal fun UiAutomation.focusedAnrOwner(): String =
    ParcelFileDescriptor.AutoCloseInputStream(executeShellCommand("dumpsys window displays")).bufferedReader().useLines(::owner)

/** Only touch an explicitly recognized OS dialog on the disposable, opted-in AVD. */
internal fun UiAutomation.waitForSystemProcess() {
    val root = rootInActiveWindow?.takeIf { it.packageName?.toString() == "android" } ?: return
    val wait = root.findAccessibilityNodeInfosByViewId("android:id/aerr_wait").singleOrNull() ?: return
    val process = focusedAnrOwner()
    check(process == "system") { "Blocking ANR on test AVD (owner=$process)" }
    check(wait.windowId == rootInActiveWindow?.windowId && wait.isVisibleToUser && wait.isEnabled &&
        wait.performAction(AccessibilityNodeInfo.ACTION_CLICK)) { "Could not wait for the system process" }
}

class CiFocusTest {
    @Test fun onlyOneFocusedKnownSystemProcessMayReceiveWait() {
        fun window(name: String) = "  mCurrentFocus=Window{7eda2c1 u0 Application Not Responding: $name}"
        val system = window("com.android.systemui")
        val test = window("app.kf.mobile.shared.test")
        assertEquals("system", owner(sequenceOf(" unrelated", system)))
        assertEquals("test", owner(sequenceOf(test)))
        assertEquals("test", owner(sequenceOf(window("app.kf.mobile:service"))))
        assertEquals("unknown", owner(sequenceOf(window("com.android.systemui.other"))))
        assertEquals("unknown", owner(sequenceOf(system, test)))
        assertEquals("unknown", owner(sequenceOf(system.replace("u0", "u1"))))
        assertEquals("unknown", owner(sequenceOf(system.dropLast(1))))
        assertEquals("unknown", owner(sequenceOf(system + " unrelated")))
        assertEquals("unknown", owner(sequenceOf(system.replace("mCurrentFocus", "mLastFocus"))))
        assertEquals("unknown", owner(emptySequence()))
    }
}
