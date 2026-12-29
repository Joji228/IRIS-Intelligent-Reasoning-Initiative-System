package dev.iris.app.data

import dev.iris.app.link.LinkConnection
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

class ApiException(val status: Int, message: String) : Exception(message)

/** The engine's API (docs/DEV.md), every call sealed and sent through I.R.I.S. Link. */
class IrisApi(val link: LinkConnection) {

    private suspend fun call(method: String, path: String, body: JsonElement? = null): JsonElement? {
        val res = link.request(method, path, body)
        if (res.status == 0) throw ApiException(0, "Can't reach the I.R.I.S. engine")
        val data = res.body?.takeIf { it.isNotEmpty() }?.let { runCatching { irisJson.parseToJsonElement(it) }.getOrNull() }
        if (res.status >= 400) {
            val error = (data as? JsonObject)?.get("error")?.jsonPrimitive?.content ?: res.body ?: "error ${res.status}"
            throw ApiException(res.status, error)
        }
        return data
    }

    private suspend inline fun <reified T> get(path: String): T = irisJson.decodeFromJsonElement(call("GET", path)!!)
    private suspend inline fun <reified T> send(method: String, path: String, body: JsonElement? = null): T =
        irisJson.decodeFromJsonElement(call(method, path, body)!!)

    suspend fun agents(): List<Agent> = get("/v1/agents")
    suspend fun status(): Status = get("/v1/status")
    suspend fun approvals(): List<PendingApproval> = get("/v1/approvals")
    suspend fun recentThreads(limit: Int = 30): List<Thread> = get("/v1/threads?limit=$limit")
    suspend fun providers(): List<Provider> = get("/v1/providers")
    suspend fun previews(): List<ChatPreview> = get("/v1/previews")

    suspend fun quiet(): Quiet = get("/v1/quiet")
    suspend fun putQuiet(q: Quiet): Quiet = send(
        "PUT", "/v1/quiet", buildJsonObject { put("on", q.on); put("from", q.from); put("to", q.to); put("approvals", q.approvals) },
    )
    suspend fun brief(): Brief = get("/v1/brief")
    suspend fun putBrief(b: Brief): Brief = send("PUT", "/v1/brief", buildJsonObject { put("on", b.on); put("at", b.at); put("days", b.days) })

    suspend fun google(): GoogleStatus = get("/v1/google")
    suspend fun putGoogleApp(id: String, secret: String): GoogleStatus =
        send("PUT", "/v1/google/app", buildJsonObject { put("client_id", id); put("client_secret", secret) })

    /** The address of Google's page; [port]: where this phone waits for the return. */
    suspend fun startGoogle(want: GoogleStatus, port: Int): String = send<JsonObject>(
        "POST", "/v1/google/start",
        buildJsonObject { put("mail", want.mail); put("calendar", want.calendar); put("send", want.send); put("change", want.change); put("port", port) },
    ).str("url").orEmpty()
    suspend fun finishGoogle(address: String): GoogleStatus = send("POST", "/v1/google/finish", buildJsonObject { put("address", address) })
    suspend fun checkGoogle(): GoogleStatus = send("POST", "/v1/google/check")

    /** True when Google confirmed that it took the permission back. */
    suspend fun disconnectGoogle(): Boolean = send<JsonObject>("DELETE", "/v1/google")["revoked"]?.jsonPrimitive?.booleanOrNull == true

    // Backups, and undoing what agents changed.
    suspend fun backups(): BackupStatus = get("/v1/backups")
    suspend fun makeBackup(): BackupStatus = send("POST", "/v1/backups")
    suspend fun putBackupSettings(keep: String? = null, copyTo: String? = null): BackupStatus = send(
        "PUT", "/v1/backups/settings",
        buildJsonObject { keep?.let { put("keep", it) }; copyTo?.let { put("copy_to", it) } },
    )
    suspend fun restoreBackup(id: String): Backup = send("POST", "/v1/backups/$id/restore")
    suspend fun changes(): List<Change> = get("/v1/changes")
    suspend fun undo(id: String, redo: Boolean, force: Boolean): Change =
        send("POST", "/v1/changes/$id/undo", buildJsonObject { put("redo", redo); put("force", force) })

    // The problems inbox: failed replies and routines.
    suspend fun problems(): List<Problem> = get("/v1/problems")
    suspend fun retryProblem(id: String) { call("POST", "/v1/problems/$id/retry") }
    suspend fun dismissProblem(id: String) { call("POST", "/v1/problems/$id/dismiss") }
    suspend fun dismissAllProblems() { call("POST", "/v1/problems/dismiss") }
    suspend fun defaultModel(): DefaultModel? = call("GET", "/v1/settings/model")?.let { irisJson.decodeFromJsonElement(it) }
    suspend fun balance(providerId: String): Balance = get("/v1/providers/$providerId/balance")

