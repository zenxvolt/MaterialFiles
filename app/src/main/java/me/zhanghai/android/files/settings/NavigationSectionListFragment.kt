package me.zhanghai.android.files.settings

import android.graphics.drawable.NinePatchDrawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.h6ah4i.android.widget.advrecyclerview.animator.DraggableItemAnimator
import com.h6ah4i.android.widget.advrecyclerview.draggable.RecyclerViewDragDropManager
import com.h6ah4i.android.widget.advrecyclerview.utils.WrapperAdapterUtils
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.NavigationSectionListFragmentBinding
import me.zhanghai.android.files.navigation.EditBookmarkDirectoryDialogActivity
import me.zhanghai.android.files.navigation.EditBookmarkDirectoryDialogFragment
import me.zhanghai.android.files.navigation.NavigationItemListLiveData
import me.zhanghai.android.files.navigation.NavigationSection
import me.zhanghai.android.files.navigation.NavigationSections
import me.zhanghai.android.files.storage.AddStorageDialogActivity
import me.zhanghai.android.files.ui.ScrollingViewOnApplyWindowInsetsListener
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.dpToDimensionPixelSize
import me.zhanghai.android.files.util.getDrawable
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.startActivitySafe

class NavigationSectionListFragment : Fragment(), NavigationSectionListAdapter.Listener {
    private lateinit var binding: NavigationSectionListFragmentBinding

    private lateinit var adapter: NavigationSectionListAdapter
    private lateinit var dragDropManager: RecyclerViewDragDropManager
    private lateinit var wrappedAdapter: RecyclerView.Adapter<*>

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        NavigationSectionListFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        super.onActivityCreated(savedInstanceState)

        val activity = requireActivity() as AppCompatActivity
        activity.setSupportActionBar(binding.toolbar)
        activity.supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        binding.recyclerView.layoutManager = LinearLayoutManager(
            activity, RecyclerView.VERTICAL, false
        )
        adapter = NavigationSectionListAdapter(this)
        dragDropManager = RecyclerViewDragDropManager().apply {
            setDraggingItemShadowDrawable(
                getDrawable(
                    com.h6ah4i.android.materialshadowninepatch.R.drawable.ms9_composite_shadow_z2
                ) as NinePatchDrawable
            )
        }
        wrappedAdapter = dragDropManager.createWrappedAdapter(adapter)
        binding.recyclerView.adapter = wrappedAdapter
        binding.recyclerView.itemAnimator = DraggableItemAnimator()
        dragDropManager.attachRecyclerView(binding.recyclerView)
        binding.recyclerView.setOnApplyWindowInsetsListener(
            ScrollingViewOnApplyWindowInsetsListener(binding.recyclerView)
        )
        binding.addSectionButton.setOnClickListener { showSectionNameDialog(null) }
        binding.addStorageButton.setOnClickListener {
            startActivitySafe(AddStorageDialogActivity::class.createIntent())
        }

