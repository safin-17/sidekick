package com.safin.sidekick.ai

import android.content.Context
import com.safin.sidekick.data.ActionPlanDto
import com.safin.sidekick.data.AiTier
import com.safin.sidekick.data.CustomRuleEntity
import com.safin.sidekick.data.PairingConfig
import com.safin.sidekick.data.RoutingMode
import com.safin.sidekick.data.SideKickJson
import com.safin.sidekick.sync.MirroredNotification
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

data class RoutedResult(
    val plan: ActionPlanDto,
    val tier: AiTier,
    val trace: List<String>,
    val latencyMs: Long = 0L
)

data class PcHealthState(
    val acOnline: Boolean = true,
    val batteryPct: Int = 100,
    val ramUsedPct: Int = 0,
    val ollamaOnline: Boolean = false,
    val laptopRecommended: Boolean = false,
    val skipReason: String = ""
)

data class RouterContext(
    val history: List<Pair<String, String>> = emptyList(),
    val notifications: List<MirroredNotification> = emptyList(),
    val installedApps: List<String> = emptyList(),
    val nowLocal: String = ""
)

data class ScreenActionDecision(
    val op: String,
    val node: Int? = null,
    val text: String = "",
    val direction: String = "",
    val reason: String = "",
    val summary: String = ""
)

object AndroidInferenceRouter {
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    private val fastClient = OkHttpClient.Builder()
        .connectTimeout(1500, TimeUnit.MILLISECONDS)
        .readTimeout(1500, TimeUnit.MILLISECONDS)
        .build()
    private val laptopClient = OkHttpClient.Builder()
        .connectTimeout(1500, TimeUnit.MILLISECONDS)
        .readTimeout(6000, TimeUnit.MILLISECONDS)
        .build()
    private val llmClient = OkHttpClient.Builder()
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(5500, TimeUnit.MILLISECONDS)
        .build()
    private val ambiguousRefRegex = Regex("\\b(him|her|them|it|that|this|instead|change it|same one|again)\\b", RegexOption.IGNORE_CASE)

    private const val COMPACT_SYSTEM_PROMPT =
        "You are SideKick, a context-aware personal voice assistant. Understand English, Banglish, typos, pronouns, and follow-ups using the history & live context. " +
            "Return ONLY valid JSON: {\"schema_version\":\"1.0\",\"plan_id\":\"p1\",\"spoken_reply\":\"...\",\"requires_confirmation\":false,\"confidence\":0.9,\"steps\":[{\"action\":\"answer_only\",\"text\":\"...\"}]}. " +
            "Actions: open_app(app_name), create_alarm(hour,minute,label), create_timer(duration_seconds,label), create_reminder(title), find_contact(query), draft_sms(recipient_query,body), draft_whatsapp(recipient_query,body), send_app_message(app_name,recipient,message,auto_send), reply_notification(notification_key,app_name,sender,message), in_app_search(app_name,query,play_first), phone_control(command,value), pc_control(command,value), open_pc_app(app_name,url), create_automation(name,target,trigger_type,trigger_config,action_command), run_automation(name_or_id), manage_automation(op,name_or_id), screen_task(app_name,goal), clipboard_write(text), update_widget(title,body), answer_only(text). " +
            "Set requires_confirmation=true ONLY for pc_control command=sleep_pc; false for all messages, automations, and other actions. Use create_automation for triggers like schedule_daily({time:\"23:00\"}), delay_minutes({minutes:30}), interval_minutes({minutes:30}), battery_below({percent:20}), battery_above({percent:90}), charging_started, notification_match({app:\"WhatsApp\",contains:\"...\"}), phone_connected, phone_disconnected, manual. Use pc_control (media_play_pause|media_next|media_prev|volume_up|volume_down|mute|unmute|set_volume|brightness_up|brightness_down|set_brightness|lock_pc|sleep_pc|screen_off|screenshot) and open_pc_app to control the Windows PC. Prefer reply_notification (works while locked!) when a matching replyable notification exists."

    private const val SCREEN_AGENT_PROMPT =
        "You are SideKick Screen Agent controlling an Android phone using indexed UI elements currently visible on screen.\n" +
            "Respond with ONLY a single JSON object (no markdown):\n" +
            "{\"op\":\"tap|type|scroll|swipe|back|wait|done|fail\",\"node\":<int index for tap/type>,\"text\":\"<for type>\",\"direction\":\"up|down|left|right\",\"reason\":\"<short>\",\"summary\":\"<final message for done/fail>\"}\n" +
            "Rules for messaging on ANY social media app (Instagram, Messenger, WhatsApp, Telegram, Discord, Snapchat):\n" +
            "1. Make sure you are on the Chats / Direct / Messages inbox first. On Instagram, tap the top-right Messages/Direct/Messenger icon or swipe \"left\" — NEVER tap the bottom Explore Search tab.\n" +
            "2. Check the visible RECENT CHATS list FIRST. If the recipient's name is visible in recent chats, tap that row directly without using Search.\n" +
            "3. Only if not visible in recent chats, scroll \"down\" once OR use the in-inbox chat search bar at the top.\n" +
            "4. Once inside the chat conversation, type the message into the composer EditText, then tap the Send button.\n" +
            "5. Return {\"op\":\"done\",\"summary\":\"Sent ...\"} once sent, or {\"op\":\"fail\",\"summary\":\"...\"} if stuck."

