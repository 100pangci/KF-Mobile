package app.kf.ui

import android.animation.ValueAnimator
import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import app.kf.presentation.ForumModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.abs

@Composable
fun AndroidReaderHost(model: ForumModel, onDarkChanged: (Boolean) -> Unit = {}) {
    val swipe = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    Box(Modifier.fillMaxSize().graphicsLayer {
        translationX = swipe.value * 30.dp.toPx()
        scaleX = 1f - abs(swipe.value) * .035f
        scaleY = scaleX
    }) {
        AndroidKfApp(model, onDarkChanged) { enabled, back ->
            val latest = rememberUpdatedState(back)
            PredictiveBackHandler(enabled) { events ->
                val motion = ValueAnimator.areAnimatorsEnabled()
                try {
                    events.collect { event ->
                        if (motion) swipe.snapTo(if (event.swipeEdge == BackEventCompat.EDGE_LEFT) event.progress else -event.progress)
                    }
                    swipe.snapTo(0f)
                    latest.value()
                } catch (cancelled: CancellationException) {
                    scope.launch { swipe.animateTo(0f, tween(130)) }
                    throw cancelled
                }
            }
        }
    }
}
