package com.hubowey.tibetandict.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** One downloadable dictionary described by dictionaries/catalog.json. */
data class CatalogItem(
    val id: String,
    val name: String,
    val nameEn: String,
    val file: String,
    val format: String,
    val size: Long,
    val sha256: String,
    val entries: Int
) {
    fun url(base: String): String = base + file

    /** Dictionary titles in the catalog carry a localized and an English name. */
    fun displayName(localeTag: String): String =
        if (localeTag.startsWith("zh") || nameEn.isBlank()) name else nameEn
}

data class DictionaryCatalogData(
    val version: Int,
    val baseUrl: String,
    val items: List<CatalogItem>
)

/**
 * Fetches the small static catalog shipped in the repository itself. A single
 * JSON file is used instead of walking the repository through the GitHub
 * Contents API, which is rate-limited for unauthenticated callers. The bundled
 * fallback keeps the download screen usable when the raw host is unreachable.
 */
object DictionaryCatalog {

    private const val CATALOG_URL =
        "https://raw.githubusercontent.com/hubowey/tibetan-dict/master/dictionaries/catalog.json"
    private const val FALLBACK_BASE =
        "https://raw.githubusercontent.com/hubowey/tibetan-dict/master/dictionaries/"
    private const val FALLBACK_SHA =
        "d1eef325f73d87570d13be15381d4db57465a37abe857c2d4cefb896772462ef"

    suspend fun load(): DictionaryCatalogData = withContext(Dispatchers.IO) {
        try {
            fetchCatalog()
        } catch (_: Throwable) {
            fallback()
        }
    }

    private fun fetchCatalog(): DictionaryCatalogData {
        val conn = (URL(CATALOG_URL).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8_000
            readTimeout = 8_000
            instanceFollowRedirects = true
        }
        try {
            if (conn.responseCode !in 200..299) error("catalog HTTP ${conn.responseCode}")
            val text = conn.inputStream.bufferedReader().use { it.readText() }
            return parse(JSONObject(text))
        } finally {
            conn.disconnect()
        }
    }

    private fun parse(json: JSONObject): DictionaryCatalogData {
        val base = json.optString("base_url", FALLBACK_BASE)
        val arr: JSONArray = json.getJSONArray("dictionaries")
        val items = ArrayList<CatalogItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id")
            val file = o.optString("file")
            if (id.isBlank() || file.isBlank()) continue
            items.add(
                CatalogItem(
                    id = id,
                    name = o.optString("name", id),
                    nameEn = o.optString("name_en", id),
                    file = file,
                    format = o.optString("format", "mdx"),
                    size = o.optLong("size", 0L),
                    sha256 = o.optString("sha256", ""),
                    entries = o.optInt("entries", 0)
                )
            )
        }
        if (items.isEmpty()) error("empty catalog")
        return DictionaryCatalogData(json.optInt("version", 1), base, items)
    }

    /** Same entry as the repository catalog, so the UI never shows an empty list. */
    private fun fallback(): DictionaryCatalogData = DictionaryCatalogData(
        1,
        FALLBACK_BASE,
        listOf(
            CatalogItem(
                id = "tibetan-chinese",
                name = "藏汉大辞典",
                nameEn = "Tibetan-Chinese Great Dictionary",
                file = "tibetan-chinese.mdx",
                format = "mdx",
                size = 8_391_609L,
                sha256 = FALLBACK_SHA,
                entries = 78_608
            )
        )
    )
}