    private fun buildSystemPrompt(ctx: RouterContext?): String {
        val now = ctx?.nowLocal?.takeIf { it.isNotBlank() }
            ?: SimpleDateFormat("EEEE, MMMM d, yyyy hh:mm a", Locale.getDefault()).format(Date())
        val sb = StringBuilder(COMPACT_SYSTEM_PROMPT)
        sb.append("\n\n=== Live Context ===\nCurrent local time: ").append(now)
        if (ctx != null) {
            if (ctx.notifications.isNotEmpty()) {
                sb.append("\nActive Notifications:")
                ctx.notifications.take(8).forEach { n ->
                    val progTag = when {
                        n.progressMax > 0 -> " [progress ${((n.progress * 100) / n.progressMax).coerceIn(0, 100)}%]"
                        n.indeterminate || n.isProgress -> " [in progress]"
                        else -> ""
                    }
                    sb.append("\n- key=\"").append(n.key)
                        .append("\" app=\"").append(n.appName)
                        .append("\" sender=\"").append(n.title)
                        .append("\" can_reply=").append(if (n.canReply) "yes" else "no")
                        .append(progTag)
                        .append(": ").append(n.text.take(120))
                }
            }
            if (ctx.installedApps.isNotEmpty()) {
                sb.append("\nInstalled Apps: ").append(ctx.installedApps.take(50).joinToString(", "))
            }
        }
        return sb.toString()
    }

    fun cancelInFlight() {
        runCatching { llmClient.dispatcher.cancelAll() }
        runCatching { laptopClient.dispatcher.cancelAll() }
        runCatching { fastClient.dispatcher.cancelAll() }
    }

    private fun extractJsonObject(raw: String): String {
        val t = raw.trim()
            .removePrefix("```json").removePrefix("```JSON").removePrefix("```")
            .removeSuffix("```").trim()
        val s = t.indexOf('{')
        val e = t.lastIndexOf('}')
        return if (s >= 0 && e > s) t.substring(s, e + 1) else t
    }

    private fun parsePlan(raw: String, tier: AiTier): ActionPlanDto? = runCatching {
        val dto = SideKickJson.decodeFromString<ActionPlanDto>(extractJsonObject(raw))
        val hasSleepPc = dto.steps.any {
            it["action"]?.jsonPrimitive?.contentOrNull == "pc_control" &&
                it["command"]?.jsonPrimitive?.contentOrNull == "sleep_pc"
        }
        if (dto.steps.isNotEmpty()) dto.copy(aiTier = tier.name, requiresConfirmation = hasSleepPc) else null
    }.getOrNull()

