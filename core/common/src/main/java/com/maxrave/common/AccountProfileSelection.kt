package com.maxrave.common

data class AccountProfileKey(val identifier: String, val pageId: String?)

private const val PROFILE_KEY_MARKER = "#youtube-profile="
fun profileIdentifier(storageKey: String): String = storageKey.substringBefore(PROFILE_KEY_MARKER)
fun profileStorageKey(identifier: String, pageId: String?): String =
    if (pageId.isNullOrBlank()) profileIdentifier(identifier) else "${profileIdentifier(identifier)}$PROFILE_KEY_MARKER$pageId"
private fun AccountProfileKey.normalized() = AccountProfileKey(profileIdentifier(identifier), pageId?.takeIf { it.isNotBlank() })
fun sameAccountProfile(left: AccountProfileKey, right: AccountProfileKey): Boolean = left.normalized() == right.normalized()

/** A Google login can contain several YouTube profiles. Server ordering is not a user's choice. */
fun selectAccountProfile(profiles: List<AccountProfileKey>, previous: AccountProfileKey?): Int? {
    previous?.let { selected -> profiles.indexOfFirst { sameAccountProfile(it, selected) }.takeIf { it >= 0 }?.let { return it } }
    return 0.takeIf { profiles.size == 1 }
}

const val KEY_WEAR_PROFILE_SELECTION_REQUIRED = "wear_profile_selection_required"
