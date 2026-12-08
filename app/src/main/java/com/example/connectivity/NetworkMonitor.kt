package com.example.connectivity

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class NetworkTransport {
    WIFI,
    CELLULAR,
    ETHERNET,
    OTHER,
    NONE
}

data class ConnectivityStatus(
    val isOnline: Boolean = true,
    val transport: NetworkTransport = NetworkTransport.WIFI,
    val label: String = "Online"
)

interface ConnectivityObserver {
    val status: StateFlow<ConnectivityStatus>
    fun refresh(): ConnectivityStatus
    fun release() {}
}

class NetworkMonitor(context: Context) : ConnectivityObserver {
    private val appContext = context.applicationContext
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _status = MutableStateFlow(readCurrentStatus())
    override val status: StateFlow<ConnectivityStatus> = _status.asStateFlow()

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            _status.value = readCurrentStatus()
        }

        override fun onLost(network: Network) {
            _status.value = readCurrentStatus()
        }

        override fun onCapabilitiesChanged(
            network: Network,
            networkCapabilities: NetworkCapabilities
        ) {
            _status.value = readCurrentStatus()
        }

        override fun onUnavailable() {
            _status.value = ConnectivityStatus(
                isOnline = false,
                transport = NetworkTransport.NONE,
                label = "Offline"
            )
        }
    }

    init {
        registerCallbackSafely()
    }

    private fun registerCallbackSafely() {
        val cm = connectivityManager ?: return
        runCatching {
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            cm.registerNetworkCallback(request, networkCallback)
        }
    }

    override fun refresh(): ConnectivityStatus {
        val updated = readCurrentStatus()
        _status.value = updated
        return updated
    }

    override fun release() {
        val cm = connectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(networkCallback) }
    }

    private fun readCurrentStatus(): ConnectivityStatus {
        val cm = connectivityManager
            ?: return ConnectivityStatus(isOnline = false, transport = NetworkTransport.NONE, label = "Offline")
        return runCatching {
            val network = cm.activeNetwork
                ?: return ConnectivityStatus(isOnline = false, transport = NetworkTransport.NONE, label = "Offline")
            val caps = cm.getNetworkCapabilities(network)
                ?: return ConnectivityStatus(isOnline = false, transport = NetworkTransport.NONE, label = "Offline")

            val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            val isValidated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)

            if (!hasInternet || !isValidated) {
                return ConnectivityStatus(isOnline = false, transport = NetworkTransport.NONE, label = "Offline")
            }

            val transport = when {
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkTransport.WIFI
                caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkTransport.CELLULAR
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkTransport.ETHERNET
                else -> NetworkTransport.OTHER
            }
            val label = when (transport) {
                NetworkTransport.WIFI -> "Online • Wi-Fi"
                NetworkTransport.CELLULAR -> "Online • Mobile"
                NetworkTransport.ETHERNET -> "Online • Ethernet"
                NetworkTransport.OTHER -> "Online"
                NetworkTransport.NONE -> "Offline"
            }
            ConnectivityStatus(isOnline = true, transport = transport, label = label)
        }.getOrElse {
            ConnectivityStatus(isOnline = false, transport = NetworkTransport.NONE, label = "Offline")
        }
    }
}
