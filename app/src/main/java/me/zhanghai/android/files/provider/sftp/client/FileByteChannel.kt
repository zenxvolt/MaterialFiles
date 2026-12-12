/*
 * Copyright (c) 2021 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp.client

import me.zhanghai.android.files.provider.common.AbstractFileByteChannel
import me.zhanghai.android.files.provider.common.map
import me.zhanghai.android.files.util.closeSafe
import me.zhanghai.android.files.util.findCauseByClass
import net.schmizz.concurrent.Promise
import net.schmizz.sshj.sftp.PacketType
import net.schmizz.sshj.sftp.RemoteFile
import net.schmizz.sshj.sftp.RemoteFileAccessor
import net.schmizz.sshj.sftp.Response
import net.schmizz.sshj.sftp.SFTPException
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.AsynchronousCloseException
import java.nio.channels.ClosedByInterruptException
import java.util.ArrayDeque
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/*
 * SFTP is a request/response protocol, so sending one request and waiting for its response before
 * sending the next one limits the throughput to (request size / round-trip time). Both reads and
 * writes are therefore pipelined here, like OpenSSH's sftp client does: reads keep up to
 * MAX_PENDING_READS requests of READ_CHUNK_SIZE in flight ahead of the current position, and
 * writes are coalesced into WRITE_CHUNK_SIZE requests with up to MAX_PENDING_WRITES of them
 * awaiting their response.
 */
