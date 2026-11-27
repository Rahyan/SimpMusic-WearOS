package com.maxrave.simpmusic.wear.wearable

import com.maxrave.common.CatalogItem
import com.maxrave.common.CatalogPage
import java.util.UUID

/** Volatile cursors are scoped to one sending phone and a short monotonic lifetime. */
internal class CatalogSnapshots(private val now: () -> Long) {
    private data class Snapshot(val node: String, val created: Long, val title: String,
        val items: List<CatalogItem>, val source: CatalogItem?, val notice: String)
    private val snapshots = LinkedHashMap<String, Snapshot>()
    private var revision = 0L
    private var session: String? = null

    @Synchronized fun revision(): Long = revision

    @Synchronized fun clear() {
        snapshots.clear()
        session = null
        revision++
    }

    /** Bind a read only if no session invalidation occurred while identity was loading. */
    @Synchronized fun useSession(identity: String, readRevision: Long): Long {
        requireCurrent(readRevision)
        if (session != null && session != identity) clear()
        session = identity
        return revision
    }

    @Synchronized fun store(node: String, title: String, items: List<CatalogItem>, source: CatalogItem?, notice: String,
        readRevision: Long = revision): CatalogPage {
        requireCurrent(readRevision)
        snapshots.entries.removeAll { now() - it.value.created !in 0L until 300_000L }
        while (snapshots.size >= 6) snapshots.remove(snapshots.keys.first())
        val cursor = UUID.randomUUID().toString()
        snapshots[cursor] = Snapshot(node, now(), title.take(512), items.take(256).map { CatalogItem.fromJson(it.toJson()) },
            source?.let { CatalogItem.fromJson(it.toJson()) },
            if (items.size > 256) "Showing the first 256 items. Search to narrow the results." else notice.take(512))
        return page(node, cursor, 0, readRevision)
    }

    @Synchronized fun page(node: String, cursor: String, offset: Int, readRevision: Long = revision): CatalogPage {
        requireCurrent(readRevision)
        val snapshot = snapshots[cursor]
        require(snapshot != null && snapshot.node == node && now() - snapshot.created in 0L until 300_000L) {
            "These results expired. Refresh to continue browsing."
        }
        require(offset in 0..snapshot.items.size) { "Invalid results page." }
        var end = minOf(offset + 40, snapshot.items.size)
        fun result() = CatalogPage(snapshot.title, snapshot.items.subList(offset, end), cursor,
            if (end < snapshot.items.size) end else -1, snapshot.source, snapshot.notice)
        while (result().toJson().toString().toByteArray(Charsets.UTF_8).size > 80_000 && end > offset + 1) end--
        return result()
    }

    private fun requireCurrent(readRevision: Long) {
        require(readRevision == revision) { "Your music session changed. Refresh these results." }
    }
}
