package me.zhanghai.android.files.settings

import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.h6ah4i.android.widget.advrecyclerview.draggable.DraggableItemAdapter
import com.h6ah4i.android.widget.advrecyclerview.draggable.ItemDraggableRange
import com.h6ah4i.android.widget.advrecyclerview.utils.AbstractDraggableItemViewHolder
import me.zhanghai.android.files.R
import me.zhanghai.android.files.compat.foregroundCompat
import me.zhanghai.android.files.compat.getDescriptionCompat
import me.zhanghai.android.files.compat.getDrawableCompat
import me.zhanghai.android.files.compat.isTransformedTouchPointInViewCompat
import me.zhanghai.android.files.compat.pathCompat
import me.zhanghai.android.files.databinding.NavigationSectionListEntryItemBinding
import me.zhanghai.android.files.databinding.NavigationSectionListHeaderItemBinding
import me.zhanghai.android.files.filelist.toUserFriendlyString
import me.zhanghai.android.files.navigation.NavigationSection
import me.zhanghai.android.files.navigation.NavigationSections
import me.zhanghai.android.files.navigation.getBookmarkDirectoryIconRes
import me.zhanghai.android.files.ui.SimpleAdapter
import me.zhanghai.android.files.util.layoutInflater

class NavigationSectionListAdapter(
    private val listener: Listener
) : SimpleAdapter<NavigationSectionListAdapter.Row, RecyclerView.ViewHolder>(),
    DraggableItemAdapter<RecyclerView.ViewHolder> {
    override val hasStableIds: Boolean
        get() = true

    override fun getItemId(position: Int): Long = getItem(position).id

    override fun getItemViewType(position: Int): Int =
        when (getItem(position)) {
            is Row.Header -> VIEW_TYPE_HEADER
            is Row.Entry -> VIEW_TYPE_ENTRY
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
        when (viewType) {
            VIEW_TYPE_HEADER ->
                HeaderHolder(
                    NavigationSectionListHeaderItemBinding.inflate(
                        parent.context.layoutInflater, parent, false
                    )
                )
            VIEW_TYPE_ENTRY ->
                EntryHolder(
                    NavigationSectionListEntryItemBinding.inflate(
                        parent.context.layoutInflater, parent, false
                    )
                )
            else -> throw AssertionError(viewType)
        }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is Row.Header -> {
                val binding = (holder as HeaderHolder).binding
                val context = binding.root.context
                val section = row.section
                binding.root.isClickable = !section.isDefault
                binding.root.setOnClickListener {
                    if (!section.isDefault) {
                        listener.onSectionClick(section)
                    }
                }
                binding.titleText.text = if (section.isDefault) {
                    context.getString(R.string.navigation_section_default)
                } else {
                    section.name.ifBlank { context.getString(R.string.navigation_section_unnamed) }
                }
                binding.subtitleText.text = when {
                    section.isDefault -> null
                    section.isNameVisible -> null
                    else -> context.getString(R.string.navigation_section_name_hidden)
                }
            }
            is Row.Entry -> {
                val binding = (holder as EntryHolder).binding
                val context = binding.root.context
                val entry = row.entry
                // Need to remove the ripple before it's drawn onto the bitmap for dragging.
                binding.root.foregroundCompat!!.mutate()
                    .setVisible(!holder.dragState.isActive, false)
                binding.root.setOnClickListener { listener.onEntryClick(entry) }
                binding.root.setOnLongClickListener {
                    listener.onEntryLongClick(entry)
                    true
                }
                val iconRes: Int
                val title: String
                val subtitle: String?
                when (entry) {
                    is NavigationSections.Entry.StorageEntry -> {
                        val storage = entry.storage
                        iconRes = storage.iconRes
                        title = storage.getName(context)
                        subtitle = if (storage.isVisible) {
                            storage.description
                        } else {
                            context.getString(
                                R.string.navigation_section_entry_hidden_format,
                                storage.description
                            )
                        }
                    }
                    is NavigationSections.Entry.StorageVolumeEntry -> {
                        iconRes = R.drawable.sd_card_icon_white_24dp
                        title = entry.storageVolume.getDescriptionCompat(context)
                        subtitle = entry.storageVolume.pathCompat
                    }
                    is NavigationSections.Entry.BookmarkDirectoryEntry -> {
                        val bookmarkDirectory = entry.bookmarkDirectory
                        iconRes = getBookmarkDirectoryIconRes(bookmarkDirectory.path)
                        title = bookmarkDirectory.name
                        subtitle = bookmarkDirectory.path.toUserFriendlyString()
                    }
                }
                binding.iconImage.setImageDrawable(context.getDrawableCompat(iconRes))
                binding.titleText.text = title
                binding.subtitleText.text = subtitle
            }
        }
    }

    override fun onCheckCanStartDrag(
        holder: RecyclerView.ViewHolder,
        position: Int,
        x: Int,
        y: Int
    ): Boolean {
        if (holder !is EntryHolder) {
            return false
        }
        return (holder.binding.root as ViewGroup).isTransformedTouchPointInViewCompat(
            x.toFloat(), y.toFloat(), holder.binding.dragHandleView, null
        )
    }

    override fun onGetItemDraggableRange(
        holder: RecyclerView.ViewHolder,
        position: Int
    ): ItemDraggableRange {
        // Nothing can go above the header of the default section, and device storages can't
        // leave the default section.
        val row = getItem(position)
        val end = if (row is Row.Entry && row.entry.isFixed) {
            val firstOtherHeaderIndex = list.indexOfFirst { it is Row.Header && !it.section.isDefault }
            if (firstOtherHeaderIndex != -1) firstOtherHeaderIndex - 1 else itemCount - 1
        } else {
            itemCount - 1
        }
        return ItemDraggableRange(1, end)
    }

    override fun onCheckCanDrop(draggingPosition: Int, dropPosition: Int): Boolean = true

    override fun onItemDragStarted(position: Int) {
        notifyDataSetChanged()
    }

    override fun onItemDragFinished(fromPosition: Int, toPosition: Int, result: Boolean) {
        notifyDataSetChanged()
    }

    override fun onMoveItem(fromPosition: Int, toPosition: Int) {
        if (fromPosition == toPosition) {
            return
        }
        listener.onMoveRow(fromPosition, toPosition)
    }

    sealed class Row {
        abstract val id: Long

        class Header(val section: NavigationSection) : Row() {
            override val id: Long
                get() = section.id.inv()
        }

        class Entry(val entry: NavigationSections.Entry) : Row() {
            override val id: Long
                get() = entry.key.fold(1125899906842597L) { hash, char -> 31 * hash + char.code }
        }
    }

    class HeaderHolder(
        val binding: NavigationSectionListHeaderItemBinding
    ) : AbstractDraggableItemViewHolder(binding.root)

    class EntryHolder(
        val binding: NavigationSectionListEntryItemBinding
    ) : AbstractDraggableItemViewHolder(binding.root)

    interface Listener {
        fun onSectionClick(section: NavigationSection)
        fun onEntryClick(entry: NavigationSections.Entry)
        fun onEntryLongClick(entry: NavigationSections.Entry)
        fun onMoveRow(fromPosition: Int, toPosition: Int)
    }

    companion object {
        private const val VIEW_TYPE_HEADER = 0
        private const val VIEW_TYPE_ENTRY = 1
    }
}
