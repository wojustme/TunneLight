package app.tunnelight.vpn

import android.content.pm.PackageManager
import android.net.*
import android.net.NetworkCapabilities.*
import android.os.ParcelFileDescriptor
import android.system.OsConstants
import app.tunnelight.data.Profile
import io.nekohasekai.libbox.*
import io.nekohasekai.libbox.NetworkInterface as BoxInterface
import java.net.InetSocketAddress
import java.net.NetworkInterface

internal class Strings(private val values: List<String>) : StringIterator {
    private val items = values.iterator()

    override fun hasNext() = items.hasNext()

    override fun len() = values.size

    override fun next() = items.next()
}

internal class AndroidPlatform(
    private val vpn: BoxVpnService,
    private val networkChange: (Boolean) -> Unit,
) : PlatformInterface {
    private val cm = vpn.getSystemService(ConnectivityManager::class.java)
    @Volatile var profile = Profile()
    @Volatile
    var descriptor: ParcelFileDescriptor? = null
        private set

    @Volatile private var monitor: ConnectivityManager.NetworkCallback? = null

    @Suppress("DEPRECATION")
    fun hasUnderlyingNetwork() =
        cm.allNetworks.any { network ->
            cm.getNetworkCapabilities(network)?.let {
                it.hasCapability(NET_CAPABILITY_INTERNET) &&
                    it.hasCapability(NET_CAPABILITY_NOT_VPN)
            } == true
        }

    override fun openTun(options: TunOptions): Int {
        check(VpnService.prepare(vpn) == null)
        val builder = vpn.Builder().setSession("TunneLight").setMtu(options.mtu).setMetered(false)
        val config = profile
        if (config.allowOnly) {
            var included = 0
            for (app in config.apps - vpn.packageName) {
                try {
                    builder.addAllowedApplication(app)
                    included++
                } catch (_: PackageManager.NameNotFoundException) {
                    /* since uninstalled */
                }
            }
            require(included > 0) { "No installed apps selected" }
        } else {
            builder.addDisallowedApplication(vpn.packageName)
            for (app in config.apps - vpn.packageName) {
                try {
                    builder.addDisallowedApplication(app)
                } catch (_: PackageManager.NameNotFoundException) {}
            }
        }
        fun addAddresses(addresses: RoutePrefixIterator) {
            while (addresses.hasNext()) {
                val entry = addresses.next()
                builder.addAddress(entry.address(), entry.prefix())
            }
        }
        addAddresses(options.inet4Address)
        addAddresses(options.inet6Address)
        val servers = options.dnsServerAddress
        while (servers.hasNext()) builder.addDnsServer(servers.next())
        builder.addRoute("0.0.0.0", 0)
        if (config.ipv6) builder.addRoute("::", 0)
        val current = checkNotNull(builder.establish()) { "VPN permission was revoked" }
        descriptor?.close()
        descriptor = current
        // libbox duplicates the descriptor. We retain the Android side for explicit teardown.
        return current.fd
    }

    override fun usePlatformAutoDetectInterfaceControl() = true

    override fun autoDetectInterfaceControl(fd: Int) {
        check(vpn.protect(fd))
    }

    override fun findConnectionOwner(
        ipProtocol: Int,
        sourceAddress: String,
        sourcePort: Int,
        destinationAddress: String,
        destinationPort: Int,
    ): ConnectionOwner {
        val uid =
            cm.getConnectionOwnerUid(
                ipProtocol,
                InetSocketAddress(sourceAddress, sourcePort),
                InetSocketAddress(destinationAddress, destinationPort),
            )
        check(uid >= 0)
        val packages = vpn.packageManager.getPackagesForUid(uid)?.toList().orEmpty()
        return ConnectionOwner().apply {
            userId = uid
            userName = packages.firstOrNull().orEmpty()
            setAndroidPackageNames(Strings(packages))
        }
    }

    override fun startDefaultInterfaceMonitor(listener: InterfaceUpdateListener) {
        unregister()
        val request =
            NetworkRequest.Builder()
                .addCapability(NET_CAPABILITY_INTERNET)
                .addCapability(NET_CAPABILITY_NOT_VPN)
                .build()
        val callback =
            object : ConnectivityManager.NetworkCallback() {
                private var active: Network? = null

                override fun onAvailable(network: Network) {
                    active = network
                }

                override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
                    if (monitor !== this || network != active) return
                    val name = lp.interfaceName ?: return
                    val index =
                        runCatching { NetworkInterface.getByName(name)?.index }.getOrNull()
                            ?: return
                    val caps = cm.getNetworkCapabilities(network)
                    listener.updateDefaultInterface(
                        name,
                        index,
                        caps?.hasCapability(NET_CAPABILITY_NOT_METERED) == false,
                        false,
                    )
                    vpn.setUnderlyingNetworks(arrayOf(network))
                    networkChange(true)
                }

                override fun onLost(network: Network) {
                    if (monitor !== this || active != network) return
                    active = null
                    listener.updateDefaultInterface("", -1, false, false)
                    networkChange(false)
                }
            }
        monitor = callback
        cm.requestNetwork(request, callback)
    }

    private fun unregister() {
        val current = monitor ?: return
        monitor = null
        runCatching { cm.unregisterNetworkCallback(current) }
    }

    override fun closeDefaultInterfaceMonitor(listener: InterfaceUpdateListener) = unregister()

    @Suppress("DEPRECATION")
    override fun getInterfaces(): NetworkInterfaceIterator {
        val interfaces =
            cm.allNetworks
                .mapNotNull { net ->
                    val caps = cm.getNetworkCapabilities(net) ?: return@mapNotNull null
                    if (!caps.hasCapability(NET_CAPABILITY_NOT_VPN)) return@mapNotNull null
                    val lp = cm.getLinkProperties(net) ?: return@mapNotNull null
                    val iface =
                        runCatching {
                                NetworkInterface.getByName(
                                    lp.interfaceName ?: return@mapNotNull null
                                )
                            }
                            .getOrNull() ?: return@mapNotNull null
                    BoxInterface().apply {
                        name = iface.name
                        index = iface.index
                        mtu = runCatching { iface.mtu }.getOrDefault(1500)
                        addresses =
                            Strings(
                                lp.linkAddresses.map {
                                    it.address.hostAddress!!.substringBefore('%') +
                                        "/" +
                                        it.prefixLength
                                }
                            )
                        dnsServer = Strings(lp.dnsServers.mapNotNull { it.hostAddress })
                        gateway = Strings(lp.routes.mapNotNull { it.gateway?.hostAddress })
                        flags =
                            OsConstants.IFF_UP or
                                OsConstants.IFF_RUNNING or
                                OsConstants.IFF_MULTICAST
                        type =
                            when {
                                caps.hasTransport(TRANSPORT_WIFI) -> Libbox.InterfaceTypeWIFI
                                caps.hasTransport(TRANSPORT_CELLULAR) ->
                                    Libbox.InterfaceTypeCellular
                                caps.hasTransport(TRANSPORT_ETHERNET) ->
                                    Libbox.InterfaceTypeEthernet
                                else -> Libbox.InterfaceTypeOther
                            }
                        metered = !caps.hasCapability(NET_CAPABILITY_NOT_METERED)
                    }
                }
                .iterator()
        return object : NetworkInterfaceIterator {
            override fun hasNext() = interfaces.hasNext()

            override fun next(): BoxInterface = interfaces.next()
        }
    }

    fun release() {
        unregister()
        runCatching { descriptor?.close() }
        descriptor = null
        profile = Profile()
    }

    override fun localDNSTransport(): LocalDNSTransport? = null

    override fun readWIFIState(): WIFIState? = null

    override fun clearDNSCache() = Unit

    override fun underNetworkExtension() = false

    override fun underAppStore() = false

    override fun includeAllNetworks() = false

    override fun registerMyInterface(name: String) = Unit

    override fun sendNotification(notification: Notification) = Unit

    override fun cancelNotification(identifier: String, typeID: Int) = Unit

    override fun startNeighborMonitor(listener: NeighborUpdateListener) = Unit

    override fun closeNeighborMonitor(listener: NeighborUpdateListener) = Unit

    override fun usePlatformShell() = false

    override fun usePlatformBridge() = false

    override fun tailscaleHostname() = ""

    override fun checkPlatformShell(): Unit = throw UnsupportedOperationException()

    override fun createBridge(options: BridgeOptions): BridgeSession =
        throw UnsupportedOperationException()

    override fun readSystemSSHHostKey(): String = throw UnsupportedOperationException()

    override fun lookupUser(username: String): PlatformUser = throw UnsupportedOperationException()

    override fun lookupSFTPServer(): String = throw UnsupportedOperationException()

    override fun openShellSession(
        user: PlatformUser,
        command: String,
        environ: StringIterator,
        term: String,
        rows: Int,
        cols: Int,
    ): ShellSession = throw UnsupportedOperationException()
}
