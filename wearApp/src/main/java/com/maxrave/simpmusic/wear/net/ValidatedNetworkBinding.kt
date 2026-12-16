package com.maxrave.simpmusic.wear.net

/** Serializes network callbacks and remembers only bindings Android actually accepted. */
internal class ValidatedNetworkBinding<N>(
    private val find: (Set<N>) -> N?,
    private val apply: (N?) -> Boolean,
) {
    private var active = false
    private var bound: N? = null
    private val lostNetworks = LinkedHashSet<N>()

    @Synchronized fun start() {
        if (active) return
        active = true
        lostNetworks.clear()
        refresh()
    }

    @Synchronized fun refresh(lost: N? = null) {
        if (!active) return
        if (lost != null) {
            lostNetworks += lost
            if (lostNetworks.size > 16) lostNetworks.iterator().run { next(); remove() }
        }
        val next = find(lostNetworks)
        if (next == bound) return
        if (apply(next)) bound = next
    }

    @Synchronized fun available(network: N) {
        if (!active) return
        lostNetworks.remove(network)
        refresh()
    }

    @Synchronized fun stop() {
        active = false
        // Retry a failed release if stop is called again; never record a false success.
        if (bound != null && apply(null)) bound = null
    }
}
