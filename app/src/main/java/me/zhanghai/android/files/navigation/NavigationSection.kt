package me.zhanghai.android.files.navigation

import android.os.Parcelable
import kotlinx.parcelize.Parcelize
import java.util.Random

/**
 * A section of the navigation drawer, holding storages and bookmark directories in order.
 *
 * The default section always exists, comes first, can't be removed and has no name. Device
 * storages (the root directory, the internal shared storage and other storage volumes) always stay
 * in it.
 */
@Parcelize
data class NavigationSection(
    val id: Long,
    val name: String,
    val isNameVisible: Boolean,
    val itemKeys: List<String>
) : Parcelable {
    val isDefault: Boolean
        get() = id == DEFAULT_ID

    companion object {
        const val DEFAULT_ID = 0L

        fun newId(): Long {
            val random = Random()
            while (true) {
                val id = random.nextLong()
                if (id != DEFAULT_ID) {
                    return id
                }
            }
        }
    }
}
