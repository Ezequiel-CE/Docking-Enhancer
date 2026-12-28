package com.odininputmirror.data

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidMirrorSettingsRepositoryTest {
    private val prefs = FakePreferences()
    private val repository = AndroidMirrorSettingsRepository(prefs)

    @Test
    fun `pop-up messages are on until turned off`() {
        assertTrue(repository.getSettings().popupMessages)

        repository.setPopupMessagesEnabled(false)

        assertFalse(repository.getSettings().popupMessages)
    }

    @Test
    fun `pop-up messages are none of the daemon's business`() {
        repository.setPopupMessagesEnabled(false)

        assertEquals(0L, repository.getSettings().configGeneration)
    }
}

/** A preferences file in memory. Edits land at once, as `apply` promises to whoever reads next. */
internal class FakePreferences(private val values: MutableMap<String, Any> = mutableMapOf()) : SharedPreferences {
    @Suppress("UNCHECKED_CAST")
    private fun <T> read(key: String, default: T): T = (values[key] ?: default) as T

    override fun getAll(): Map<String, *> = values.toMap()
    override fun getString(key: String, default: String?): String? = read(key, default)
    override fun getStringSet(key: String, default: Set<String>?): Set<String>? = read(key, default)
    override fun getInt(key: String, default: Int): Int = read(key, default)
    override fun getLong(key: String, default: Long): Long = read(key, default)
    override fun getFloat(key: String, default: Float): Float = read(key, default)
    override fun getBoolean(key: String, default: Boolean): Boolean = read(key, default)
    override fun contains(key: String) = key in values
    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val changes = mutableListOf<() -> Unit>()

        private fun put(key: String, value: Any?) = apply {
            changes += { if (value == null) values.remove(key) else values[key] = value }
        }

        override fun putString(key: String, value: String?) = put(key, value)
        override fun putStringSet(key: String, value: Set<String>?) = put(key, value)
        override fun putInt(key: String, value: Int) = put(key, value)
        override fun putLong(key: String, value: Long) = put(key, value)
        override fun putFloat(key: String, value: Float) = put(key, value)
        override fun putBoolean(key: String, value: Boolean) = put(key, value)
        override fun remove(key: String) = put(key, null)
        override fun clear() = apply { changes += { values.clear() } }
        override fun commit() = true.also { apply() }
        override fun apply() = changes.forEach { it() }
    }
}
