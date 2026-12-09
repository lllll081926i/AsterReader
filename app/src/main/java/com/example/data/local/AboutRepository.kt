package com.example.data.local

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

data class OpenSourceNotice(val id: String, val name: String, val version: String,
    val license: String, val url: String, val notice: String)

data class OpenSourceState(val loading: Boolean = false, val entries: List<OpenSourceNotice> = emptyList(),
    val error: String? = null)

/** 读取构建产物中的许可元数据，不在页面中访问文件。 */
class AboutRepository(context: Context) {
    private val assets = context.applicationContext.assets
    @Volatile private var cached: List<OpenSourceNotice>? = null

    suspend fun notices(): List<OpenSourceNotice> = cached ?: withContext(Dispatchers.IO) {
        cached?.let { return@withContext it }
        val json = assets.open("open_source_notices.json").bufferedReader().use { it.readText() }
        val array = JSONArray(json)
        List(array.length()) { index ->
            val item = array.getJSONObject(index)
            OpenSourceNotice(item.getString("id"), item.getString("name"), item.optString("version"),
                item.optString("license"), item.optString("url"), item.optString("notice"))
        }.also {
            require(it.isNotEmpty() && it.map(OpenSourceNotice::id).distinct().size == it.size)
            cached = it
        }
    }
}
