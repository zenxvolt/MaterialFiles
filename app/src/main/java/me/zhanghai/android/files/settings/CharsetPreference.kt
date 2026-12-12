/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import android.content.Context
import android.util.AttributeSet
import androidx.annotation.AttrRes
import androidx.annotation.StyleRes
import androidx.preference.ListPreference
import java.nio.charset.Charset

class CharsetPreference : ListPreference {
    constructor(context: Context) : super(context)

    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)

    constructor(context: Context, attrs: AttributeSet?, @AttrRes defStyleAttr: Int) : super(
        context, attrs, defStyleAttr
    )

    constructor(
        context: Context,
        attrs: AttributeSet?,
        @AttrRes defStyleAttr: Int,
        @StyleRes defStyleRes: Int
    ) : super(context, attrs, defStyleAttr, defStyleRes)

    init {
        // Listing all charsets is slow and made opening settings lag, so only the selected one is
        // looked up for the summary, and the full list is loaded when the dialog needs it.
        summaryProvider = SummaryProvider<CharsetPreference> { preference ->
            val value = preference.value ?: return@SummaryProvider null
            try {
                Charset.forName(value).displayName()
            } catch (e: IllegalArgumentException) {
                value
            }
        }
    }

    override fun getEntries(): Array<CharSequence> {
        ensureEntries()
        return super.getEntries()
    }

    override fun getEntryValues(): Array<CharSequence> {
        ensureEntries()
        return super.getEntryValues()
    }

    override fun findIndexOfValue(value: String?): Int {
        ensureEntries()
        return super.findIndexOfValue(value)
    }

    private fun ensureEntries() {
        if (super.getEntryValues() != null) {
            return
        }
        val (charsetNames, charsetDisplayNames) = charsets
        entries = charsetDisplayNames
        entryValues = charsetNames
    }

    companion object {
        private val charsets: Pair<Array<CharSequence>, Array<CharSequence>> by lazy {
            val charsets = Charset.availableCharsets()
            charsets.keys.toTypedArray<CharSequence>() to
                charsets.values.map { it.displayName() }.toTypedArray<CharSequence>()
        }
    }
}
