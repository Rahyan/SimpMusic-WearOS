package com.maxrave.domain.data.player

import com.maxrave.common.StreamFailureReason

/**
 * Generic player error wrapper
 */
data class PlayerError(
    val errorCode: Int,
    val errorCodeName: String,
    val message: String?,
    val streamFailure: StreamFailureReason? = null,
)