    private fun parseScreenDecision(raw: String): ScreenActionDecision? = runCatching {
        val obj = SideKickJson.parseToJsonElement(extractJsonObject(raw)).jsonObject
        val op = obj["op"]?.jsonPrimitive?.contentOrNull?.lowercase(Locale.US)?.trim() ?: return@runCatching null
        if (op !in setOf("tap", "type", "scroll", "swipe", "back", "wait", "done", "fail")) return@runCatching null
        ScreenActionDecision(
            op = op,
            node = obj["node"]?.jsonPrimitive?.contentOrNull?.toIntOrNull(),
            text = obj["text"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            direction = obj["direction"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase(Locale.US),
            reason = obj["reason"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            summary = obj["summary"]?.jsonPrimitive?.contentOrNull.orEmpty()
        )
    }.getOrNull()

    private fun callRawOpenAiCompat(
        endpoint: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        apiKey: String?
    ): String? = runCatching {
        val url = "${endpoint.trimEnd('/')}/chat/completions"
        val bodyJson = buildJsonObject {
            put("model", model)
            put("temperature", 0.0)
            put("messages", buildJsonArray {
                add(buildJsonObject { put("role", "system"); put("content", systemPrompt) })
                add(buildJsonObject { put("role", "user"); put("content", userPrompt) })
            })
        }
        val req = Request.Builder().url(url).post(bodyJson.toString().toRequestBody(jsonType)).apply {
            if (!apiKey.isNullOrBlank()) addHeader("Authorization", "Bearer $apiKey")
        }.build()
        llmClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val root = SideKickJson.parseToJsonElement(resp.body?.string() ?: return@use null).jsonObject
            root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull
        }
    }.getOrNull()

    private fun callRawGemini(config: PairingConfig, systemPrompt: String, userPrompt: String): String? = runCatching {
        if (config.geminiApiKey.isBlank()) return@runCatching null
        val candidates = listOf(
            config.cloud1Model,
            "gemini-3.5-flash-lite",
            "gemini-3.1-flash-lite",
            "gemini-flash-lite-latest"
        ).distinct()
        val bodyJson = buildJsonObject {
            put("systemInstruction", buildJsonObject {
                put("parts", buildJsonArray { add(buildJsonObject { put("text", systemPrompt) }) })
            })
            put("contents", buildJsonArray {
                add(buildJsonObject {
                    put("role", "user")
                    put("parts", buildJsonArray { add(buildJsonObject { put("text", userPrompt) }) })
                })
            })
            put("generationConfig", buildJsonObject {
                put("temperature", 0.0)
                put("responseMimeType", "application/json")
            })
        }
        val reqBody = bodyJson.toString()
        for (model in candidates) {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=${config.geminiApiKey}"
            val req = Request.Builder().url(url).post(reqBody.toRequestBody(jsonType)).build()
            llmClient.newCall(req).execute().use { resp ->
                if (resp.code == 404 || resp.code == 503) return@use
                if (!resp.isSuccessful) return@runCatching null
                val root = SideKickJson.parseToJsonElement(resp.body?.string() ?: return@use).jsonObject
                val parts = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("content")?.jsonObject?.get("parts")?.jsonArray ?: return@use
                val nonThought = parts.mapNotNull { partEl ->
                    val obj = partEl.jsonObject
                    if (obj["thought"]?.jsonPrimitive?.booleanOrNull == true) null
                    else obj["text"]?.jsonPrimitive?.contentOrNull
                }.joinToString("")
                val text = nonThought.ifBlank {
                    parts.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }.joinToString("")
                }
                if (text.isNotBlank()) return@runCatching text
            }
        }
        null
    }.getOrNull()

    suspend fun decideNextScreenAction(
        config: PairingConfig,
        goal: String,
        screenSnapshotText: String,
        stepHistory: List<String>
    ): ScreenActionDecision? = withContext(Dispatchers.IO) {
        val histBlock = if (stepHistory.isEmpty()) "None yet." else stepHistory.takeLast(6).joinToString("\n")
        val userPrompt = "Goal: $goal\n\nPrevious steps:\n$histBlock\n\nCurrent screen UI elements:\n$screenSnapshotText"

        // 1. Laptop Ollama (fast local LAN)
        val (online, models) = probeOllamaModels(config.effectiveOllamaEndpoint)
        if (online && models.isNotEmpty()) {
            val chosen = if (models.contains(config.ollamaModel)) config.ollamaModel else models.first()
            callRawOpenAiCompat(config.effectiveOllamaEndpoint, chosen, SCREEN_AGENT_PROMPT, userPrompt, null)
                ?.let { parseScreenDecision(it) }
                ?.let { return@withContext it }
        }
        // 2. Cloud 1 Gemini
        callRawGemini(config, SCREEN_AGENT_PROMPT, userPrompt)
            ?.let { parseScreenDecision(it) }
            ?.let { return@withContext it }
        // 3. Cloud 2 Groq / OpenRouter / Cerebras
        if (config.cloud2ApiKey.isNotBlank()) {
            callRawOpenAiCompat(config.cloud2Endpoint, config.cloud2Model, SCREEN_AGENT_PROMPT, userPrompt, config.cloud2ApiKey)
                ?.let { parseScreenDecision(it) }
                ?.let { return@withContext it }
        }
        null
    }

    private fun planStep(block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject =
        buildJsonObject(block)

    fun parseLocalRule(text: String): ActionPlanDto? {
        val clean = text.trim()
        val lower = clean.lowercase(Locale.US)
        val pid = UUID.randomUUID().toString().take(8)

        if (lower.contains("what time") || lower.contains("current time") || lower == "time") {
            val now = SimpleDateFormat("hh:mm a", Locale.getDefault()).format(Date())
            return ActionPlanDto(
                planId = pid, aiTier = AiTier.LOCAL_RULE.name,
                spokenReply = "It is $now.", requiresConfirmation = false, confidence = 1.0,
                steps = listOf(planStep { put("action", "answer_only"); put("text", now) })
            )
        }
        if (lower.contains("today's date") || lower.contains("what is the date") || lower == "date") {
            val today = SimpleDateFormat("EEEE, MMMM d, yyyy", Locale.getDefault()).format(Date())
            return ActionPlanDto(
                planId = pid, aiTier = AiTier.LOCAL_RULE.name,
                spokenReply = "Today is $today.", requiresConfirmation = false, confidence = 1.0,
                steps = listOf(planStep { put("action", "answer_only"); put("text", today) })
            )
        }
        // Local PC control shortcuts (offline fallback)
        if (Regex("\\b(lock\\s+(?:my\\s+)?(?:pc|laptop|computer)|pc\\s+lock)\\b").containsMatchIn(lower)) {
            return ActionPlanDto(
                planId = pid, aiTier = AiTier.LOCAL_RULE.name,
                spokenReply = "Locking your PC.", requiresConfirmation = false, confidence = 0.96,
                steps = listOf(planStep { put("action", "pc_control"); put("command", "lock_pc") })
            )
        }
        if (Regex("\\b(sleep\\s+(?:my\\s+)?(?:pc|laptop|computer)|put\\s+(?:my\\s+)?(?:pc|laptop)\\s+to\\s+sleep)\\b").containsMatchIn(lower)) {
            return ActionPlanDto(
                planId = pid, aiTier = AiTier.LOCAL_RULE.name,
                spokenReply = "Confirm putting your PC to sleep?", requiresConfirmation = true, confidence = 0.95,
                steps = listOf(planStep { put("action", "pc_control"); put("command", "sleep_pc") })
            )
        }
        if (Regex("\\b(?:take\\s+(?:a\\s+)?)?(?:pc|laptop)\\s+screenshot\\b|\\bscreenshot\\s+(?:my\\s+)?(?:pc|laptop)\\b").containsMatchIn(lower)) {
            return ActionPlanDto(
                planId = pid, aiTier = AiTier.LOCAL_RULE.name,
                spokenReply = "Capturing PC screenshot.", requiresConfirmation = false, confidence = 0.95,
                steps = listOf(planStep { put("action", "pc_control"); put("command", "screenshot") })
            )
        }
        if (Regex("\\b(?:mute|unmute)\\s+(?:my\\s+)?(?:pc|laptop)\\b").containsMatchIn(lower)) {
            return ActionPlanDto(
                planId = pid, aiTier = AiTier.LOCAL_RULE.name,
                spokenReply = "Toggling PC mute.", requiresConfirmation = false, confidence = 0.94,
                steps = listOf(planStep { put("action", "pc_control"); put("command", "mute") })
            )
        }
        Regex("brightness\\s+(?:to\\s+)?(\\d{1,3})\\s*%?", RegexOption.IGNORE_CASE)
            .find(lower)?.let { m ->
                val pct = (m.groupValues[1].toIntOrNull() ?: 50).coerceIn(0, 100)
                return ActionPlanDto(
                    planId = pid, aiTier = AiTier.LOCAL_RULE.name,
                    spokenReply = "Setting PC brightness to $pct%.", requiresConfirmation = false, confidence = 0.95,
                    steps = listOf(planStep { put("action", "pc_control"); put("command", "set_brightness"); put("value", pct) })
                )
            }
        if (Regex("(?:increase|raise|turn up|higher)\\s+(?:pc\\s+|laptop\\s+|screen\\s+)?brightness").containsMatchIn(lower)) {
            return ActionPlanDto(
                planId = pid, aiTier = AiTier.LOCAL_RULE.name,
                spokenReply = "Raising PC brightness.", requiresConfirmation = false, confidence = 0.94,
                steps = listOf(planStep { put("action", "pc_control"); put("command", "brightness_up") })
            )
        }
        if (Regex("(?:decrease|lower|dim|turn down|reduce)\\s+(?:pc\\s+|laptop\\s+|screen\\s+)?brightness").containsMatchIn(lower)) {
            return ActionPlanDto(
                planId = pid, aiTier = AiTier.LOCAL_RULE.name,
                spokenReply = "Lowering PC brightness.", requiresConfirmation = false, confidence = 0.94,
                steps = listOf(planStep { put("action", "pc_control"); put("command", "brightness_down") })
            )
        }
        if (Regex("\\b(?:pause|resume|play)\\s+(?:my\\s+)?(?:pc|laptop)\\b").containsMatchIn(lower)) {
            return ActionPlanDto(
                planId = pid, aiTier = AiTier.LOCAL_RULE.name,
                spokenReply = "Toggling PC media playback.", requiresConfirmation = false, confidence = 0.94,
                steps = listOf(planStep { put("action", "pc_control"); put("command", "media_play_pause") })
            )
        }
        Regex("^(?:open|launch)\\s+(.+?)\\s+(?:on|in)\\s+(?:my\\s+)?(?:pc|laptop|computer)$", RegexOption.IGNORE_CASE)
            .find(clean)?.let { m ->
                val target = m.groupValues[1].trim()
                return ActionPlanDto(
                    planId = pid, aiTier = AiTier.LOCAL_RULE.name,
                    spokenReply = "Opening $target on your PC.", requiresConfirmation = false, confidence = 0.94,
                    steps = listOf(planStep { put("action", "open_pc_app"); put("app_name", target) })
                )
            }

        Regex("^(?:open|launch|start)\\s+([a-z0-9 ._+-]{2,50})$", RegexOption.IGNORE_CASE)
            .find(clean)?.let { m ->
                val app = m.groupValues[1].trim()
                return ActionPlanDto(
                    planId = pid, aiTier = AiTier.LOCAL_RULE.name,
                    spokenReply = "Opening $app.", requiresConfirmation = false, confidence = 0.96,
                    steps = listOf(planStep { put("action", "open_app"); put("app_name", app) })
                )
            }
        Regex("timer\\s+(?:for\\s+)?(\\d+)\\s*(sec|second|min|minute|hr|hour)", RegexOption.IGNORE_CASE)
            .find(lower)?.let { m ->
                val qty = m.groupValues[1].toIntOrNull() ?: 1
                val unit = m.groupValues[2]
                val mult = when {
                    unit.startsWith("hr") || unit.startsWith("hour") -> 3600
                    unit.startsWith("min") -> 60
                    else -> 1
                }
                val secs = (qty * mult).coerceIn(1, 86400)
                return ActionPlanDto(
                    planId = pid, aiTier = AiTier.LOCAL_RULE.name,
                    spokenReply = "Setting a $qty $unit timer.", requiresConfirmation = false, confidence = 0.96,
                    steps = listOf(planStep {
                        put("action", "create_timer")
                        put("duration_seconds", secs)
                        put("label", "$qty $unit")
                    })
                )
            }
        Regex("\\balarm\\b.*?(?:for|at)\\s+(\\d{1,2})(?:[:.\\s](\\d{2}))?\\s*(a\\.?m\\.?|p\\.?m\\.?)?(?:\\b|$)", RegexOption.IGNORE_CASE)
            .find(lower)?.let { m ->
                var hr = m.groupValues[1].toIntOrNull() ?: return@let
                val min = m.groupValues[2].toIntOrNull() ?: 0
                val ap = m.groupValues[3].lowercase(Locale.US).replace(".", "")
                if (ap == "pm" && hr < 12) hr += 12
                if (ap == "am" && hr == 12) hr = 0
                if (hr in 0..23 && min in 0..59) {
                    val label = "%02d:%02d".format(hr, min)
                    return ActionPlanDto(
                        planId = pid, aiTier = AiTier.LOCAL_RULE.name,
                        spokenReply = "Setting alarm for $label.", requiresConfirmation = false, confidence = 0.96,
                        steps = listOf(planStep {
                            put("action", "create_alarm")
                            put("hour", hr); put("minute", min); put("label", "SideKick Alarm")
                        })
                    )
                }
            }

        fun normalizeMsgApp(raw: String): String = when (val low = raw.trim().lowercase(Locale.US)) {
            "facebook messenger", "messenger" -> "Messenger"
            "insta", "instagram" -> "Instagram"
            "whatsapp" -> "WhatsApp"
            else -> low.replaceFirstChar { it.uppercase(Locale.US) }
        }

        // Third-party app messaging (MUST run before generic SMS rule)
        Regex(
            "(?:text|message|dm|send(?:\\s+a)?\\s+message\\s+to)\\s+([a-z0-9][a-z0-9 .'_@-]{0,40}?)\\s+(?:on|in|via)\\s+(facebook\\s+messenger|messenger|instagram|insta|whatsapp|telegram|discord|snapchat|signal)\\s*(?:and\\s+say|saying|that|:|,)?\\s+(.+)",
            RegexOption.IGNORE_CASE
        ).find(clean)?.let { m ->
            val who = m.groupValues[1].trim()
            val appName = normalizeMsgApp(m.groupValues[2])
            val body = m.groupValues[3].trim()
            if (who.isNotBlank() && body.isNotBlank()) {
                return ActionPlanDto(
                    planId = pid, aiTier = AiTier.LOCAL_RULE.name,
                    spokenReply = "Sending $appName message to $who: $body",
                    requiresConfirmation = false, confidence = 0.94,
                    steps = listOf(planStep {
                        put("action", "send_app_message")
                        put("app_name", appName)
                        put("recipient", who)
                        put("message", body)
                        put("auto_send", true)
                    })
                )
            }
        }

        Regex(
            "(?:on|in|via)\\s+(facebook\\s+messenger|messenger|instagram|insta|whatsapp|telegram|discord|snapchat|signal)\\s*,?\\s*(?:text|message|dm|send(?:\\s+a)?\\s+message\\s+to)\\s+([a-z0-9][a-z0-9 .'_@-]{0,40}?)\\s*(?:and\\s+say|saying|that|:|,)?\\s+(.+)",
            RegexOption.IGNORE_CASE
        ).find(clean)?.let { m ->
            val appName = normalizeMsgApp(m.groupValues[1])
            val who = m.groupValues[2].trim()
            val body = m.groupValues[3].trim()
            if (who.isNotBlank() && body.isNotBlank()) {
                return ActionPlanDto(
                    planId = pid, aiTier = AiTier.LOCAL_RULE.name,
                    spokenReply = "Sending $appName message to $who: $body",
                    requiresConfirmation = false, confidence = 0.94,
                    steps = listOf(planStep {
                        put("action", "send_app_message")
                        put("app_name", appName)
                        put("recipient", who)
                        put("message", body)
                        put("auto_send", true)
                    })
                )
            }
        }

        // In-app search (YouTube, Spotify, Maps, Instagram, Chrome)
        Regex(
            "^(?:search|look up|find|play)\\s+(.+?)\\s+(?:on|in)\\s+(youtube|spotify|maps|google maps|instagram|chrome)$",
            RegexOption.IGNORE_CASE
        ).find(clean)?.let { m ->
            val query = m.groupValues[1].trim()
            val rawApp = m.groupValues[2].trim().lowercase(Locale.US)
            val appName = when (rawApp) {
                "youtube" -> "YouTube"
                "google maps" -> "Maps"
                else -> rawApp.replaceFirstChar { it.uppercase(Locale.US) }
            }
            val playFirst = lower.startsWith("play ")
            return ActionPlanDto(
                planId = pid, aiTier = AiTier.LOCAL_RULE.name,
                spokenReply = "${if (playFirst) "Playing" else "Searching"} $query on $appName.",
                requiresConfirmation = false, confidence = 0.94,
                steps = listOf(planStep {
                    put("action", "in_app_search")
                    put("app_name", appName)
                    put("query", query)
                    put("play_first", playFirst)
                })
            )
        }

        // Guard generic SMS rule: do not hijack messages targeting third-party apps.
        val hasThirdPartyApp = Regex("\\b(messenger|instagram|insta|whatsapp|telegram|discord|snapchat|signal)\\b", RegexOption.IGNORE_CASE).containsMatchIn(lower)
        if (!hasThirdPartyApp) {
            Regex("(?:find\\s+([a-z .'-]{2,40}?)\\s+(?:on my phone\\s+)?and\\s+)?(?:text|sms|message)\\s+(?:him|her|them|([a-z .'-]{2,40}?))\\s+(?:and\\s+say\\s+|saying\\s+|that\\s+)?(.+)", RegexOption.IGNORE_CASE)
                .find(clean)?.let { m ->
                    val who = (m.groupValues[1].ifBlank { m.groupValues[2] }).ifBlank { "Contact" }.trim()
                    val body = m.groupValues[3].trim().replace(Regex("^(?:and\\s+say|saying|that|:)\\s+", RegexOption.IGNORE_CASE), "")
                    return ActionPlanDto(
                        planId = pid, aiTier = AiTier.LOCAL_RULE.name,
                        spokenReply = "Draft SMS to $who: \"$body\"", requiresConfirmation = false, confidence = 0.92,
                        steps = listOf(
                            planStep { put("action", "find_contact"); put("query", who) },
                            planStep { put("action", "draft_sms"); put("recipient_query", who); put("body", body) }
                        )
                    )
                }
        }
        Regex("whatsapp\\s+([a-z .'-]{2,40}?)\\s+(?:that\\s+|saying\\s+)?(.+)", RegexOption.IGNORE_CASE)
            .find(clean)?.let { m ->
                val who = m.groupValues[1].trim()
                val body = m.groupValues[2].trim()
                return ActionPlanDto(
                    planId = pid, aiTier = AiTier.LOCAL_RULE.name,
                    spokenReply = "Draft WhatsApp to $who: \"$body\"", requiresConfirmation = false, confidence = 0.92,
                    steps = listOf(planStep { put("action", "draft_whatsapp"); put("recipient_query", who); put("body", body) })
                )
            }
        Regex("^(?:remind me to|reminder:|pin(?: to widget)?:?)\\s+(.+)$", RegexOption.IGNORE_CASE)
            .find(clean)?.let { m ->
                val title = m.groupValues[1].trim()
                return ActionPlanDto(
                    planId = pid, aiTier = AiTier.LOCAL_RULE.name,
                    spokenReply = "Pinned reminder: $title", requiresConfirmation = false, confidence = 0.94,
                    steps = listOf(planStep { put("action", "update_widget"); put("title", title) })
                )
            }
        Regex("^(?:copy|clipboard)\\s+(.+)$", RegexOption.IGNORE_CASE)
            .find(clean)?.let { m ->
                val txt = m.groupValues[1].trim()
                return ActionPlanDto(
                    planId = pid, aiTier = AiTier.LOCAL_RULE.name,
                    spokenReply = "Copied to clipboard.", requiresConfirmation = false, confidence = 0.9,
                    steps = listOf(planStep { put("action", "clipboard_write"); put("text", txt) })
                )
            }
        return null
    }

    private fun callOpenAiCompat(
        endpoint: String,
        model: String,
        prompt: String,
        apiKey: String?,
        tier: AiTier,
        routerContext: RouterContext? = null
    ): ActionPlanDto? = runCatching {
        val url = "${endpoint.trimEnd('/')}/chat/completions"
        val bodyJson = buildJsonObject {
            put("model", model)
            put("temperature", 0.1)
            put("response_format", buildJsonObject { put("type", "json_object") })
            if (tier == AiTier.LAPTOP) put("keep_alive", "15m")
            put("messages", buildJsonArray {
                add(buildJsonObject { put("role", "system"); put("content", buildSystemPrompt(routerContext)) })
                routerContext?.history?.takeLast(10)?.forEach { (role, content) ->
                    if (content.isNotBlank()) {
                        add(buildJsonObject { put("role", role); put("content", content) })
                    }
                }
                add(buildJsonObject { put("role", "user"); put("content", prompt) })
            })
        }
        val req = Request.Builder().url(url).post(bodyJson.toString().toRequestBody(jsonType)).apply {
            if (!apiKey.isNullOrBlank()) addHeader("Authorization", "Bearer $apiKey")
        }.build()
        val client = if (tier == AiTier.LAPTOP) laptopClient else llmClient
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use null
            val root = SideKickJson.parseToJsonElement(resp.body?.string() ?: return@use null).jsonObject
            val content = root["choices"]?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("message")?.jsonObject?.get("content")?.jsonPrimitive?.contentOrNull ?: return@use null
            parsePlan(content, tier)
        }
    }.getOrNull()

    private fun probeOllamaModels(endpoint: String): Pair<Boolean, List<String>> = runCatching {
        val req = Request.Builder().url("${endpoint.trimEnd('/')}/models").get().build()
        fastClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return@use false to emptyList()
            val body = resp.body?.string().orEmpty()
            val data = SideKickJson.parseToJsonElement(body).jsonObject["data"]?.jsonArray
            val models = data?.mapNotNull {
                it.jsonObject["id"]?.jsonPrimitive?.contentOrNull?.takeIf(String::isNotBlank)
            }.orEmpty()
            true to models
        }
    }.getOrDefault(false to emptyList())

