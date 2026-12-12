package me.zhanghai.android.files.provider.linux

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import me.zhanghai.android.files.provider.common.ByteString
import me.zhanghai.android.files.provider.common.toByteString
import me.zhanghai.android.files.provider.linux.syscall.Syscall
import me.zhanghai.android.files.provider.linux.syscall.SyscallException
import java.io.FileDescriptor

/**
 * Gives items newly created by the root process the owner of the directory they are created in,
 * so that files written into a directory owned by a regular user (e.g. the home directory of a
 * Linux container) stay usable by that user instead of becoming owned by root.
 *
 * Only items that are known to have just been created by us are touched, and every change is
 * checked again right before it is made, so that existing files, hard links and files owned by
 * anyone other than root are never changed.
 */
internal object LinuxCreatedFileOwner {
    private const val MODE_FILE = 0b110_100_100 // rw-r--r--
    private const val MODE_DIRECTORY = 0b111_101_101 // rwxr-xr-x
    private const val MODE_PERMISSION_MASK = 0b111_111_111_111 // 07777

    // Android shared storage reports fake ownership and permissions (e.g. rwxrwx--- owned by root),
    // which are meaningless anywhere else.
    private val ANDROID_STORAGE_PREFIXES = listOf(
        "/storage/", "/sdcard/", "/mnt/user/", "/mnt/runtime/", "/mnt/pass_through/",
        "/mnt/media_rw/", "/data/media/"
    ).map { it.toByteString() }

    private val isRoot: Boolean by lazy {
        try {
            Os.getuid() == 0
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    class Owner internal constructor(val uid: Int, val gid: Int)

    /**
     * Returns the owner that an item about to be created at [path] should get, or `null` if
     * nothing should be changed: when we aren't root, or the parent directory is owned by root.
     */
    fun getOwnerForNewItem(path: ByteString): Owner? {
        if (!isRoot) {
            return null
        }
        val slashIndex = path.lastIndexOf('/'.code.toByte())
        if (slashIndex <= 0) {
            // Relative paths and items directly under / are left alone.
            return null
        }
        val parent = path.substring(0, slashIndex)
        val parentStat = try {
            Syscall.stat(parent)
        } catch (e: SyscallException) {
            e.printStackTrace()
            return null
        }
        if (!OsConstants.S_ISDIR(parentStat.st_mode)) {
            return null
        }
        if (parentStat.st_uid == 0 || parentStat.st_uid < 0 || parentStat.st_gid < 0) {
            return null
        }
        return Owner(parentStat.st_uid, parentStat.st_gid)
    }

    fun isAndroidStoragePath(path: ByteString): Boolean =
        ANDROID_STORAGE_PREFIXES.any { path.startsWith(it) }

    /** The mode to use for an item copied out of Android shared storage. */
    fun getNormalizedMode(mode: Int): Int =
        if (OsConstants.S_ISDIR(mode)) MODE_DIRECTORY else MODE_FILE

    /**
     * Applies [owner], and [mode] if not `null`, to the file or directory we just created and
     * opened as [fd]. Works on the open file itself, so it cannot be redirected to another file
     * by swapping paths, and skips anything that doesn't look like a freshly created item: not
     * owned by root, a regular file with more than one hard link, or anything else than a regular
     * file or a directory.
     *
     * @return whether the owner was applied.
     */
    fun applyToFileDescriptor(
        fd: FileDescriptor,
        owner: Owner,
        mode: Int?,
        path: ByteString
    ): Boolean {
        try {
            val stat = Os.fstat(fd)
            if (stat.st_uid != 0) {
                return false
            }
            when {
                OsConstants.S_ISREG(stat.st_mode) -> if (stat.st_nlink != 1L) return false
                OsConstants.S_ISDIR(stat.st_mode) -> {}
                else -> return false
            }
            // Ownership is changed before permissions because chown clears setuid bits.
            Os.fchown(fd, owner.uid, owner.gid)
            if (mode != null) {
                Os.fchmod(fd, mode and MODE_PERMISSION_MASK)
            }
            return true
        } catch (e: ErrnoException) {
            // Not fatal, the item is still usable by root.
            Exception("Failed to change owner of $path", e).printStackTrace()
            return false
        }
    }

    /**
     * Same as [applyToFileDescriptor] for an item we just created at [path]. Symbolic links are
     * never followed and are left alone, as they can't be opened safely.
     */
    fun applyToPath(path: ByteString, owner: Owner, mode: Int?): Boolean {
        val fd = try {
            Syscall.open(
                path, OsConstants.O_RDONLY or OsConstants.O_NOFOLLOW or OsConstants.O_NONBLOCK, 0
            )
        } catch (e: SyscallException) {
            // ELOOP for symbolic links, which we leave alone.
            if (e.errno != OsConstants.ELOOP) {
                e.printStackTrace()
            }
            return false
        }
        try {
            return applyToFileDescriptor(fd, owner, mode, path)
        } finally {
            try {
                Syscall.close(fd)
            } catch (e: SyscallException) {
                e.printStackTrace()
            }
        }
    }
}
