package me.zhanghai.android.files.navigation

import android.os.Environment
import android.os.storage.StorageVolume
import java8.nio.file.Paths
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.compat.isPrimaryCompat
import me.zhanghai.android.files.compat.pathCompat
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.storage.DeviceStorage
import me.zhanghai.android.files.storage.Storage
import me.zhanghai.android.files.storage.StorageVolumeListLiveData
import me.zhanghai.android.files.util.isMounted
import me.zhanghai.android.files.util.supportsExternalStorageManager
import me.zhanghai.android.files.util.valueCompat

object NavigationSections {
    sealed class Entry {
        abstract val key: String

        /** Whether this entry always stays in the default section. */
        abstract val isFixed: Boolean

        class StorageEntry(val storage: Storage) : Entry() {
            override val key: String
                get() = getStorageKey(storage)

            override val isFixed: Boolean
                get() = storage is DeviceStorage
        }

        class StorageVolumeEntry(val storageVolume: StorageVolume) : Entry() {
            override val key: String
                get() = getStorageVolumeKey(storageVolume)

            override val isFixed: Boolean
                get() = true
        }

        class BookmarkDirectoryEntry(val bookmarkDirectory: BookmarkDirectory) : Entry() {
            override val key: String
                get() = getBookmarkDirectoryKey(bookmarkDirectory)

            override val isFixed: Boolean
                get() = false
        }
    }

    class ResolvedSection(val section: NavigationSection, val entries: List<Entry>)

    fun getStorageKey(storage: Storage): String = "storage:${storage.id}"

    fun getStorageVolumeKey(storageVolume: StorageVolume): String =
        "volume:${storageVolume.pathCompat}"

    fun getBookmarkDirectoryKey(bookmarkDirectory: BookmarkDirectory): String =
        "bookmark:${bookmarkDirectory.id}"

    /** The sections as stored, with the default section first. */
    val sections: List<NavigationSection>
        get() {
            val sections = Settings.NAVIGATION_SECTIONS.valueCompat ?: return migrate()
            val defaultSection = sections.firstOrNull { it.isDefault }
                ?: NavigationSection(NavigationSection.DEFAULT_ID, "", false, emptyList())
            return listOf(defaultSection) + sections.filter { !it.isDefault }
        }

    /**
     * Resolves the stored sections against the items that currently exist. Items that aren't in
     * any section go to the default section, as do device storages found in another section.
     *
     * @param includeInvisible whether to include storages that are hidden from the drawer.
     */
    fun resolve(includeInvisible: Boolean): List<ResolvedSection> {
        val entries = LinkedHashMap<String, Entry>()
        for (storage in Settings.STORAGES.valueCompat) {
            if (!includeInvisible && !storage.isVisible) {
                continue
            }
            Entry.StorageEntry(storage).let { entries[it.key] = it }
        }
        if (Environment::class.supportsExternalStorageManager()) {
            // Starting with R, we can get read/write access to non-primary storage volumes with
            // MANAGE_EXTERNAL_STORAGE. However before R, we only have read-only access to them
            // and need to use the Storage Access Framework instead, so hide them in this case
            // to avoid confusion.
            for (storageVolume in StorageVolumeListLiveData.valueCompat) {
                if (storageVolume.isPrimaryCompat || !storageVolume.isMounted) {
                    continue
                }
                Entry.StorageVolumeEntry(storageVolume).let { entries[it.key] = it }
            }
        }
        for (bookmarkDirectory in Settings.BOOKMARK_DIRECTORIES.valueCompat) {
            Entry.BookmarkDirectoryEntry(bookmarkDirectory).let { entries[it.key] = it }
        }
        val usedKeys = mutableSetOf<String>()
        val sectionEntriesList = sections.map { section ->
            section.itemKeys.mapNotNullTo(mutableListOf()) { key ->
                entries[key]?.takeIf { (section.isDefault || !it.isFixed) && usedKeys.add(key) }
            }
        }
        val defaultEntries = sectionEntriesList.first()
        // Device storages that aren't placed yet go right after the last placed one, so that new
        // storage volumes appear next to the other device storages.
        var fixedInsertionIndex = defaultEntries.indexOfLast { it.isFixed } + 1
        for (entry in entries.values) {
            if (entry.key in usedKeys) {
                continue
            }
            if (entry.isFixed) {
                defaultEntries.add(fixedInsertionIndex, entry)
                ++fixedInsertionIndex
            } else {
                defaultEntries += entry
            }
        }
        return sections.zip(sectionEntriesList) { section, sectionEntries ->
            ResolvedSection(section, sectionEntries)
        }
    }

