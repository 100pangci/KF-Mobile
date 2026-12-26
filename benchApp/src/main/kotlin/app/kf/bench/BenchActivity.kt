package app.kf.bench

import android.app.Application
import android.os.Build
import android.os.Bundle
import android.os.Trace
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.activity.ComponentActivity
import androidx.activity.compose.ReportDrawnWhen
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.kf.presentation.AppState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.FileDescriptor
import java.io.PrintWriter

internal class BenchModel(app: Application) : AndroidViewModel(app) {
    init { site = app.getSharedPreferences("synthetic-site", Application.MODE_PRIVATE) }
    val model = createModel(app, viewModelScope)
    init {
        viewModelScope.launch {
            val state = model.state.first { it !is AppState.Starting }
            if (state is AppState.SignIn && state.problem == null) model.login("示例", "虚构输入")
        }
    }
}

class BenchActivity : ComponentActivity() {
    private val holder by viewModels<BenchModel>()
    private val reader get() = (holder.model.state.value as? AppState.Active)?.reader
    private var pending: String? = null
    private var composed: String? = null
    private var downX = 0f
    private var downY = 0f
    private val slop by lazy { ViewConfiguration.get(this).scaledTouchSlop }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val state by holder.model.state.collectAsState()
            val active = (state as? AppState.Active)?.reader
            val home = active?.home?.state?.collectAsState()?.value?.value
            val topic = active?.navigation?.collectAsState()?.value?.topic
            val ready = active?.reading?.state?.collectAsState()?.value?.value != null
            ReportDrawnWhen { home?.feed?.isNotEmpty() == true }
            RenderForum(holder.model)
            SideEffect {
                composed = when {
                    topic != null && ready -> "KFOpen"
                    topic == null && home != null -> "KFBack"
                    else -> null
                }
            }
        }
        // End on submission of the destination frame. This precedes physical display scanout.
        val observer = window.decorView.viewTreeObserver
        observer.addOnPreDrawListener {
            val section = pending
            if (Build.VERSION.SDK_INT >= 29 && section != null && section == composed) {
                pending = null
                window.decorView.viewTreeObserver.registerFrameCommitCallback { Trace.endAsyncSection(section, 1) }
            }
            true
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            downX = event.x
            downY = event.y
        }
        // The end of a swipe must not start an unmatched back-navigation section.
        if (Build.VERSION.SDK_INT >= 29 && event.actionMasked == MotionEvent.ACTION_UP && Trace.isEnabled() &&
            pending == null && kotlin.math.abs(event.x - downX) <= slop && kotlin.math.abs(event.y - downY) <= slop) {
            val destination = when (composed) {
                "KFOpen" -> "KFBack"
                "KFBack" -> "KFOpen"
                else -> null
            }
            if (destination != null) {
                pending = destination
                Trace.beginAsyncSection(destination, 1)
            }
        }
        return super.dispatchTouchEvent(event)
    }

    override fun onStop() {
        background(holder.model)
        super.onStop()
    }

    override fun dump(prefix: String, fd: FileDescriptor?, writer: PrintWriter, args: Array<out String>?) {
        super.dump(prefix, fd, writer, args)
        reader?.let {
            val busy = it.home.state.value.busy || it.reading.state.value.busy
            writer.println("KFStats pages=${readingPages(it)} requests=${requests.get()} saved=${it.favorites.value.size} busy=$busy favoriteReads=${favoriteReads.get()}")
        }
    }
}