        // The navigation item list is reloaded whenever the storages, storage volumes, bookmark
        // directories or sections change.
        NavigationItemListLiveData.observe(viewLifecycleOwner) { onSectionsChanged() }
    }

    override fun onPause() {
        super.onPause()

        dragDropManager.cancelDrag()
    }

    override fun onDestroyView() {
        super.onDestroyView()

        dragDropManager.release()
        WrapperAdapterUtils.releaseAll(wrappedAdapter)
    }

    private fun onSectionsChanged() {
        val rows = mutableListOf<NavigationSectionListAdapter.Row>()
        for (resolvedSection in NavigationSections.resolve(true)) {
            rows += NavigationSectionListAdapter.Row.Header(resolvedSection.section)
            resolvedSection.entries.mapTo(rows) { NavigationSectionListAdapter.Row.Entry(it) }
        }
        adapter.replace(rows)
    }

    override fun onMoveRow(fromPosition: Int, toPosition: Int) {
        val rows = adapter.list.toMutableList()
        rows.add(toPosition, rows.removeAt(fromPosition))
        val sections = mutableListOf<Pair<NavigationSection, MutableList<String>>>()
        for (row in rows) {
            when (row) {
                is NavigationSectionListAdapter.Row.Header ->
                    sections += row.section to mutableListOf()
                is NavigationSectionListAdapter.Row.Entry -> {
                    // The draggable range keeps entries below the first header.
                    val currentSection = sections.lastOrNull() ?: return
                    if (row.entry.isFixed && !currentSection.first.isDefault) {
                        return
                    }
                    currentSection.second += row.entry.key
                }
            }
        }
        NavigationSections.saveItemOrder(sections)
    }

    override fun onSectionClick(section: NavigationSection) {
        val sections = NavigationSections.sections
        val index = sections.indexOfFirst { it.id == section.id }
        val actions = mutableListOf<Pair<Int, () -> Unit>>()
        actions += R.string.navigation_section_rename to { showSectionNameDialog(section) }
        actions += if (section.isNameVisible) {
            R.string.navigation_section_hide_name to {
                NavigationSections.replaceSection(section.copy(isNameVisible = false))
            }
        } else {
            R.string.navigation_section_show_name to {
                NavigationSections.replaceSection(section.copy(isNameVisible = true))
            }
        }
        if (index > 1) {
            actions += R.string.navigation_section_move_up to {
                NavigationSections.moveSection(section, -1)
            }
        }
        if (index != -1 && index < sections.lastIndex) {
            actions += R.string.navigation_section_move_down to {
                NavigationSections.moveSection(section, 1)
            }
        }
        actions += R.string.remove to { confirmRemoveSection(section) }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(section.name.ifBlank { getString(R.string.navigation_section_unnamed) })
            .setItems(actions.map { getString(it.first) }.toTypedArray<CharSequence>()) { _, which ->
                actions[which].second()
            }
            .show()
    }

    private fun confirmRemoveSection(section: NavigationSection) {
        MaterialAlertDialogBuilder(requireContext())
            .setMessage(
                getString(
                    R.string.navigation_section_remove_message_format,
                    section.name.ifBlank { getString(R.string.navigation_section_unnamed) }
                )
            )
            .setPositiveButton(R.string.remove) { _, _ -> NavigationSections.removeSection(section) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showSectionNameDialog(section: NavigationSection?) {
        val context = requireContext()
        val padding = context.dpToDimensionPixelSize(24f)
        val layout = TextInputLayout(context).apply {
            hint = getString(R.string.navigation_section_name)
        }
        val edit = TextInputEditText(layout.context).apply {
            isSingleLine = true
            if (section != null) {
                setText(section.name)
                setSelection(section.name.length)
            }
        }
        layout.addView(edit)
        val container = FrameLayout(context).apply {
            setPadding(padding, padding / 2, padding, 0)
            addView(layout)
        }
        MaterialAlertDialogBuilder(context)
            .setTitle(
                if (section == null) {
                    R.string.navigation_section_add
                } else {
                    R.string.navigation_section_rename
                }
            )
            .setView(container)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val name = edit.text.toString().trim()
                if (section == null) {
                    NavigationSections.addSection(name, name.isNotEmpty())
                } else {
                    NavigationSections.replaceSection(section.copy(name = name))
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        edit.requestFocus()
    }

    override fun onEntryClick(entry: NavigationSections.Entry) {
        when (entry) {
            is NavigationSections.Entry.StorageEntry ->
                startActivitySafe(entry.storage.createEditIntent())
            is NavigationSections.Entry.BookmarkDirectoryEntry ->
                startActivitySafe(
                    EditBookmarkDirectoryDialogActivity::class.createIntent()
                        .putArgs(EditBookmarkDirectoryDialogFragment.Args(entry.bookmarkDirectory))
                )
            is NavigationSections.Entry.StorageVolumeEntry -> {}
        }
    }

    override fun onEntryLongClick(entry: NavigationSections.Entry) {
        if (entry.isFixed) {
            return
        }
        showMoveToSectionDialog(entry.key)
    }

    private fun showMoveToSectionDialog(key: String) {
        val sections = NavigationSections.sections
        val names = sections.map {
            when {
                it.isDefault -> getString(R.string.navigation_section_default)
                it.name.isBlank() -> getString(R.string.navigation_section_unnamed)
                else -> it.name
            }
        }
        val currentSectionId = NavigationSections.getSectionIdOfItem(key)
        val checkedItem = sections.indexOfFirst { it.id == currentSectionId }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.navigation_section_move_to)
            .setSingleChoiceItems(names.toTypedArray<CharSequence>(), checkedItem) { dialog, which ->
                NavigationSections.moveItemToSection(key, sections[which].id)
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
