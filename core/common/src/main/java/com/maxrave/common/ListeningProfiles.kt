package com.maxrave.common

import kotlinx.coroutines.flow.Flow

/** Read-only projection. The player must never need credentials to separate listening history. */
fun interface ListeningProfiles {
    fun selected(): Flow<List<AccountProfileKey>>
}
