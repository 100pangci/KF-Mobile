package app.kf.mobile

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.kf.data.AndroidFiles
import app.kf.presentation.ForumModel
import app.kf.ui.AndroidKfApp

internal class ReaderViewModel(app: Application) : AndroidViewModel(app) {
    val model = ForumModel(viewModelScope, AndroidFiles(app))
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
            AndroidKfApp(reader.model, onDarkChanged = { dark ->
                val bars = SystemBarStyle.auto(0, 0) { dark }
                enableEdgeToEdge(bars, bars)
            }) { enabled, back ->
                BackHandler(enabled, back)
            }
        }
    }
}
