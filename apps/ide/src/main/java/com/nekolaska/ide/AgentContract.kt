package com.nekolaska.ide

import org.json.JSONArray
import org.json.JSONObject

/** A single offline entry, including only the definitions it references. */
internal object AgentContract {
    fun extract(catalog: JSONObject, anchor: String): JSONObject? {
        val apis = catalog.getJSONArray("apis")
        val item = (0 until apis.length()).map { apis.getJSONObject(it) }
            .singleOrNull { it.getString("id").replace('#', '-') == anchor } ?: return null
        val scopes = item.getJSONArray("contexts")
        fun subset(key: String, ids: List<String>) = JSONObject().apply {
            val dict = catalog.getJSONObject(key)
            for (id in ids) put(id, dict.getString(id))
        }
        return JSONObject()
            .put("schemaVersion", catalog.getInt("schemaVersion"))
            .put("language", catalog.getString("language"))
            .put("contexts", subset("contexts", (0 until scopes.length()).map { scopes.getString(it) }))
            .put("kinds", subset("kinds", listOf(item.getString("kind"))))
            .put("sources", subset("sources", listOf(item.getString("source"))))
            .put("apis", JSONArray().put(item))
    }
}
