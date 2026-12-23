package com.xpport.proxytether.proxy

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

data class ProxyServerConfig(
    val httpEnabled: Boolean = true,
    val httpPort: Int = 8080,
    val socksEnabled: Boolean = true,
    val socksPort: Int = 1080,
    val credentials: ProxyCredentials = ProxyCredentials(),
)

data class ProxyTrafficStats(
    val activeConnections: Int = 0,
    val bytesUp: Long = 0L,
    val bytesDown: Long = 0L,
)

class ProxyServer(
    private val config: ProxyServerConfig,
    private val clientFilter: ClientFilter = ClientFilter(),
    private val relay: Relay = Relay(),
    private val maxConnections: Int = MAX_CONNECTIONS,
    private val onLog: (String) -> Unit = {},
    private val onStatsChanged: (ProxyTrafficStats) -> Unit = {},
) {

    private val running = AtomicBoolean(false)
    private val serverSockets = CopyOnWriteArrayList<ServerSocket>()
    private val socketRegistry = SocketRegistry()
    private val connectionSlots = Semaphore(maxConnections, true)

    private val activeConnections = AtomicInteger(0)
    private val bytesUp = AtomicLong(0L)
    private val bytesDown = AtomicLong(0L)

    private val scope = CoroutineScope(SupervisorJob() + relay.dispatcher)

    @Volatile
    var boundHttpPort: Int? = null
        private set

    @Volatile
    var boundSocksPort: Int? = null
        private set

    fun start() {
        if (!config.httpEnabled && !config.socksEnabled) {
            throw IllegalArgumentException("Enable at least one proxy protocol (HTTP or SOCKS5)")
        }
        if (config.httpEnabled && config.socksEnabled &&
            config.httpPort != 0 && config.httpPort == config.socksPort
        ) {
            throw IllegalArgumentException("HTTP and SOCKS5 ports must be different")
        }
        if (!running.compareAndSet(false, true)) {
            return
        }

        val httpHandler = HttpHandler(clientFilter, relay, config.credentials, onLog)
        val socksHandler = SocksHandler(clientFilter, relay, config.credentials, onLog)

        try {
            if (config.httpEnabled) {
                val httpServer = bindServerSocket(config.httpPort)
                serverSockets.add(httpServer)
                boundHttpPort = httpServer.localPort
                onLog("HTTP proxy listening on 0.0.0.0:${httpServer.localPort}")
                launchAcceptLoop("HTTP", httpServer) { client ->
                    httpHandler.handle(
                        client = client,
                        registry = socketRegistry,
                        onBytesUp = ::addBytesUp,
                        onBytesDown = ::addBytesDown,
                    )
                }
            }

            if (config.socksEnabled) {
                val socksServer = bindServerSocket(config.socksPort)
                serverSockets.add(socksServer)
                boundSocksPort = socksServer.localPort
                onLog("SOCKS5 proxy listening on 0.0.0.0:${socksServer.localPort}")
                launchAcceptLoop("SOCKS5", socksServer) { client ->
                    socksHandler.handle(
                        client = client,
                        registry = socketRegistry,
                        onBytesUp = ::addBytesUp,
                        onBytesDown = ::addBytesDown,
                    )
                }
            }

            if (config.credentials.enabled) {
                onLog("Authentication enabled for user '${config.credentials.username}'")
            }
        } catch (e: Exception) {
            stop()
            throw e
        }
    }

    fun stop() {
        val wasRunning = running.getAndSet(false)
        val servers = serverSockets.toList()
        serverSockets.clear()
        for (server in servers) {
            try {
                server.close()
            } catch (_: Exception) {
                // Ignore close errors during shutdown.
            }
        }

        // Closing every open socket interrupts blocking reads immediately.
        socketRegistry.closeAll()
        boundHttpPort = null
        boundSocksPort = null
        scope.cancel()

        if (wasRunning) {
            onLog("Proxy server stopped")
        }
        emitStats()
    }

    fun currentStats(): ProxyTrafficStats = ProxyTrafficStats(
        activeConnections = activeConnections.get(),
        bytesUp = bytesUp.get(),
        bytesDown = bytesDown.get(),
    )

    private fun bindServerSocket(port: Int): ServerSocket {
        val server = ServerSocket()
        server.reuseAddress = true
        server.bind(InetSocketAddress("0.0.0.0", port))
        return server
    }

    private fun launchAcceptLoop(
        protocol: String,
        serverSocket: ServerSocket,
        handler: suspend (Socket) -> Unit,
    ) {
        scope.launch {
            while (running.get() && !serverSocket.isClosed) {
                val client = try {
                    serverSocket.accept()
                } catch (_: SocketException) {
                    if (!running.get() || serverSocket.isClosed) break
                    continue
                } catch (e: IOException) {
                    if (!running.get() || serverSocket.isClosed) break
                    onLog("$protocol accept error: ${e.message ?: e.javaClass.simpleName}")
                    continue
                }

                try {
                    client.tcpNoDelay = true
                } catch (_: Exception) {
                    // Ignore.
                }

                when (val check = clientFilter.checkClient(client)) {
                    is ClientCheckResult.Rejected -> {
                        onLog(
                            "$protocol rejected client ${check.remoteAddress} on interface '${check.interfaceName}'"
                        )
                        SocketRegistry.safeClose(client)
                        continue
                    }
                    is ClientCheckResult.Allowed -> Unit
                }

                if (!connectionSlots.tryAcquire()) {
                    onLog("$protocol connection cap ($maxConnections) reached; dropping ${client.inetAddress?.hostAddress}")
                    SocketRegistry.safeClose(client)
                    continue
                }

                if (!socketRegistry.register(client)) {
                    connectionSlots.release()
                    continue
                }

                activeConnections.incrementAndGet()
                emitStats()

                scope.launch {
                    try {
                        handler(client)
                    } catch (e: Exception) {
                        if (running.get()) {
                            onLog("$protocol handler error: ${e.message ?: e.javaClass.simpleName}")
                        }
                    } finally {
                        socketRegistry.unregister(client)
                        SocketRegistry.safeClose(client)
                        activeConnections.decrementAndGet()
                        connectionSlots.release()
                        emitStats()
                    }
                }
            }
        }
    }

    private fun addBytesUp(delta: Long) {
        if (delta <= 0L) return
        bytesUp.addAndGet(delta)
        emitStats()
    }

    private fun addBytesDown(delta: Long) {
        if (delta <= 0L) return
        bytesDown.addAndGet(delta)
        emitStats()
    }

    private fun emitStats() {
        onStatsChanged(currentStats())
    }

    companion object {
        const val MAX_CONNECTIONS = 256
    }
}
