package me.zhanghai.android.files.provider.sftp.client

import net.schmizz.concurrent.Promise
import net.schmizz.keepalive.KeepAlive
import net.schmizz.keepalive.KeepAliveProvider
import net.schmizz.sshj.common.SSHPacket
import net.schmizz.sshj.connection.ConnectionException
import net.schmizz.sshj.connection.ConnectionImpl
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * A keep-alive that detects a connection that stopped working, even while a transfer is stuck
 * sending to it.
 *
 * sshj's own [net.schmizz.keepalive.KeepAliveRunner] sends each keep-alive on its own thread, so
 * when sending is blocked because the network stopped delivering packets, it blocks too and never
 * notices that no response came, and the connection hangs forever. This sends keep-alives on a
 * separate thread, and closes the connection when no response arrives for [timeoutSeconds].
 *
 * The exception that closes the connection has no disconnect reason on purpose, so that sshj
 * doesn't try to send a disconnect message, which would block on the stuck connection as well.
 */
class SshKeepAlive private constructor(
    connection: ConnectionImpl,
    private val timeoutSeconds: Int
) : KeepAlive(connection, "SshKeepAlive") {
    private val sender: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "SshKeepAliveSender").apply { isDaemon = true }
    }

    private var sendFuture: Future<*>? = null

    @Volatile
    private var pendingResponse: Promise<SSHPacket, ConnectionException>? = null

    private var lastResponseTimeNanos = System.nanoTime()

    override fun run() {
        try {
            super.run()
        } finally {
            sender.shutdownNow()
        }
    }

    @Throws(ConnectionException::class)
    override fun doKeepAlive() {
        val now = System.nanoTime()
        // Global requests before authentication are rejected as unimplemented, which closes the
        // connection, and authentication has its own timeout.
        if (!conn.transport.isAuthenticated) {
            lastResponseTimeNanos = now
            return
        }
        val pendingResponse = pendingResponse
        // Any response counts, including a failure, which OpenSSH replies with.
        if (pendingResponse != null && pendingResponse.isFulfilled) {
            lastResponseTimeNanos = now
            this.pendingResponse = null
        }
        if (now - lastResponseTimeNanos >= TimeUnit.SECONDS.toNanos(timeoutSeconds.toLong())) {
            throw ConnectionException("No keep-alive response for $timeoutSeconds seconds")
        }
        // Wait for the response to the last keep-alive, or for it to be sent if sending is blocked.
        if (this.pendingResponse != null || sendFuture?.isDone == false) {
            return
        }
        sendFuture = sender.submit {
            try {
                this.pendingResponse =
                    conn.sendGlobalRequest("keepalive@openssh.com", true, ByteArray(0))
            } catch (e: Exception) {
                // The connection is closing, which the transport handles.
            }
        }
    }

    companion object {
        fun provider(timeoutSeconds: Int): KeepAliveProvider =
            object : KeepAliveProvider() {
                override fun provide(connection: ConnectionImpl): KeepAlive =
                    SshKeepAlive(connection, timeoutSeconds)
            }
    }
}
