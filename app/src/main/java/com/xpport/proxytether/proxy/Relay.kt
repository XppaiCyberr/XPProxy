package com.xpport.proxytether.proxy

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class SocketRegistry {
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    private val closed = AtomicBoolean(false)

    fun register(socket: Socket): Boolean {
        if (closed.get()) {
            safeClose(socket)
            return false
        }
        sockets.add(socket)
        if (closed.get()) {
            sockets.remove(socket)
            safeClose(socket)
            return false
        }
        return true
    }

    fun unregister(socket: Socket) {
        sockets.remove(socket)
    }

    fun closeAll() {
        closed.set(true)
        val snapshot = sockets.toList()
        sockets.clear()
        for (socket in snapshot) {
            safeClose(socket)
        }
    }

    fun activeSocketCount(): Int = sockets.size

    companion object {
        fun safeClose(socket: Socket?) {
            if (socket == null) return
            try {
                socket.close()
            } catch (_: Exception) {
                // Ignore errors during forced close.
            }
        }
    }
}

class Relay(
    val dispatcher: CoroutineDispatcher = defaultRelayDispatcher,
    val connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
    val idleTimeoutMs: Long = DEFAULT_IDLE_TIMEOUT_MS,
    val socketPollTimeoutMs: Int = DEFAULT_POLL_TIMEOUT_MS,
    val bufferSize: Int = DEFAULT_BUFFER_SIZE,
) {

    fun connectUpstream(
        address: InetAddress,
        port: Int,
        registry: SocketRegistry,
    ): Socket {
        val socket = Socket()
        if (!registry.register(socket)) {
            throw IOException("Proxy server is stopping")
        }
        try {
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(address, port), connectTimeoutMs)
            return socket
        } catch (e: Exception) {
            registry.unregister(socket)
            SocketRegistry.safeClose(socket)
            throw e
        }
    }

    suspend fun relay(
        client: Socket,
        upstream: Socket,
        initialClientPayload: ByteArray = ByteArray(0),
        onBytesUp: (Long) -> Unit = {},
        onBytesDown: (Long) -> Unit = {},
    ) {
        val pollTimeout = minOf(socketPollTimeoutMs.toLong(), idleTimeoutMs).coerceAtLeast(50L).toInt()
        val idleTimeoutNanos = TimeUnit.MILLISECONDS.toNanos(idleTimeoutMs)
        val lastActivityNanos = AtomicLong(System.nanoTime())

        try {
            client.soTimeout = pollTimeout
            upstream.soTimeout = pollTimeout
        } catch (_: Exception) {
            // Socket may already be closed; copy loops will exit cleanly.
        }

        coroutineScope {
            val upJob = launch(dispatcher) {
                try {
                    val out = upstream.getOutputStream()
                    if (initialClientPayload.isNotEmpty()) {
                        out.write(initialClientPayload)
                        out.flush()
                        lastActivityNanos.set(System.nanoTime())
                        onBytesUp(initialClientPayload.size.toLong())
                    }
                    copyLoop(
                        source = client,
                        destination = upstream,
                        lastActivityNanos = lastActivityNanos,
                        idleTimeoutNanos = idleTimeoutNanos,
                        onBytes = onBytesUp,
                    )
                } catch (_: IOException) {
                    // Normal termination or peer reset.
                } finally {
                    safeShutdownOutput(upstream)
                }
            }

            val downJob = launch(dispatcher) {
                try {
                    copyLoop(
                        source = upstream,
                        destination = client,
                        lastActivityNanos = lastActivityNanos,
                        idleTimeoutNanos = idleTimeoutNanos,
                        onBytes = onBytesDown,
                    )
                } catch (_: IOException) {
                    // Normal termination or peer reset.
                } finally {
                    safeShutdownOutput(client)
                }
            }

            upJob.join()
            downJob.join()
        }
    }

    private fun copyLoop(
        source: Socket,
        destination: Socket,
        lastActivityNanos: AtomicLong,
        idleTimeoutNanos: Long,
        onBytes: (Long) -> Unit,
    ) {
        val input = source.getInputStream()
        val output = destination.getOutputStream()
        val buffer = ByteArray(bufferSize)

        while (!source.isClosed && !destination.isClosed) {
            val read = try {
                input.read(buffer)
            } catch (_: SocketTimeoutException) {
                val idleFor = System.nanoTime() - lastActivityNanos.get()
                if (idleFor >= idleTimeoutNanos) {
                    SocketRegistry.safeClose(source)
                    SocketRegistry.safeClose(destination)
                    return
                }
                continue
            }

            if (read == -1) {
                output.flush()
                return
            }

            if (read > 0) {
                output.write(buffer, 0, read)
                output.flush()
                lastActivityNanos.set(System.nanoTime())
                onBytes(read.toLong())
            }
        }
    }

    private fun safeShutdownOutput(socket: Socket) {
        if (socket.isClosed) return
        try {
            if (!socket.isOutputShutdown) {
                socket.shutdownOutput()
            }
        } catch (_: Exception) {
            // Already closed or half-closed.
        }
    }

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 10_000
        const val DEFAULT_IDLE_TIMEOUT_MS = 5 * 60 * 1_000L
        const val DEFAULT_POLL_TIMEOUT_MS = 15_000
        const val DEFAULT_BUFFER_SIZE = 32 * 1024

        @OptIn(ExperimentalCoroutinesApi::class)
        val defaultRelayDispatcher: CoroutineDispatcher =
            Dispatchers.IO.limitedParallelism(512)
    }
}
