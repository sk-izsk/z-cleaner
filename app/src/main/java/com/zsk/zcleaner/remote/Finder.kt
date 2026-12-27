package com.zsk.zcleaner.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.net.Inet4Address
import kotlin.coroutines.resume
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/** [service] names wireless debugging, whose port changes. Null for the fixed port of a TV. */
class Found(val host: String, val port: Int, val service: String?, val pairing: Boolean = false)

/** Looks for devices with debugging on in the own Wi-Fi or cable network. */
class Finder(context: Context) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val net = context.getSystemService(ConnectivityManager::class.java)

    private fun own(): List<Inet4Address> {
        @Suppress("DEPRECATION")
        return net.allNetworks.filter { n ->
            net.getNetworkCapabilities(n)?.let { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) } == true
        }.flatMap { net.getLinkProperties(it)?.linkAddresses.orEmpty() }.mapNotNull { it.address as? Inet4Address }.filter { Link.isNear(it.hostAddress!!) }
    }

    /** Runs until it is no longer collected. */
    fun look(): Flow<Found> = channelFlow {
        val mine = own().map { it.hostAddress!! }
        val gate = Semaphore(48)
        // Older TVs do not announce themselves, so the usual port is tried at every neighbour.
        mine.map { it.substringBeforeLast('.') }.distinct().forEach { near ->
            for (last in 1..254) {
                val host = "$near.$last"
                if (host !in mine) launch { gate.withPermit { if (Link.answers(host, 5555, 500)) send(Found(host, 5555, null)) } }
            }
        }
        launch { announced("_adb-tls-connect._tcp", false).collect { if (it.host !in mine) send(it) } }
        launch { announced("_adb._tcp", false).collect { if (it.host !in mine) send(Found(it.host, it.port, null)) } }
        awaitClose()
    }

    /** Address and name of TVs, which tell everyone in the network what they are called. */
    fun names(): Flow<Pair<String, String>> = announced("_androidtvremote2._tcp", false).mapNotNull { f -> f.service?.let { f.host to it } }

    /** The pairing port of [host], which is only there while its pairing box is open. */
    suspend fun pairingPort(host: String): Int? =
        withTimeoutOrNull(6_000) { announced("_adb-tls-pairing._tcp", true).firstOrNull { it.host == host }?.port }

    /** Where a paired device is now. It gets a new port each time debugging starts, and maybe a new address. */
    suspend fun again(service: String): Found? =
        withTimeoutOrNull(6_000) { announced("_adb-tls-connect._tcp", false).firstOrNull { it.service == service } }

    /** This phone's own wireless debugging, or its pairing box. A port that was just closed can still be announced. */
    suspend fun mine(pairing: Boolean = false): Found? {
        val mine = own().map { it.hostAddress!! }.ifEmpty { return null }
        return withTimeoutOrNull(10_000) {
            announced(if (pairing) "_adb-tls-pairing._tcp" else "_adb-tls-connect._tcp", pairing).firstOrNull { it.host in mine && Link.answers(it.host, it.port, 1_000) }
        }
    }

    private fun announced(type: String, pairing: Boolean): Flow<Found> = channelFlow {
        val names = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) { names.trySend(info) }
            override fun onServiceLost(info: NsdServiceInfo) = Unit
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, error: Int) { names.close() }
            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
        }
        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
        launch {
            // Android answers one of these at a time.
            for (name in names) withTimeoutOrNull(4_000) { resolve(name) }?.let { send(Found(it.first, it.second, name.serviceName, pairing)) }
        }
        awaitClose { runCatching { nsd.stopServiceDiscovery(listener) } }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolve(info: NsdServiceInfo): Pair<String, Int>? = suspendCancellableCoroutine { next ->
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onServiceResolved(done: NsdServiceInfo) {
                if (next.isActive) next.resume((done.host as? Inet4Address)?.hostAddress?.let { it to done.port })
            }

            override fun onResolveFailed(info: NsdServiceInfo, error: Int) { if (next.isActive) next.resume(null) }
        })
    }
}