    /**
     * An agent's one chat (created on first use): its [last] messages, or those just before the
     * message [before]. (An older engine sends the whole chat.)
     */
    suspend fun chat(agentId: String, last: Int, before: String? = null): ThreadDetail =
        get("/v1/agents/$agentId/chat?last=$last" + if (before != null) "&before=$before" else "")
    /** One message with its steps' outputs in full (a chat's long ones come shortened). */
    suspend fun message(id: String): Message = get("/v1/messages/$id")
    /** Changes the user's latest message; the agent answers it again. */
    suspend fun editMessage(threadId: String, messageId: String, content: String): Posted =
        send("POST", "/v1/threads/$threadId/messages/$messageId/edit", buildJsonObject { put("content", content) })
    /** Full-text search over every chat ([agentId] "" = all agents). */
    suspend fun searchChats(q: String, agentId: String = ""): List<SearchHit> =
        get("/v1/search?q=${java.net.URLEncoder.encode(q, "UTF-8")}&agent_id=$agentId&limit=30")
    suspend fun clearChat(agentId: String): ThreadDetail = send("POST", "/v1/agents/$agentId/chat/clear")
    suspend fun compactChat(agentId: String): ThreadDetail = send("POST", "/v1/agents/$agentId/chat/compact")

    suspend fun postMessage(threadId: String, content: String, attachments: List<Attachment> = emptyList()): Posted = send(
        "POST",
        "/v1/threads/$threadId/messages",
        buildJsonObject {
            put("content", content)
            putJsonArray("attachments") { attachments.forEach { add(irisJson.encodeToJsonElement(Attachment.serializer(), it)) } }
        },
    )

    /** Uploads one file to a chat; the message that carries it is posted after. */
    suspend fun uploadAttachment(threadId: String, upload: Upload): Attachment = send(
        "POST",
        "/v1/threads/$threadId/attachments",
        buildJsonObject {
            put("name", upload.name)
            put("data", dev.iris.app.link.LinkCrypto.b64(upload.bytes))
        },
    )

    suspend fun regenerate(threadId: String): Posted = send("POST", "/v1/threads/$threadId/regenerate")
    suspend fun stop(threadId: String) { call("POST", "/v1/threads/$threadId/stop") }
    suspend fun decide(approvalId: String, approve: Boolean) {
        call("POST", "/v1/approvals/$approvalId", buildJsonObject { put("approve", approve) })
    }
    suspend fun removeQueued(threadId: String, id: String) { call("DELETE", "/v1/threads/$threadId/queue/$id") }
    /** Sends a queued message next, stopping the reply in progress. */
    suspend fun steerQueued(threadId: String, id: String) { call("POST", "/v1/threads/$threadId/queue/$id/steer") }

    /** A blank orb; its first message decides what it becomes. */
    suspend fun summonAgent(): Agent = send("POST", "/v1/agents/blank")
    suspend fun deleteAgent(id: String) { call("DELETE", "/v1/agents/$id") }

    // ---- settings (the same calls as app/src/lib/api.ts) ---------------------------

