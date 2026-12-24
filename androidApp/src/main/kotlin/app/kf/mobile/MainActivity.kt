package app.kf.mobile

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.PredictiveBackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.kf.data.AndroidFiles
import app.kf.site.androidForum
import app.kf.ui.AndroidKfApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

internal class ReaderViewModel(app: Application) : AndroidViewModel(app) {
    val model = androidForum(viewModelScope, AndroidFiles(app))
}

class MainActivity : ComponentActivity() {
    private val reader by viewModels<ReaderViewModel>()
    private val connectivity by lazy { requireNotNull(getSystemService(ConnectivityManager::class.java)) }
    private val connection = object : ConnectivityManager.NetworkCallback() {
        private var validated: Network? = null

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            if (!capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)) {
                validated = null
            } else if (validated != network) {
                validated = network
                runOnUiThread { if (!isFinishing && !isDestroyed) reader.model.onConnected() }
            }
        }

        override fun onLost(network: Network) {
            if (validated == network) validated = null
        }
    }

    override fun onStart() {
        super.onStart()
        connectivity.registerDefaultNetworkCallback(connection)
    }

    override fun onStop() {
        reader.model.onBackground()
        connectivity.unregisterNetworkCallback(connection)
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val swipe = remember { Animatable(0f) }
            val scope = rememberCoroutineScope()
            val motion = android.animation.ValueAnimator.areAnimatorsEnabled()
            Box(Modifier.fillMaxSize().graphicsLayer {
                translationX = swipe.value * 30.dp.toPx()
                scaleX = 1f - kotlin.math.abs(swipe.value) * .035f
                scaleY = scaleX
            }) {
            AndroidKfApp(reader.model, onDarkChanged = { dark ->
                val bars = SystemBarStyle.auto(0, 0) { dark }
                enableEdgeToEdge(bars, bars)
            }) { enabled, back ->
                val latest = rememberUpdatedState(back)
                PredictiveBackHandler(enabled) { events ->
                    try {
                        events.collect { event ->
                            if (motion) swipe.snapTo(if (event.swipeEdge == 0) event.progress else -event.progress)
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
    }
}