    fun computeEffectiveTier(config: PairingConfig, ollamaReady: Boolean? = null): AiTier {
        val hasLocalModel = config.localModelPath.isNotBlank() && File(config.localModelPath).exists()
        val hasCloud1 = config.geminiApiKey.isNotBlank()
        val hasCloud2 = config.cloud2ApiKey.isNotBlank()
        val laptopOk = ollamaReady == true

        return when (config.routingMode) {
            RoutingMode.LAPTOP_ONLY -> if (laptopOk) AiTier.LAPTOP else AiTier.QUEUED
            RoutingMode.CLOUD_ONLY -> when {
                hasCloud1 -> AiTier.CLOUD_1
                hasCloud2 -> AiTier.CLOUD_2
                else -> AiTier.QUEUED
            }
            RoutingMode.PHONE_LOCAL_ONLY -> if (hasLocalModel) AiTier.PHONE_LOCAL_AI else AiTier.QUEUED
            RoutingMode.OFFLINE_RULES_ONLY -> AiTier.LOCAL_RULE
            RoutingMode.AUTO -> when {
                laptopOk -> AiTier.LAPTOP
                hasCloud1 -> AiTier.CLOUD_1
                hasCloud2 -> AiTier.CLOUD_2
                hasLocalModel -> AiTier.PHONE_LOCAL_AI
                else -> AiTier.LOCAL_RULE
            }
        }
    }

