/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.navigation

import android.app.Dialog
import android.content.DialogInterface
import android.os.Bundle
import android.view.WindowManager
import androidx.appcompat.app.AppCompatDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Path
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.WriteWith
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.EditBookmarkDirectoryDialogBinding
import me.zhanghai.android.files.filelist.FileListActivity
import me.zhanghai.android.files.filelist.name
import me.zhanghai.android.files.filelist.toUserFriendlyString
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.ParcelableParceler
import me.zhanghai.android.files.util.ParcelableState
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.finish
import me.zhanghai.android.files.util.getState
import me.zhanghai.android.files.util.launchSafe
import me.zhanghai.android.files.util.layoutInflater
import me.zhanghai.android.files.util.putState
import me.zhanghai.android.files.util.setTextWithSelection

/** Edits a bookmark directory, or adds a new one when no bookmark directory is given. */
class EditBookmarkDirectoryDialogFragment : AppCompatDialogFragment() {
    private val openPathLauncher =
        registerForActivityResult(FileListActivity.OpenDirectoryContract(), ::onOpenPathResult)

    private val args by args<Args>()

    private var path: Path? = null

    private var sectionId = NavigationSection.DEFAULT_ID

    private lateinit var binding: EditBookmarkDirectoryDialogBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val bookmarkDirectory = args.bookmarkDirectory
        val state = savedInstanceState?.getState<State>()
        if (state != null) {
            path = state.path
            sectionId = state.sectionId
        } else {
            path = bookmarkDirectory?.path
            if (bookmarkDirectory != null) {
                sectionId = NavigationSections.getSectionIdOfItem(
                    NavigationSections.getBookmarkDirectoryKey(bookmarkDirectory)
                )
            }
            if (path == null) {
                openPathLauncher.launchSafe(null, this)
            }
        }
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val bookmarkDirectory = args.bookmarkDirectory
        return MaterialAlertDialogBuilder(requireContext(), theme)
            .setTitle(
                if (bookmarkDirectory != null) {
                    R.string.navigation_edit_bookmark_directory_title
                } else {
                    R.string.navigation_add_bookmark_directory_title
                }
            )
            .apply {
                binding = EditBookmarkDirectoryDialogBinding.inflate(context.layoutInflater)
                updateNamePlaceholder()
                if (savedInstanceState == null && bookmarkDirectory != null) {
                    binding.nameEdit.setTextWithSelection(bookmarkDirectory.name)
                }
                updatePathText()
                binding.pathText.setOnClickListener { onEditPath() }
                updateSectionText()
                binding.sectionText.setOnClickListener { onEditSection() }
                setView(binding.root)
            }
            .setPositiveButton(android.R.string.ok) { _, _ -> save() }
            .setNegativeButton(android.R.string.cancel) { dialog, _ -> dialog.cancel() }
            .apply {
                if (bookmarkDirectory != null) {
                    setNeutralButton(R.string.remove) { _, _ -> remove() }
                }
            }
            .create()
            .apply {
                window!!.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
            }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putState(State(path, sectionId))
    }

    private fun onEditPath() {
        openPathLauncher.launchSafe(path, this)
    }

    private fun onOpenPathResult(result: Path?) {
        if (result == null) {
            if (path == null) {
                finish()
            }
            return
        }
        path = result
        if (this::binding.isInitialized) {
            updateNamePlaceholder()
            updatePathText()
        }
    }

    private fun updateNamePlaceholder() {
        binding.nameLayout.placeholderText = args.bookmarkDirectory?.defaultName ?: path?.name
    }

    private fun updatePathText() {
        binding.pathText.setText(path?.toUserFriendlyString())
    }

    private fun onEditSection() {
        val sections = NavigationSections.sections
        val names = sections.map {
            when {
                it.isDefault -> getString(R.string.navigation_section_default)
                it.name.isBlank() -> getString(R.string.navigation_section_unnamed)
                else -> it.name
            }
        }
        val checkedItem = sections.indexOfFirst { it.id == sectionId }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.navigation_edit_bookmark_directory_section)
            .setSingleChoiceItems(names.toTypedArray<CharSequence>(), checkedItem) { dialog, which ->
                sectionId = sections[which].id
                updateSectionText()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun updateSectionText() {
        val section = NavigationSections.sections.firstOrNull { it.id == sectionId }
        binding.sectionText.setText(
            when {
                section == null || section.isDefault ->
                    getString(R.string.navigation_section_default)
                section.name.isBlank() -> getString(R.string.navigation_section_unnamed)
                else -> section.name
            }
        )
    }

    private fun save() {
        val path = path
        if (path == null) {
            finish()
            return
        }
        val customName = binding.nameEdit.text.toString()
            .takeIf { it.isNotEmpty() && it != binding.nameLayout.placeholderText }
        val oldBookmarkDirectory = args.bookmarkDirectory
        val bookmarkDirectory = if (oldBookmarkDirectory != null) {
            oldBookmarkDirectory.copy(customName = customName, path = path)
                .also { BookmarkDirectories.replace(it) }
        } else {
            BookmarkDirectory(customName, path).also { BookmarkDirectories.add(it) }
        }
        val key = NavigationSections.getBookmarkDirectoryKey(bookmarkDirectory)
        if (oldBookmarkDirectory == null ||
            NavigationSections.getSectionIdOfItem(key) != sectionId) {
            NavigationSections.moveItemToSection(key, sectionId)
        }
        finish()
    }

    private fun remove() {
        args.bookmarkDirectory?.let { BookmarkDirectories.remove(it) }
        finish()
    }

    override fun onCancel(dialog: DialogInterface) {
        super.onCancel(dialog)

        finish()
    }

    @Parcelize
    class Args(val bookmarkDirectory: BookmarkDirectory? = null) : ParcelableArgs

    @Parcelize
    private class State(
        val path: @WriteWith<ParcelableParceler> Path?,
        val sectionId: Long
    ) : ParcelableState
}