    private fun migrate(): List<NavigationSection> {
        val defaultSection = NavigationSection(
            NavigationSection.DEFAULT_ID, "", false,
            Settings.STORAGES.valueCompat.map { getStorageKey(it) }
        )
        val bookmarkDirectories = Settings.BOOKMARK_DIRECTORIES.valueCompat
        // Standard directories become ordinary bookmark directories.
        val standardBookmarkDirectories = StandardDirectoriesLiveData.valueCompat
            .filter { it.isEnabled }
            .map {
                BookmarkDirectory(
                    it.getTitle(application),
                    Paths.get(getExternalStorageDirectory(it.relativePath))
                )
            }
        val sections = mutableListOf(defaultSection)
        if (standardBookmarkDirectories.isNotEmpty()) {
            sections += NavigationSection(
                NavigationSection.newId(), application.getString(R.string.navigation_section_folders),
                false, standardBookmarkDirectories.map { getBookmarkDirectoryKey(it) }
            )
        }
        if (bookmarkDirectories.isNotEmpty()) {
            sections += NavigationSection(
                NavigationSection.newId(),
                application.getString(R.string.navigation_section_bookmarks), false,
                bookmarkDirectories.map { getBookmarkDirectoryKey(it) }
            )
        }
        // Save sections first, so that saving the bookmark directories doesn't migrate again.
        Settings.NAVIGATION_SECTIONS.putValue(sections)
        if (standardBookmarkDirectories.isNotEmpty()) {
            Settings.BOOKMARK_DIRECTORIES.putValue(
                bookmarkDirectories + standardBookmarkDirectories
            )
        }
        return sections
    }

    private fun save(sections: List<NavigationSection>) {
        Settings.NAVIGATION_SECTIONS.putValue(sections)
    }

    fun addSection(name: String, isNameVisible: Boolean) {
        save(sections + NavigationSection(NavigationSection.newId(), name, isNameVisible, emptyList()))
    }

    fun replaceSection(section: NavigationSection) {
        save(sections.map { if (it.id == section.id) section else it })
    }

    /** Removes a section. Its items go to the default section. */
    fun removeSection(section: NavigationSection) {
        if (section.isDefault) {
            return
        }
        save(sections.filter { it.id != section.id })
    }

    /** Moves a section other than the default one up or down among the other sections. */
    fun moveSection(section: NavigationSection, offset: Int) {
        if (section.isDefault) {
            return
        }
        val sections = sections.toMutableList()
        val fromIndex = sections.indexOfFirst { it.id == section.id }
        if (fromIndex == -1) {
            return
        }
        val toIndex = (fromIndex + offset).coerceIn(1, sections.lastIndex)
        if (toIndex == fromIndex) {
            return
        }
        sections.add(toIndex, sections.removeAt(fromIndex))
        save(sections)
    }

    fun getSectionIdOfItem(key: String): Long =
        resolve(true).firstOrNull { resolvedSection -> resolvedSection.entries.any { it.key == key } }
            ?.section?.id ?: NavigationSection.DEFAULT_ID

    /** Moves an item to the end of a section. */
    fun moveItemToSection(key: String, sectionId: Long) {
        val sections = sections
        if (sections.none { it.id == sectionId }) {
            return
        }
        save(
            sections.map { section ->
                val itemKeys = section.itemKeys.filter { it != key }
                    .let { if (section.id == sectionId) it + key else it }
                section.copy(itemKeys = itemKeys)
            }
        )
    }

    /**
     * Saves a new order of the items as shown in [resolvedSections], keeping the items that
     * aren't shown (e.g. storage volumes that aren't mounted) where they were.
     */
    fun saveItemOrder(resolvedSections: List<Pair<NavigationSection, List<String>>>) {
        val shownKeys = resolvedSections.flatMapTo(mutableSetOf()) { it.second }
        val oldSections = sections.associateBy { it.id }
        save(
            resolvedSections.map { (section, keys) ->
                val oldKeys = oldSections[section.id]?.itemKeys ?: emptyList()
                section.copy(itemKeys = keys + oldKeys.filter { it !in shownKeys })
            }
        )
    }

    fun removeItem(key: String) {
        val sections = Settings.NAVIGATION_SECTIONS.valueCompat ?: return
        if (sections.none { key in it.itemKeys }) {
            return
        }
        save(sections.map { section -> section.copy(itemKeys = section.itemKeys.filter { it != key }) })
    }
}
