package com.maxrave.media3.service

/** Applications with an optional player initialise its dependencies before the system binds a session. */
interface MediaServiceBootstrap {
    fun initializePlayback()
}
