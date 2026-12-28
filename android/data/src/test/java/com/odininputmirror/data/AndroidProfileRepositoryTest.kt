package com.odininputmirror.data

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.odininputmirror.domain.model.GamepadRole
import com.odininputmirror.domain.model.MappingKey
import com.odininputmirror.domain.profile.Extras
import com.odininputmirror.domain.profile.Layout
import com.odininputmirror.domain.profile.Remaps
import com.odininputmirror.domain.profile.RoleTarget
import com.odininputmirror.domain.profile.SdlMapping
import com.odininputmirror.domain.profile.UserProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The repository over an in-memory SharedPreferences, so what one instance writes is what the next
 * reads: the same thing an app restart does.
 */
class AndroidProfileRepositoryTest {
    private val key = MappingKey("2dc8:3106")
    private val other = MappingKey("057e:2009")
    private val usb = Layout(setOf(0x130, 0x131), setOf(0, 1))
    private val prefs = MemoryPrefs()

    private fun repository() = AndroidProfileRepository(FakeContext(prefs))

    @Test
    fun remapsAndProfilesPersistAcrossAReload() {
        repository().apply {
            saveUser(key, UserProfile(SdlMapping.parseFields(listOf("a:b1", "b:b0")), usb))
            saveRemaps(key, Remaps().with(GamepadRole.X, RoleTarget(GamepadRole.Y)))
        }
        val reloaded = repository()
        assertEquals("a:b1,b:b0", reloaded.users(key).single().mapping.format())
        assertEquals(usb, reloaded.users(key).single().fingerprint)
        assertEquals(RoleTarget(GamepadRole.Y), reloaded.remaps(key).targetOf(GamepadRole.X))
    }

    @Test
    fun extrasPersistOnTheirOwn() {
        val extras = Extras(mapOf(0x2c4 to RoleTarget(GamepadRole.A)))
        repository().apply {
            saveExtras(key, extras)
            // A preset replaces the remaps and nothing else.
            saveRemaps(key, Remaps.swapFaceButtons())
        }
        assertEquals(extras, repository().extras(key))
        assertEquals(Extras(), repository().extras(other))
    }

    @Test
    fun resetToDefaultClearsTheProfileAndTheRemapsButStaysMigrated() {
        // What MirrorViewModel.resetToDefault does, in the same order.
        val repo = repository()
        repo.markMigrated(key, lost = 2)
        repo.saveUser(key, UserProfile(SdlMapping.parseFields(listOf("a:b1")), usb))
        repo.saveRemaps(key, Remaps.swapFaceButtons())

        repo.clearUsers(key)
        repo.saveRemaps(key, Remaps())

        val reloaded = repository()
        assertTrue(reloaded.users(key).isEmpty())
        assertTrue(reloaded.remaps(key).isEmpty)
        assertEquals(0, reloaded.migrationLost(key))
        // Still migrated: otherwise the next push would carry the old editor's mapping over again.
        assertTrue(reloaded.isMigrated(key))
    }

    @Test
    fun aCorruptStoredRecordReadsAsDefaultAndCanBeOverwritten() {
        prefs.values["${KEY_PROFILE_PREFIX}${key.value}"] = "\u0000garbage\tuser\t\t"
        val repo = repository()
        assertTrue(repo.users(key).isEmpty())
        assertTrue(repo.remaps(key).isEmpty)
        repo.saveRemaps(key, Remaps.dpadAsLeftStick())
        assertEquals(Remaps.dpadAsLeftStick(), repository().remaps(key))
    }

    @Test
    fun controllersDoNotShareRecords() {
        val repo = repository()
        repo.saveRemaps(key, Remaps.swapFaceButtons())
        assertTrue(repo.remaps(other).isEmpty)
        assertFalse(repo.isMigrated(other))
        repo.clearUsers(other)
        assertEquals(Remaps.swapFaceButtons(), repo.remaps(key))
    }

    private class FakeContext(private val prefs: SharedPreferences) : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
    }

    private class MemoryPrefs : SharedPreferences {
        val values = mutableMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = values.toMutableMap()
        override fun getString(key: String?, defValue: String?) = values[key] as String? ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?) =
            @Suppress("UNCHECKED_CAST") (values[key] as MutableSet<String>? ?: defValues)
        override fun getInt(key: String?, defValue: Int) = values[key] as Int? ?: defValue
        override fun getLong(key: String?, defValue: Long) = values[key] as Long? ?: defValue
        override fun getFloat(key: String?, defValue: Float) = values[key] as Float? ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean) = values[key] as Boolean? ?: defValue
        override fun contains(key: String?) = key in values
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private var clear = false
            override fun putString(key: String, value: String?) = apply { pending[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { pending[key] = values }
            override fun putInt(key: String, value: Int) = apply { pending[key] = value }
            override fun putLong(key: String, value: Long) = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float) = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
            override fun remove(key: String) = apply { pending[key] = null }
            override fun clear() = apply { clear = true }
            override fun commit(): Boolean {
                if (clear) values.clear()
                pending.forEach { (k, v) -> if (v == null) values.remove(k) else values[k] = v }
                return true
            }
            override fun apply() { commit() }
        }
    }
}