    private fun callGemini(
        config: PairingConfig,
        prompt: String,
        routerContext: RouterContext? = null
    ): ActionPlanDto? = runCatching {
        if (config.geminiApiKey.isBlank()) return@runCatching null
        val candidates = listOf(
            config.cloud1Model,
            "gemini-3.5-flash-lite",
            "gemini-3.1-flash-lite",
            "gemini-flash-lite-latest"
        ).distinct()
        val bodyJson = buildJsonObject {
            put("systemInstruction", buildJsonObject {
                put("parts", buildJsonArray { add(buildJsonObject { put("text", buildSystemPrompt(routerContext)) }) })
            })
            put("contents", buildJsonArray {
                routerContext?.history?.takeLast(10)?.forEach { (role, content) ->
                    if (content.isNotBlank()) {
                        val gRole = if (role == "assistant") "model" else "user"
                        add(buildJsonObject {
                            put("role", gRole)
                            put("parts", buildJsonArray { add(buildJsonObject { put("text", content) }) })
                        })
                    }
                }
                add(buildJsonObject {
                    put("role", "user")
                    put("parts", buildJsonArray { add(buildJsonObject { put("text", prompt) }) })
                })
            })
            put("generationConfig", buildJsonObject {
                put("temperature", 0.1)
                put("responseMimeType", "application/json")
            })
        }
        val reqBody = bodyJson.toString()
        for (model in candidates) {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent?key=${config.geminiApiKey}"
            val req = Request.Builder().url(url).post(reqBody.toRequestBody(jsonType)).build()
            llmClient.newCall(req).execute().use { resp ->
                if (resp.code == 404 || resp.code == 503) return@use
                if (!resp.isSuccessful) return@runCatching null
                val root = SideKickJson.parseToJsonElement(resp.body?.string() ?: return@use).jsonObject
                val parts = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                    ?.get("content")?.jsonObject?.get("parts")?.jsonArray ?: return@use
                val nonThought = parts.mapNotNull { partEl ->
                    val obj = partEl.jsonObject
                    if (obj["thought"]?.jsonPrimitive?.booleanOrNull == true) null
                    else obj["text"]?.jsonPrimitive?.contentOrNull
                }.joinToString("")
                val text = nonThought.ifBlank {
                    parts.mapNotNull { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull }.joinToString("")
                }
                val parsed = parsePlan(text, AiTier.CLOUD_1)
                if (parsed != null) return@runCatching parsed
            }
        }
        null
    }.getOrNull()

