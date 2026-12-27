package dev.vpsdeck

import android.app.Application
import android.net.*
import dev.vpsdeck.core.ProxyGate
import dev.vpsdeck.store.OptionStore
import dev.vpsdeck.store.Vault

class DeckApp : Application() {
    val vault by lazy { Vault(this) }
    val options by lazy { OptionStore(this) }
    private val cm by lazy { getSystemService(ConnectivityManager::class.java) }
    @Volatile private var watching = false
    @Volatile private var blocked: Network? = null
    @Volatile private var lost: Network? = null
    val gate = ProxyGate {
        if (!watching) null
        else
            runCatching {
                val active = cm.activeNetwork
                active
                    ?.takeIf {
                        it != blocked && it != lost && cm.getNetworkCapabilities(it) != null
                    }
                    ?.networkHandle
            }
                .getOrNull()
    }

    override fun onCreate() {
        super.onCreate()
        val callback =
            object : ConnectivityManager.NetworkCallback() {
                private var current: Network? = null
                private var previousTransports: List<Int>? = null
                private var previousLinks: LinkProperties? = null

                override fun onAvailable(network: Network) {
                    if (current != null && current != network) gate.invalidate()
                    if (current != network) blocked = null
                    lost = null
                    current = network
                    previousTransports = null
                    previousLinks = null
                }

                override fun onLost(network: Network) {
                    // getActiveNetwork() can briefly remain stale while callbacks are delivered.
                    lost = network
                    if (network == current) current = null
                    gate.invalidate()
                }

                override fun onBlockedStatusChanged(network: Network, isBlocked: Boolean) {
                    if (network == current) {
                        blocked = if (isBlocked) network else null
                        if (isBlocked) gate.invalidate()
                    }
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (current != network) return
                    val transports =
                        listOf(
                                NetworkCapabilities.TRANSPORT_WIFI,
                                NetworkCapabilities.TRANSPORT_CELLULAR,
                                NetworkCapabilities.TRANSPORT_ETHERNET,
                                NetworkCapabilities.TRANSPORT_VPN,
                            )
                            .filter(caps::hasTransport)
                    if (previousTransports != null && previousTransports != transports)
                        gate.invalidate()
                    previousTransports = transports
                }

                override fun onLinkPropertiesChanged(
                    network: Network,
                    linkProperties: LinkProperties,
                ) {
                    if (current != network) return
                    val old = previousLinks
                    if (
                        old != null &&
                            (old.interfaceName != linkProperties.interfaceName ||
                                old.routes != linkProperties.routes ||
                                old.linkAddresses != linkProperties.linkAddresses)
                    )
                        gate.invalidate()
                    previousLinks = linkProperties
                }
            }
        watching = runCatching { cm.registerDefaultNetworkCallback(callback) }.isSuccess
    }
}
