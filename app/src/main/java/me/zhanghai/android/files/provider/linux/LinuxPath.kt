/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.linux

import android.app.AppOpsManager
import android.os.Build
import android.os.Parcel
import android.os.Parcelable
import android.os.Process
import android.os.storage.StorageVolume
import java.io.File
import java.io.IOException
import java8.nio.file.LinkOption
import java8.nio.file.Path
import java8.nio.file.ProviderMismatchException
import java8.nio.file.WatchEvent
import java8.nio.file.WatchKey
import java8.nio.file.WatchService
import kotlin.concurrent.Volatile
import me.zhanghai.android.files.app.appOpsManager
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.compat.AppOpsManagerCompat
import me.zhanghai.android.files.compat.checkOpRawNoThrowCompat
import me.zhanghai.android.files.compat.isPrimaryCompat
import me.zhanghai.android.files.compat.opPackageNameCompat
import me.zhanghai.android.files.compat.pathFileCompat
import me.zhanghai.android.files.provider.common.ByteString
import me.zhanghai.android.files.provider.common.ByteStringListPath
import me.zhanghai.android.files.provider.root.RootablePath
import me.zhanghai.android.files.storage.StorageVolumeListLiveData
import me.zhanghai.android.files.util.readParcelable
import me.zhanghai.android.files.util.valueCompat

internal class LinuxPath : ByteStringListPath<LinuxPath>, RootablePath {
    private val fileSystem: LinuxFileSystem

    constructor(fileSystem: LinuxFileSystem, path: ByteString) : super(
        LinuxFileSystem.SEPARATOR, path
    ) {
        this.fileSystem = fileSystem
    }

    private constructor(
        fileSystem: LinuxFileSystem,
        absolute: Boolean,
        segments: List<ByteString>
    ) : super(LinuxFileSystem.SEPARATOR, absolute, segments) {
        this.fileSystem = fileSystem
    }

    override fun isPathAbsolute(path: ByteString): Boolean =
        path.isNotEmpty() && path[0] == LinuxFileSystem.SEPARATOR

    override fun createPath(path: ByteString): LinuxPath = LinuxPath(fileSystem, path)

    override fun createPath(absolute: Boolean, segments: List<ByteString>): LinuxPath =
        LinuxPath(fileSystem, absolute, segments)

    override val defaultDirectory: LinuxPath
        get() = fileSystem.defaultDirectory

    override fun getFileSystem(): LinuxFileSystem = fileSystem

    override fun getRoot(): LinuxPath? = if (isAbsolute) fileSystem.rootDirectory else null

    @Throws(IOException::class)
    override fun toRealPath(vararg options: LinkOption): LinuxPath {
        throw UnsupportedOperationException()
    }

    override fun toFile(): File = File(toString())

    @Throws(IOException::class)
    override fun register(
        watcher: WatchService,
        events: Array<WatchEvent.Kind<*>>,
        vararg modifiers: WatchEvent.Modifier
    ): WatchKey {
        if (watcher !is LocalLinuxWatchService) {
            throw ProviderMismatchException(watcher.toString())
        }
        return watcher.register(this, events, *modifiers)
    }

    // This is checked for every file access in automatic root mode, e.g. twice for every file when
    // listing a directory, so it works on strings and caches the storage volume directories
    // instead of creating File objects and calling StorageVolume.getPath() by reflection each time.
    override fun isRootRequired(isAttributeAccess: Boolean): Boolean {
        val path = toString()
        return storageVolumeDirectories.none {
            path.isInDirectory(it.directory) &&
                path.isAccessibleInStorageVolume(it, isAttributeAccess)
        }
    }