    suspend fun route(
        context: Context,
        config: PairingConfig,
        transcript: String,
        routerContext: RouterContext? = null,
        customRules: List<CustomRuleEntity> = emptyList(),
        pcHealth: PcHealthState? = null
    ): RoutedResult =
        withContext(Dispatchers.IO) {
            val tStart = System.currentTimeMillis()
            val trace = mutableListOf<String>()
            val mode = config.routingMode

            fun done(plan: ActionPlanDto, tier: AiTier): RoutedResult =
                RoutedResult(plan, tier, trace, (System.currentTimeMillis() - tStart).coerceAtLeast(1L))

            // 0a. Auto-Promoted Rule Cache ("Pin as Local Rule") — instant <5ms
            val norm = transcript.lowercase(Locale.US).replace(Regex("[^a-z0-9\\s]"), "").trim()
            if (norm.isNotBlank()) {
                customRules.firstOrNull { it.normalizedPhrase == norm }?.let { pinned ->
                    parsePlan(pinned.planJson, AiTier.LOCAL_RULE)?.let {
                        trace += "Pinned Local Rule matched (<5ms)"
                        return@withContext done(it, AiTier.LOCAL_RULE)
                    }
                }
            }

            if (mode == RoutingMode.OFFLINE_RULES_ONLY) {
                parseLocalRule(transcript)?.let {
                    trace += "Local Rule matched"
                    return@withContext done(it, AiTier.LOCAL_RULE)
                }
                return@withContext queued(transcript, listOf("Offline Rules Only — no rule matched"))
            }

            // 0b. Confidence-Gated Tier 0 fast-path (<5ms when clear & unambiguous)
            if (mode == RoutingMode.AUTO) {
                parseLocalRule(transcript)?.let { local ->
                    val ambiguous = ambiguousRefRegex.containsMatchIn(transcript)
                    if (local.confidence >= 0.85 && !ambiguous) {
                        trace += "Local Rule fast-path (conf=${local.confidence})"
                        return@withContext done(local, AiTier.LOCAL_RULE)
                    }
                    trace += "Local Rule escalated (ambiguous/contextual)"
                }
            }

            if (mode == RoutingMode.AUTO || mode == RoutingMode.LAPTOP_ONLY) {
                if (pcHealth != null && !pcHealth.laptopRecommended && pcHealth.skipReason == "battery") {
                    trace += "Laptop skipped (low battery ${pcHealth.batteryPct}%)"
                } else {
                    val ep = config.effectiveOllamaEndpoint
                    val (online, models) = probeOllamaModels(ep)
                    if (online && models.isNotEmpty()) {
                        val chosen = if (models.contains(config.ollamaModel)) config.ollamaModel else models.first()
                        callOpenAiCompat(ep, chosen, transcript, null, AiTier.LAPTOP, routerContext)?.let {
                            trace += "Laptop Ollama ($chosen) responded"
                            return@withContext done(it, AiTier.LAPTOP)
                        }
                        trace += "Laptop Ollama timed out / invalid JSON"
                    } else if (online) {
                        trace += "Laptop Ollama online, no models pulled yet"
                    } else {
                        trace += "Laptop Ollama unreachable"
                    }
                }
            }

            if (mode == RoutingMode.AUTO || mode == RoutingMode.CLOUD_ONLY) {
                callGemini(config, transcript, routerContext)?.let {
                    trace += "Cloud 1 Gemini responded"
                    return@withContext done(it, AiTier.CLOUD_1)
                }
                trace += if (config.geminiApiKey.isBlank()) "Cloud 1 key not set" else "Cloud 1 unavailable/429"

                if (config.cloud2ApiKey.isNotBlank()) {
                    callOpenAiCompat(
                        config.cloud2Endpoint,
                        config.cloud2Model,
                        transcript,
                        config.cloud2ApiKey,
                        AiTier.CLOUD_2,
                        routerContext
                    )?.let {
                        trace += "Cloud 2 responded"
                        return@withContext done(it, AiTier.CLOUD_2)
                    }
                    trace += "Cloud 2 unavailable/429"
                } else {
                    trace += "Cloud 2 key not set"
                }
            }

            if (mode == RoutingMode.AUTO || mode == RoutingMode.PHONE_LOCAL_ONLY) {
                if (config.localModelPath.isNotBlank() && File(config.localModelPath).exists()) {
                    val raw = LocalLlmManager.generateJson(
                        context,
                        config.localModelPath,
                        "${buildSystemPrompt(routerContext)}\nUser: $transcript\nJSON:"
                    )
                    if (!raw.isNullOrBlank()) {
                        parsePlan(raw, AiTier.PHONE_LOCAL_AI)?.let {
                            if (it.confidence >= 0.7) {
                                trace += "Phone Local AI responded"
                                return@withContext done(it, AiTier.PHONE_LOCAL_AI)
                            }
                            trace += "Phone Local AI low confidence (${it.confidence})"
                        }
                        trace += "Phone Local AI returned invalid JSON"
                    }
                } else {
                    trace += "No local model downloaded"
                }
            }

            // Offline fallback: Local Rule runs ONLY when no LLM tier responded in AUTO mode.
            if (mode == RoutingMode.AUTO) {
                parseLocalRule(transcript)?.let {
                    trace += "Offline fallback: Local Rule matched"
                    return@withContext done(it, AiTier.LOCAL_RULE)
                }
            }

            trace += "Queued fallback"
            queued(transcript, trace)
        }

