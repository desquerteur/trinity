package dev.trinity.intelligence

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class McpTool(val serverId: String, val name: String, val description: String, val inputSchema: JSONObject)

/**
 * Model Context Protocol client for the Streamable HTTP transport (spec 2025-03-26 and later):
 * JSON-RPC over POST, answers either as JSON or as an SSE stream, session via Mcp-Session-Id.
 * Lets the assistant call tools of e.g. Home Assistant's MCP server.
 */
class McpClient(val serverId: String, private val url: String, private val token: String) {
    private var session: String? = null
    private var initialized = false
    private val ids = AtomicInteger(1)

    private fun post(body: JSONObject, expectReply: Boolean): JSONObject? {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true
        c.connectTimeout = 5000; c.readTimeout = 30_000
        c.setRequestProperty("Content-Type", "application/json")
        c.setRequestProperty("Accept", "application/json, text/event-stream")
        c.setRequestProperty("MCP-Protocol-Version", "2025-06-18")
        if (token.isNotBlank()) c.setRequestProperty("Authorization", "Bearer $token")
        session?.let { c.setRequestProperty("Mcp-Session-Id", it) }
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        val code = c.responseCode
        c.getHeaderField("Mcp-Session-Id")?.let { session = it }
        if (code == 202 || !expectReply) { c.disconnect(); return null }
        if (code !in 200..299) {
            val err = runCatching { c.errorStream?.bufferedReader()?.readText() }.getOrNull().orEmpty()
            c.disconnect()
            error("MCP HTTP $code ${err.take(200)}")
        }
        val type = c.contentType.orEmpty()
        val id = body.opt("id")
        try {
            c.inputStream.bufferedReader().use { r ->
                if (type.startsWith("text/event-stream")) {
                    val data = StringBuilder()
                    while (true) {
                        val line = r.readLine() ?: break
                        if (line.startsWith("data:")) data.append(line.removePrefix("data:").trim())
                        else if (line.isEmpty() && data.isNotEmpty()) {
                            val o = runCatching { JSONObject(data.toString()) }.getOrNull()
                            data.clear()
                            if (o != null && o.opt("id")?.toString() == id?.toString()) return o
                        }
                    }
                    return data.takeIf { it.isNotEmpty() }?.let { JSONObject(it.toString()) }
                }
                return JSONObject(r.readText())
            }
        } finally { c.disconnect() }
    }

    private fun rpc(method: String, params: JSONObject): JSONObject {
        val req = JSONObject().put("jsonrpc", "2.0").put("id", ids.getAndIncrement()).put("method", method).put("params", params)
        val resp = post(req, true) ?: error("MCP: no answer to $method")
        resp.optJSONObject("error")?.let { error("MCP error ${it.optInt("code")}: ${it.optString("message")}") }
        return resp.optJSONObject("result") ?: JSONObject()
    }

    private fun ensureInit() {
        if (initialized) return
        rpc("initialize", JSONObject()
            .put("protocolVersion", "2025-06-18")
            .put("capabilities", JSONObject())
            .put("clientInfo", JSONObject().put("name", "Trinity").put("version", "0.2")))
        runCatching { post(JSONObject().put("jsonrpc", "2.0").put("method", "notifications/initialized"), false) }
        initialized = true
    }

    suspend fun listTools(): List<McpTool> = withContext(Dispatchers.IO) {
        ensureInit()
        val out = mutableListOf<McpTool>()
        var cursor: String? = null
        do {
            val r = rpc("tools/list", JSONObject().apply { cursor?.let { put("cursor", it) } })
            val arr = r.optJSONArray("tools") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val t = arr.getJSONObject(i)
                out += McpTool(serverId, t.getString("name"), t.optString("description"), t.optJSONObject("inputSchema") ?: JSONObject().put("type", "object"))
            }
            cursor = r.optString("nextCursor").ifBlank { null }
        } while (cursor != null && out.size < 500)
        out
    }

    suspend fun callTool(name: String, args: JSONObject): String = withContext(Dispatchers.IO) {
        ensureInit()
        val r = rpc("tools/call", JSONObject().put("name", name).put("arguments", args))
        val content = r.optJSONArray("content") ?: JSONArray()
        val text = (0 until content.length()).mapNotNull { i ->
            val c = content.getJSONObject(i)
            when (c.optString("type")) { "text" -> c.optString("text"); else -> null }
        }.joinToString("\n")
        val res = text.ifBlank { r.optJSONObject("structuredContent")?.toString() ?: "(no output)" }
        if (r.optBoolean("isError")) "Tool error: $res" else res
    }

    companion object {
        private val clients = ConcurrentHashMap<String, McpClient>()

        /** Reuses one client (and MCP session) per server configuration. */
        fun get(id: String, url: String, token: String): McpClient {
            val key = "$id|$url|${token.hashCode()}"
            return clients.getOrPut(key) { McpClient(id, url, token) }
        }

        fun forget(id: String) { clients.keys.filter { it.startsWith("$id|") }.forEach { clients.remove(it) } }

        /** OpenAI "tools" entry; names are prefixed per server so two servers never clash. */
        fun toOpenAi(t: McpTool, index: Int): JSONObject = JSONObject()
            .put("type", "function")
            .put("function", JSONObject()
                .put("name", toolName(index, t.name))
                .put("description", t.description.take(800))
                .put("parameters", t.inputSchema))

        fun toolName(index: Int, name: String) = ("s${index}_" + name).replace(Regex("[^A-Za-z0-9_-]"), "_").take(64)
    }
}
