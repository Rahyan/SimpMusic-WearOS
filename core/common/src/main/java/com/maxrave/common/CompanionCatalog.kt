package com.maxrave.common

import org.json.JSONArray
import org.json.JSONObject

enum class CatalogKind { SONG, ALBUM, ARTIST, PLAYLIST }
enum class CatalogOperation { HOME, LIBRARY, SEARCH, OPEN, PAGE, ALTERNATIVES }
enum class CatalogCommand { PLAY, QUEUE, DOWNLOAD, USE_VERSION }

data class CatalogItem(
    val kind: CatalogKind,
    val id: String,
    val title: String,
    val subtitle: String = "",
    val artwork: String = "",
    val section: String = "",
    val replaces: String = "",
) {
    fun toJson(): JSONObject = JSONObject().put("kind", kind.name).put("id", id)
        .put("title", title.take(512)).put("subtitle", subtitle.take(512))
        .put("artwork", artwork.take(2048)).put("section", section.take(120)).put("replaces", replaces)

    companion object {
        fun validId(kind: CatalogKind, id: String): Boolean =
            if (kind == CatalogKind.SONG) id.matches(Regex("[A-Za-z0-9_-]{11}"))
            else id.matches(Regex("[A-Za-z0-9_-]{2,200}"))

        fun fromJson(json: JSONObject): CatalogItem {
            val kind = CatalogKind.valueOf(json.getString("kind"))
            val id = json.getString("id")
            require(validId(kind, id)) { "Invalid music link or identifier." }
            val title = json.optString("title").take(512)
            return CatalogItem(kind, id, title, json.optString("subtitle").take(512),
                json.optString("artwork").take(2048).takeIf { it.startsWith("https://") }.orEmpty(),
                json.optString("section").take(120), json.optString("replaces").also {
                    require(it.isEmpty() || validId(CatalogKind.SONG, it))
                })
        }
    }
}

data class CatalogPage(
    val title: String,
    val items: List<CatalogItem>,
    val cursor: String = "",
    val nextOffset: Int = -1,
    val source: CatalogItem? = null,
    val notice: String = "",
) {
    fun toJson(): JSONObject = JSONObject().put("title", title.take(512))
        .put("items", JSONArray().also { array -> items.forEach { array.put(it.toJson()) } })
        .put("cursor", cursor).put("nextOffset", nextOffset).put("source", source?.toJson())
        .put("notice", notice.take(512))

    companion object {
        fun fromJson(json: JSONObject): CatalogPage {
            val array = json.getJSONArray("items")
            require(array.length() <= 40) { "Watch returned too many results." }
            val offset = json.optInt("nextOffset", -1)
            val cursor = json.optString("cursor")
            require(offset in -1..256 && cursor.length <= 64 && (offset < 0 || cursor.isNotBlank()))
            return CatalogPage(json.optString("title").take(512),
                (0 until array.length()).map { CatalogItem.fromJson(array.getJSONObject(it)) }, cursor, offset,
                json.optJSONObject("source")?.let(CatalogItem::fromJson), json.optString("notice").take(512))
        }
    }
}

data class CatalogRequest(
    val operation: CatalogOperation,
    val query: String = "",
    val kind: CatalogKind = CatalogKind.SONG,
    val item: CatalogItem? = null,
    val cursor: String = "",
    val offset: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject().put("operation", operation.name).put("query", query)
        .put("kind", kind.name).put("item", item?.toJson()).put("cursor", cursor).put("offset", offset)

    companion object {
        fun fromJson(json: JSONObject): CatalogRequest {
            val operation = CatalogOperation.valueOf(json.getString("operation"))
            val query = json.optString("query").trim()
            require(query.length <= 200 && (operation != CatalogOperation.SEARCH || query.isNotBlank())) { "Enter a search of 1–200 characters." }
            val cursor = json.optString("cursor")
            val offset = json.optInt("offset", 0)
            require(offset in 0..256 && cursor.length <= 64)
            require(operation != CatalogOperation.PAGE || cursor.isNotBlank())
            val item = json.optJSONObject("item")?.let(CatalogItem::fromJson)
            require(operation != CatalogOperation.OPEN || item != null) { "Choose music to open." }
            require(operation != CatalogOperation.ALTERNATIVES || item?.kind == CatalogKind.SONG) { "Choose a track first." }
            return CatalogRequest(operation, query,
                CatalogKind.valueOf(json.optString("kind", CatalogKind.SONG.name)), item, cursor, offset)
        }
    }
}
