package com.odininputmirror.domain.repository

import com.odininputmirror.domain.model.MappingKey
import com.odininputmirror.domain.profile.Remaps
import com.odininputmirror.domain.profile.UserProfile

/**
 * What the user made for each controller: their profiles, at most one per layout (the same pad over
 * USB and Bluetooth can show two), and their remaps. Nothing derived is stored here.
 */
interface ProfileRepository {
    fun users(key: MappingKey): List<UserProfile>

    /** Save [profile], replacing any profile of this controller for the same layout. */
    fun saveUser(key: MappingKey, profile: UserProfile)

    /** Forget every user profile of this controller; the database or the firmware takes over. */
    fun clearUsers(key: MappingKey)

    fun remaps(key: MappingKey): Remaps

    fun saveRemaps(key: MappingKey, remaps: Remaps)

    /** True once this controller's old-editor mapping, if any, has been carried over. */
    fun isMigrated(key: MappingKey): Boolean

    /** Record that migration ran, and how many old bindings it could not carry over. */
    fun markMigrated(key: MappingKey, lost: Int)

    /** Old bindings migration could not carry over; zero again once the user maps or remaps. */
    fun migrationLost(key: MappingKey): Int

    /** The names of the profiles the user saved for this controller, in the order they were made. */
    fun savedProfiles(key: MappingKey): List<String> = emptyList()

    /** The saved profile in force, or null for Default (the controller as the console detects it). */
    fun activeProfile(key: MappingKey): String? = null

    /** Keep what is in force as a profile called [name] and make it the active one. */
    fun saveProfileAs(key: MappingKey, name: String) = Unit

    /** Put a saved profile in force; null goes back to Default. Saved profiles are kept either way. */
    fun useProfile(key: MappingKey, name: String?) = Unit

    fun deleteProfile(key: MappingKey, name: String) = Unit
}
