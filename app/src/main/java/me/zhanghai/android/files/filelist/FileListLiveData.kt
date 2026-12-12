/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.os.AsyncTask
import android.os.Handler
import android.os.Looper
import java.text.Collator
import java8.nio.file.DirectoryIteratorException
import java8.nio.file.Path
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.loadFileItem
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.util.CloseableLiveData
import me.zhanghai.android.files.util.Failure
import me.zhanghai.android.files.util.Loading
import me.zhanghai.android.files.util.Stateful
import me.zhanghai.android.files.util.Success
import me.zhanghai.android.files.util.valueCompat
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future

class FileListLiveData(private val path: Path) : CloseableLiveData<Stateful<List<FileItem>>>() {
    private var future: Future<Unit>? = null

    private val observer: PathObserver

    @Volatile
    private var isChangedWhileInactive = false

    private val mainHandler = Handler(Looper.getMainLooper())

    // The following are only accessed on the main thread.
    private var loadGeneration = 0
    private var isLoading = false
    private var isReloadPending = false

    init {
        loadValue()
        observer = PathObserver(path) { onChangeObserved() }
    }

    fun loadValue() {
        future?.cancel(true)
        isReloadPending = false
        startLoad()
    }

    private fun startLoad() {
        val generation = ++loadGeneration
        isLoading = true
        value = Loading(value?.value)
        future = (AsyncTask.THREAD_POOL_EXECUTOR as ExecutorService).submit<Unit> {
            val perfStart = System.nanoTime()
            me.zhanghai.android.files.file.PerfTrace.reset()
            val value = try {
                path.newDirectoryStream().use { directoryStream ->
                    val fileList = mutableListOf<FileItem>()
                    // Getting a collator clones the default one, so do it once per load.
                    val collator = Collator.getInstance()
                    val iterator = directoryStream.iterator()
                    while (true) {
                        val tIter = System.nanoTime()
                        if (!iterator.hasNext()) {
                            break
                        }
                        val path = iterator.next()
                        me.zhanghai.android.files.file.PerfTrace.iterationNanos.addAndGet(
                            System.nanoTime() - tIter
                        )
                        // Stop a load that was replaced instead of reading the rest for nothing.
                        if (Thread.interrupted()) {
                            throw InterruptedIOException()
                        }
                        try {
                            fileList.add(path.loadFileItem(collator))
                        } catch (e: DirectoryIteratorException) {
                            // TODO: Ignoring such a file can be misleading and we need to support
                            //  files without information.
                            e.printStackTrace()
                        } catch (e: IOException) {
                            e.printStackTrace()
                        }
                    }
                    Success(fileList as List<FileItem>)
                }
            } catch (e: Exception) {
                Failure(valueCompat.value, e)
            }
            run {
                val p = me.zhanghai.android.files.file.PerfTrace
                android.util.Log.i(
                    p.TAG, "load ${path}: ${value.value?.size} items in " +
                        "${p.ms(System.nanoTime() - perfStart)} ms (collation " +
                        "${p.ms(p.collationNanos.get())}, attributes ${p.ms(p.attributesNanos.get())}, " +
                        "mime ${p.ms(p.mimeTypeNanos.get())}, symlinks ${p.ms(p.symlinkNanos.get())}) " +
                        "on ${Thread.currentThread().name}; ${p.detail()}"
                )
            }
            // Only publish the result of the latest load, so that a load that was cancelled (and
            // thus failed with an interruption) never shows up as an error.
            mainHandler.post { onLoadFinished(generation, value) }
        }
    }

    private fun onLoadFinished(generation: Int, value: Stateful<List<FileItem>>) {
        if (generation != loadGeneration) {
            return
        }
        isLoading = false
        this.value = value
        if (isReloadPending) {
            isReloadPending = false
            startLoad()
        }
    }

    private fun onChangeObserved() {
        if (hasActiveObservers()) {
            if (isLoading) {
                // Don't interrupt a load in progress for every change (e.g. during a transfer into
                // this directory on a slow file system), but load again once it has finished.
                isReloadPending = true
            } else {
                loadValue()
            }
        } else {
            isChangedWhileInactive = true
        }
    }

    override fun onActive() {
        if (isChangedWhileInactive) {
            loadValue()
            isChangedWhileInactive = false
        }
    }

    override fun close() {
        observer.close()
        future?.cancel(true)
        ++loadGeneration
        isLoading = false
        isReloadPending = false
    }
}