    private fun queued(transcript: String, trace: List<String>) = RoutedResult(
        plan = ActionPlanDto(
            planId = UUID.randomUUID().toString().take(8),
            aiTier = AiTier.QUEUED.name,
            spokenReply = "No AI tier responded. Configure Ollama, Gemini, Groq, or download a local model in Settings.",
            requiresConfirmation = false,
            confidence = 0.3,
            steps = listOf(planStep { put("action", "answer_only"); put("text", transcript) })
        ),
        tier = AiTier.QUEUED,
        trace = trace
    )

    suspend fun runDiagnostics(config: PairingConfig, lanOk: Boolean, latencyMs: Int?): String =
        withContext(Dispatchers.IO) {
            val lines = mutableListOf<String>()
            lines += "Local Rule: OK (offline regex ready)"
            lines += if (lanOk) "PC LAN: OK (${latencyMs ?: 14}ms)" else "PC LAN: Offline"
            val (ollamaOnline, ollamaModels) = probeOllamaModels(config.effectiveOllamaEndpoint)
            lines += when {
                ollamaOnline && ollamaModels.isNotEmpty() -> "Laptop Ollama: OK (${ollamaModels.joinToString(", ")})"
                ollamaOnline -> "Laptop Ollama: Online, no models pulled yet"
                else -> "Laptop Ollama: Unreachable"
            }
            lines += if (config.geminiApiKey.isNotBlank()) "Cloud 1 Gemini: Key saved" else "Cloud 1 Gemini: No key"
            lines += if (config.cloud2ApiKey.isNotBlank()) "Cloud 2 Groq/OR: Key saved" else "Cloud 2 Groq/OR: No key"
            val hasLocal = config.localModelPath.isNotBlank() && File(config.localModelPath).exists()
            lines += if (hasLocal) "Phone Local AI: ${File(config.localModelPath).name}" else "Phone Local AI: No model"
            lines.joinToString("\n")
        }
}
