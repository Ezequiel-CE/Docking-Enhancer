package com.odininputmirror.data

import android.content.Context
import com.odininputmirror.domain.model.MappingKey
import com.odininputmirror.domain.profile.Remaps
import com.odininputmirror.domain.profile.UserProfile
import com.odininputmirror.domain.repository.ProfileRepository

internal class AndroidProfileRepository(context: Context) : ProfileRepository {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // Every write is read-modify-write of one record, so concurrent writers (supervisor migrating,
    // the wizard saving) are serialised here rather than trusted to take turns.
    private val lock = Any()

    override fun users(key: MappingKey): List<UserProfile> = read(key).users

    override fun saveUser(key: MappingKey, profile: UserProfile) = update(key) { it.withUser(profile) }

    override fun clearUsers(key: MappingKey) = update(key) { it.withoutUsers() }

    override fun remaps(key: MappingKey): Remaps = read(key).remaps

    override fun saveRemaps(key: MappingKey, remaps: Remaps) = update(key) { it.withRemaps(remaps) }

    // A record exists once anything was written, and migration writes one even when nothing moved.
    override fun isMigrated(key: MappingKey): Boolean = prefs.contains(keyOf(key))

    override fun markMigrated(key: MappingKey, lost: Int) = update(key) { it.copy(lost = lost) }

    override fun migrationLost(key: MappingKey): Int = read(key).lost

    override fun savedProfiles(key: MappingKey): List<String> = read(key).saved.map { it.name }

    override fun activeProfile(key: MappingKey): String? = read(key).active

    override fun saveProfileAs(key: MappingKey, name: String) = update(key) { it.saveAs(name) }

    override fun useProfile(key: MappingKey, name: String?) = update(key) { it.use(name) }

    override fun deleteProfile(key: MappingKey, name: String) = update(key) { it.delete(name) }

    private fun read(key: MappingKey): ProfileRecord = ProfileCodec.decode(prefs.getString(keyOf(key), null))

    private fun update(key: MappingKey, change: (ProfileRecord) -> ProfileRecord) {
        synchronized(lock) {
            prefs.edit().putString(keyOf(key), ProfileCodec.encode(change(read(key)))).commit()
        }
    }

    private fun keyOf(key: MappingKey) = "$KEY_PROFILE_PREFIX${key.value}"
}