class FileByteChannel(
    private val file: RemoteFile,
    isAppend: Boolean
) : AbstractFileByteChannel(isAppend) {
    private val writeLock = Any()
    private val writeBuffer = ByteArray(WRITE_CHUNK_SIZE)
    private var writeBufferPosition = 0L
    private var writeBufferLength = 0
    private val pendingWrites = ArrayDeque<Promise<Response, SFTPException>>()

    private val readLock = Any()
    private val pendingReads = ArrayDeque<PendingRead>()
    private var nextReadOffset = 0L

    override fun onReadAsync(position: Long, size: Int, timeoutMillis: Long): Future<ByteBuffer> {
        try {
            flushWrites()
            synchronized(readLock) {
                if (pendingReads.peekFirst()?.offset != position) {
                    pendingReads.clear()
                    nextReadOffset = position
                }
                fillPendingReads()
            }
        } catch (e: IOException) {
            throw e.maybeToSpecificException()
        }
        return ReadFuture(size).map({ it }, { e ->
            ((e as? ExecutionException)?.cause as? IOException)?.maybeToSpecificException()
                ?.let { ExecutionException(it) } ?: e
        })
    }

    @Throws(IOException::class)
    private fun fillPendingReads() {
        while (pendingReads.size < MAX_PENDING_READS) {
            pendingReads.addLast(
                PendingRead(
                    nextReadOffset,
                    RemoteFileAccessor.asyncRead(file, nextReadOffset, READ_CHUNK_SIZE)
                )
            )
            nextReadOffset += READ_CHUNK_SIZE
        }
    }

    @Throws(IOException::class)
    override fun onWrite(position: Long, source: ByteBuffer) {
        synchronized(writeLock) {
            try {
                if (writeBufferLength > 0
                    && position != writeBufferPosition + writeBufferLength) {
                    sendWriteBuffer()
                }
                var currentPosition = position
                while (source.hasRemaining()) {
                    if (writeBufferLength == 0) {
                        writeBufferPosition = currentPosition
                    }
                    val length = source.remaining()
                        .coerceAtMost(WRITE_CHUNK_SIZE - writeBufferLength)
                    source.get(writeBuffer, writeBufferLength, length)
                    writeBufferLength += length
                    currentPosition += length
                    if (writeBufferLength == WRITE_CHUNK_SIZE) {
                        sendWriteBuffer()
                    }
                }
            } catch (e: IOException) {
                throw e.maybeToSpecificException()
            }
        }
    }

    @Throws(IOException::class)
    private fun sendWriteBuffer() {
        if (writeBufferLength == 0) {
            return
        }
        while (pendingWrites.size >= MAX_PENDING_WRITES) {
            RemoteFileAccessor.checkWriteResponse(file, pendingWrites.removeFirst())
        }
        // asyncWrite() copies the data into the request packet, so the buffer can be reused.
        pendingWrites.addLast(
            RemoteFileAccessor.asyncWrite(
                file, writeBufferPosition, writeBuffer, 0, writeBufferLength
            )
        )
        writeBufferLength = 0
    }

    @Throws(IOException::class)
    private fun flushWrites() {
        synchronized(writeLock) {
            try {
                sendWriteBuffer()
                while (pendingWrites.isNotEmpty()) {
                    RemoteFileAccessor.checkWriteResponse(file, pendingWrites.removeFirst())
                }
            } catch (e: IOException) {
                pendingWrites.clear()
                writeBufferLength = 0
                throw e.maybeToSpecificException()
            }
        }
    }

    @Throws(IOException::class)
    override fun onTruncate(size: Long) {
        flushWrites()
        try {
            file.setLength(size)
        } catch (e: IOException) {
            throw e.maybeToSpecificException()
        }
    }

    @Throws(IOException::class)
    override fun onSize(): Long {
        flushWrites()
        return try {
            file.length()
        } catch (e: IOException) {
            throw e.maybeToSpecificException()
        }
    }

    @Throws(IOException::class)
    override fun onForce(metaData: Boolean) {
        flushWrites()
    }

    private fun IOException.maybeToSpecificException(): IOException =
        when {
            this is SFTPException && statusCode == Response.StatusCode.INVALID_HANDLE -> {
                setClosed()
                AsynchronousCloseException().apply { initCause(this@maybeToSpecificException) }
            }
            findCauseByClass<InterruptedException>() != null -> {
                closeSafe()
                ClosedByInterruptException().apply { initCause(this@maybeToSpecificException) }
            }
            else -> this
        }

    @Throws(IOException::class)
    override fun onClose() {
        try {
            flushWrites()
        } finally {
            try {
                file.close()
            } catch (e: SFTPException) {
                // NO_SUCH_FILE is returned when canceling an in-progress copy to SFTP server.
                if (e.statusCode != Response.StatusCode.NO_SUCH_FILE) {
                    throw e
                }
            }
        }
    }

    private class PendingRead(
        val offset: Long,
        val promise: Promise<Response, SFTPException>
    )

    /*
     * Takes the data from the pending reads only when get() is called, so that a read that is
     * cancelled and never retrieved leaves the pending reads in place for the next one.
     */
    private inner class ReadFuture(private val size: Int) : Future<ByteBuffer> {
        override fun cancel(mayInterruptIfRunning: Boolean): Boolean = false

        override fun isCancelled(): Boolean = false

        override fun isDone(): Boolean =
            synchronized(readLock) { pendingReads.peekFirst()?.promise?.isFulfilled ?: true }

        @Throws(ExecutionException::class, InterruptedException::class)
        override fun get(): ByteBuffer = collect { it.retrieve() }

        @Throws(ExecutionException::class, InterruptedException::class, TimeoutException::class)
        override fun get(timeout: Long, unit: TimeUnit): ByteBuffer =
            collect { it.retrieve(timeout, unit) }

        private inline fun collect(
            retrieve: (Promise<Response, SFTPException>) -> Response
        ): ByteBuffer = synchronized(readLock) {
            val result = ByteArray(size)
            var length = 0
            try {
                while (length < size) {
                    val pendingRead = pendingReads.pollFirst() ?: break
                    val response = retrieve(pendingRead.promise)
                    val dataLength = when (response.type) {
                        PacketType.STATUS -> {
                            response.ensureStatusIs(Response.StatusCode.EOF)
                            0
                        }
                        PacketType.DATA -> response.readUInt32AsInt()
                            .coerceAtMost(READ_CHUNK_SIZE)
                            .coerceAtMost(size - length)
                        else -> throw SFTPException("Unexpected packet type ${response.type}")
                    }
                    System.arraycopy(response.array(), response.rpos(), result, length, dataLength)
                    length += dataLength
                    if (dataLength < READ_CHUNK_SIZE) {
                        // A short read means EOF or a server limit on read size, so the data of
                        // the following pending reads wouldn't be contiguous. Drop them, and the
                        // next read starts again from here.
                        pendingReads.clear()
                        break
                    }
                    fillPendingReads()
                }
            } catch (e: IOException) {
                pendingReads.clear()
                if (e.findCauseByClass<InterruptedException>() != null) {
                    throw InterruptedException().apply { initCause(e) }
                }
                throw ExecutionException(e)
            }
            ByteBuffer.wrap(result, 0, length)
        }
    }

    companion object {
        private const val READ_CHUNK_SIZE = 32 * 1024
        private const val WRITE_CHUNK_SIZE = 32 * 1024
        private const val MAX_PENDING_READS = 128
        private const val MAX_PENDING_WRITES = 64
    }
}
