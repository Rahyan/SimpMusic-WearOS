package com.maxrave.simpmusic.wear.offline

/** Keep an open download list usable when another screen removes its last page. */
internal fun downloadPageOffset(requested: Int, count: Int, pageSize: Int = 20): Int {
    require(requested >= 0 && count >= 0 && pageSize > 0)
    return when {
        count == 0 -> 0
        requested < count -> requested
        else -> ((count - 1) / pageSize) * pageSize
    }
}