    suspend fun models(providerId: String): List<String> = get("/v1/providers/$providerId/models")
    suspend fun putDefaultModel(provider: String, model: String): DefaultModel? =
        call("PUT", "/v1/settings/model", buildJsonObject { put("provider", provider); put("model", model) })
            ?.let { irisJson.decodeFromJsonElement(it) }
    suspend fun reasoning(): Reasoning = get("/v1/settings/reasoning")
    suspend fun putReasoning(effort: String): Reasoning =
        send("PUT", "/v1/settings/reasoning", buildJsonObject { put("effort", effort) })
    suspend fun autoDefault(): AutoDefault = get("/v1/settings/auto")
    suspend fun putAutoDefault(mode: String): AutoDefault = send("PUT", "/v1/settings/auto", buildJsonObject { put("mode", mode) })
    suspend fun fallback(): Fallback = get("/v1/settings/fallback")
    suspend fun putFallback(f: Fallback): Fallback = send(
        "PUT", "/v1/settings/fallback",
        buildJsonObject { put("enabled", f.enabled); put("provider", f.provider); put("model", f.model) },
    )
    suspend fun style(): ResponseStyle = get("/v1/settings/style")
    suspend fun putStyle(s: ResponseStyle): ResponseStyle =
        send("PUT", "/v1/settings/style", buildJsonObject { put("preset", s.preset); put("custom", s.custom) })
    /** [target]: "user" (about the user, shared by all agents) or an agent's id. */
    suspend fun memoryPage(target: String): MemoryPage = get("/v1/memory/$target/entries")
    /** Rewords [old]; forgets it if [now] is empty; adds [now] if [old] is empty. */
    suspend fun editMemory(target: String, old: String, now: String): MemoryPage =
        send("POST", "/v1/memory/$target/entries", buildJsonObject { put("old", old); put("new", now) })
    suspend fun clearForgotten() { call("DELETE", "/v1/memory/forgotten") }
    /** A partial update: only the fields in [patch] change (snake_case keys). */
    suspend fun patchAgent(agentId: String, patch: JsonObject): Agent = send("PATCH", "/v1/agents/$agentId", patch)
    suspend fun limits(): Limits = get("/v1/settings/limits")
    suspend fun usageDaily(days: Int = 30): UsageDaily = get("/v1/usage/daily?days=$days")
    suspend fun compaction(): Compaction = get("/v1/settings/compaction")
    suspend fun putCompaction(other: Long, main: Long): Compaction =
        send("PUT", "/v1/settings/compaction", buildJsonObject { put("other", other); put("main", main) })
    /** The newest published release (the server asks GitHub); [refresh] skips its cached answer. */
    suspend fun update(refresh: Boolean = false): UpdateStatus = get(if (refresh) "/v1/update?refresh=true" else "/v1/update")
    suspend fun putLimits(daily: Long, weekly: Long): Limits =
        send("PUT", "/v1/settings/limits", buildJsonObject { put("daily_tokens", daily); put("weekly_tokens", weekly) })
    suspend fun search(): SearchStatus = get("/v1/settings/search")
    /** [tavilyKey]: null keeps the saved key, "" removes it. */
    suspend fun putSearch(provider: String, tavilyKey: String?): SearchStatus = send(
        "PUT", "/v1/settings/search",
        buildJsonObject { put("provider", provider); if (tavilyKey != null) put("tavily_api_key", tavilyKey) },
    )
    suspend fun routines(): List<Routine> = get("/v1/routines")
    suspend fun createRoutine(r: JsonObject): Routine = send("POST", "/v1/routines", r)
    suspend fun editRoutine(id: String, r: JsonObject): Routine = send("PATCH", "/v1/routines/$id", r)
    suspend fun deleteRoutine(id: String) { call("DELETE", "/v1/routines/$id") }
    suspend fun runRoutine(id: String) { call("POST", "/v1/routines/$id/run") }
    suspend fun devices(): List<Device> = get("/v1/devices")
    suspend fun deleteDevice(id: String) { call("DELETE", "/v1/devices/$id") }
    suspend fun linkStatus(): LinkStatus = get("/v1/link")
    suspend fun newPairing(): Pairing = send("POST", "/v1/link/pair")
    suspend fun audit(limit: Int = 100): List<ToolLogEntry> = get("/v1/audit?limit=$limit")
    suspend fun skills(): List<Skill> = get("/v1/skills")
    suspend fun putSkill(name: String, description: String, body: String): Skill = send(
        "PUT", "/v1/skills/${java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20")}",
        buildJsonObject { put("description", description); put("body", body) },
    )
    suspend fun deleteSkill(name: String) { call("DELETE", "/v1/skills/${java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20")}") }
    suspend fun mcp(): List<McpServer> = get("/v1/mcp")
    /** Switches a connection on or off, keeping everything else as it is. */
    suspend fun setMcpEnabled(s: McpServer, enabled: Boolean): List<McpServer> = send(
        "PUT", "/v1/mcp/${java.net.URLEncoder.encode(s.name, "UTF-8").replace("+", "%20")}",
        buildJsonObject {
            put("command", s.command)
            putJsonArray("args") { s.args.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
            put("url", s.url)
            put("enabled", enabled)
            putJsonArray("auto_approve") { s.autoApprove.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
        },
    )
    suspend fun refreshMcp(): List<McpServer> = send("POST", "/v1/mcp/refresh")
    suspend fun vault(): List<VaultAccount> = get("/v1/vault")

    // ---- voice (docs/VOICE-PLAN.md): speech to text happens on the server, with Groq ----

    suspend fun voice(): VoiceStatus = get("/v1/voice")

    /**
     * Turns one recorded clip into text. [data] is the clip, base64 (a WAV, about 32 KB per
     * second); [language] is "" to detect it, or "el" / "en". The clip goes through the same
     * sealed link as every other call; the Groq key never leaves the server.
     */
    suspend fun transcribe(data: String, mime: String, language: String = ""): Transcript = send(
        "POST", "/v1/voice/transcribe",
        buildJsonObject { put("data", data); put("mime", mime); put("language", language) },
    )

    /** An attached file's bytes (images in user messages). */
    suspend fun attachment(threadId: String, id: String): ByteArray? {
        val res = link.request("GET", "/v1/attachments/$threadId/$id")
        if (res.status != 200) return null
        return res.b64?.let { dev.iris.app.link.LinkCrypto.unb64(it) } ?: res.body?.toByteArray()
    }
}

/** The event's `type` field. */
val JsonObject.type: String? get() = this["type"]?.jsonPrimitive?.content

inline fun <reified T> JsonObject.field(name: String): T? =
    this[name]?.let { runCatching { irisJson.decodeFromJsonElement<T>(it) }.getOrNull() }

fun JsonObject.str(name: String): String? = runCatching { this[name]?.jsonPrimitive?.content }.getOrNull()

fun JsonObject.obj(name: String): JsonObject? = runCatching { this[name]?.jsonObject }.getOrNull()