    private fun String.isAccessibleInStorageVolume(
        directories: StorageVolumeDirectories,
        isAttributeAccess: Boolean
    ): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val parentDirectory = parentDirectory
            val androidDataDirectory = directories.androidData
            val isInAndroidDataDirectory = if (isAttributeAccess && parentDirectory != null) {
                parentDirectory.isInDirectory(androidDataDirectory)
            } else {
                isInDirectory(androidDataDirectory)
            }
            if (isInAndroidDataDirectory) {
                return isInDirectory(directories.appData)
            }
            val androidObbDirectory = directories.androidObb
            val isInAndroidObbDirectory = if (isAttributeAccess && parentDirectory != null) {
                parentDirectory.isInDirectory(androidObbDirectory)
            } else {
                isInDirectory(androidObbDirectory)
            }
            if (isInAndroidObbDirectory) {
                // Note that StorageManagerService won't automatically kill and restart our process
                // when we are granted REQUEST_INSTALL_PACKAGES for us to get access to Android/obb
                // immediately since S, similar to it not automatically killing and restarting our
                // process when we are granted MANAGE_EXTERNAL_STORAGE for us to get access to
                // external storage volumes immediately. But we aren't handling the latter anyway,
                // so let's not handle the former here either.
                if (isRequestInstallPackagesAllowed()) {
                    return true
                }
                return isInDirectory(directories.appObb)
            }
        }
        return true
    }

    private constructor(source: Parcel) : super(source) {
        fileSystem = source.readParcelable()!!
    }

    override fun writeToParcel(dest: Parcel, flags: Int) {
        super.writeToParcel(dest, flags)

        dest.writeParcelable(fileSystem, flags)
    }

    companion object {
        @JvmField
        val CREATOR = object : Parcelable.Creator<LinuxPath> {
            override fun createFromParcel(source: Parcel): LinuxPath = LinuxPath(source)

            override fun newArray(size: Int): Array<LinuxPath?> = arrayOfNulls(size)
        }

        private const val ANDROID_DATA = "Android/data"
        private const val ANDROID_OBB = "Android/obb"

        private class StorageVolumeDirectories(val directory: String) {
            val androidData = directory.resolve(ANDROID_DATA)
            val appData = androidData.resolve(application.packageName)
            val androidObb = directory.resolve(ANDROID_OBB)
            val appObb = androidObb.resolve(application.packageName)
        }

        @Volatile
        private var storageVolumeDirectoriesCache:
            Pair<List<StorageVolume>, List<StorageVolumeDirectories>>? = null

        private val storageVolumeDirectories: List<StorageVolumeDirectories>
            get() {
                val storageVolumes = StorageVolumeListLiveData.valueCompat
                storageVolumeDirectoriesCache?.let { (cachedStorageVolumes, directories) ->
                    if (cachedStorageVolumes === storageVolumes) {
                        return directories
                    }
                }
                return storageVolumes
                    .filter {
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R || it.isPrimaryCompat
                    }
                    .map { StorageVolumeDirectories(it.pathFileCompat.path) }
                    .also { storageVolumeDirectoriesCache = storageVolumes to it }
            }

        /** Same as [File.startsWith] for absolute normalized paths. */
        private fun String.isInDirectory(directory: String): Boolean {
            if (directory == "/") {
                return startsWith("/")
            }
            return startsWith(directory) &&
                (length == directory.length || this[directory.length] == '/')
        }

        private val String.parentDirectory: String?
            get() {
                val index = lastIndexOf('/')
                return when {
                    index > 0 -> substring(0, index)
                    index == 0 && length > 1 -> "/"
                    else -> null
                }
            }

        private fun String.resolve(child: String): String =
            if (endsWith('/')) this + child else "$this/$child"

        // IPC for checking the app op is expensive, and we'll be killed by StorageManagerService
        // when losing the app op, so let's just cache the result if it was ever allowed.
        @Volatile
        private var wasRequestInstallPackagesAllowed = false
        private fun isRequestInstallPackagesAllowed(): Boolean {
            if (wasRequestInstallPackagesAllowed) {
                return true
            }
            // We'll never have the signature|appop permission itself, so we only need to check the
            // app op against MODE_ALLOWED.
            return (
                appOpsManager.checkOpRawNoThrowCompat(
                    AppOpsManagerCompat.OPSTR_REQUEST_INSTALL_PACKAGES,
                    Process.myUid(),
                    application.opPackageNameCompat,
                    null
                ) == AppOpsManager.MODE_ALLOWED
            )
                .also { wasRequestInstallPackagesAllowed = it }
        }
    }
}

val Path.isLinuxPath: Boolean
    get() = this is LinuxPath
