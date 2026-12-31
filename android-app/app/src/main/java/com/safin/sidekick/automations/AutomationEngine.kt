package com.safin.sidekick.automations

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.safin.sidekick.actions.ActionExecutor
import com.safin.sidekick.ai.AndroidInferenceRouter
import com.safin.sidekick.ai.RouterContext
import com.safin.sidekick.data.ActionPlanDto
import com.safin.sidekick.data.ActivityEntity
import com.safin.sidekick.data.AiTier
import com.safin.sidekick.data.AutomationEntity
import com.safin.sidekick.data.SideKickDao
import com.safin.sidekick.data.SideKickJson
import com.safin.sidekick.data.SideKickPreferences
import com.safin.sidekick.sync.LanConnectionState
import com.safin.sidekick.sync.LanSyncClient
import com.safin.sidekick.sync.MirroredNotification
import com.safin.sidekick.sync.SideKickNotificationListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Calendar
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class AutomationEngine(
    private val context: Context,
    private val dao: SideKickDao,
    private val prefs: SideKickPreferences,
    private val syncClient: LanSyncClient
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tickerJob: Job? = null
    private var lastBattery: Int? = null
    private var lastCharging: Boolean? = null
    private val cooldowns = ConcurrentHashMap<String, Long>()

    fun start() {
        if (tickerJob?.isActive == true) return
        tickerJob = scope.launch {
            while (isActive) {
                runCatching { evaluateTimeAndBatteryTriggers() }
                delay(30_000L)
            }
        }
    }

    fun stop() {
        tickerJob?.cancel()
        tickerJob = null
    }

    private fun canFire(ruleId: String, cooldownMs: Long = 60_000L): Boolean {
        val now = System.currentTimeMillis()
        val prev = cooldowns[ruleId]
        if (prev != null && now - prev < cooldownMs) return false
        cooldowns[ruleId] = now
        return true
    }

    private fun shouldRunLocally(rule: AutomationEntity): Boolean {
        if (!rule.enabled) return false
        return when (rule.target.lowercase()) {
            "phone" -> true
            "both" -> syncClient.state.value.connectionState != LanConnectionState.LAN
            else -> false
        }
    }

    private fun readBattery(): Pair<Int?, Boolean> {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else null
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        return pct to charging
    }

    private suspend fun evaluateTimeAndBatteryTriggers() {
        val rules = dao.listAutomationsOnce().filter { shouldRunLocally(it) }
        if (rules.isEmpty()) return

        val cal = Calendar.getInstance()
        val hhmm = "%02d:%02d".format(cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE))
        val nowMs = System.currentTimeMillis()
        val (batPct, isCharging) = readBattery()
        val prevBat = lastBattery
        val prevChg = lastCharging
        lastBattery = batPct
        lastCharging = isCharging

        for (rule in rules) {
            val cfg = runCatching { SideKickJson.parseToJsonElement(rule.triggerConfigJson).jsonObject }.getOrNull()
            when (rule.triggerType) {
                "schedule_daily" -> {
                    val schedTime = cfg?.get("time")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    if (schedTime == hhmm && canFire(rule.id, 65_000L)) {
                        executeLocally(rule, "Scheduled $hhmm")
                    }
                }

                "delay_minutes" -> {
                    if (rule.runCount == 0) {
                        val mins = (cfg?.get("minutes")?.jsonPrimitive?.intOrNull ?: 1).coerceAtLeast(1)
                        if (nowMs >= rule.createdTs + mins * 60_000L) {
                            dao.upsertAutomation(rule.copy(enabled = false))
                            executeLocally(rule, "After $mins min delay")
                        }
                    }
                }

                "interval_minutes" -> {
                    val mins = (cfg?.get("minutes")?.jsonPrimitive?.intOrNull ?: 30).coerceAtLeast(1)
                    val anchor = rule.lastRunTs ?: rule.createdTs
                    if (nowMs - anchor >= mins * 60_000L) {
                        executeLocally(rule, "Every $mins min")
                    }
                }

                "battery_below" -> {
                    if (batPct != null) {
                        val thr = cfg?.get("percent")?.jsonPrimitive?.intOrNull
                            ?: cfg?.get("threshold")?.jsonPrimitive?.intOrNull ?: 20
                        val crossed = (prevBat != null && prevBat > thr && batPct <= thr)
                        if (crossed && canFire(rule.id)) {
                            executeLocally(rule, "Battery dropped to $batPct%")
                        }
                    }
                }

                "battery_above" -> {
                    if (batPct != null) {
                        val thr = cfg?.get("percent")?.jsonPrimitive?.intOrNull
                            ?: cfg?.get("threshold")?.jsonPrimitive?.intOrNull ?: 90
                        val crossed = (prevBat != null && prevBat < thr && batPct >= thr)
                        if (crossed && canFire(rule.id)) {
                            executeLocally(rule, "Battery reached $batPct%")
                        }
                    }
                }

                "charging_started" -> {
                    if (prevChg == false && isCharging && canFire(rule.id)) {
                        executeLocally(rule, "Charging started")
                    }
                }
            }
        }
    }

    fun onNotificationPosted(notif: MirroredNotification) {
        scope.launch {
            val rules = dao.listAutomationsOnce().filter {
                shouldRunLocally(it) && it.triggerType == "notification_match"
            }
            if (rules.isEmpty()) return@launch
            val appText = "${notif.appName} ${notif.packageName}".lowercase()
            val bodyText = "${notif.title} ${notif.text} ${notif.subText}".lowercase()

            for (rule in rules) {
                val cfg = runCatching { SideKickJson.parseToJsonElement(rule.triggerConfigJson).jsonObject }.getOrNull()
                val appFilter = cfg?.get("app")?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
                val contains = (cfg?.get("contains")?.jsonPrimitive?.contentOrNull
                    ?: cfg?.get("keyword")?.jsonPrimitive?.contentOrNull)?.trim()?.lowercase().orEmpty()
                if (appFilter.isBlank() && contains.isBlank()) continue
                if (appFilter.isNotBlank() && !appText.contains(appFilter)) continue
                if (contains.isNotBlank() && !bodyText.contains(contains)) continue
                if (!canFire(rule.id)) continue
                executeLocally(rule, "Notification matched (${notif.appName})")
            }
        }
    }

    suspend fun executeLocally(rule: AutomationEntity, reason: String) {
        val now = System.currentTimeMillis()
        dao.upsertAutomation(rule.copy(lastRunTs = now, runCount = rule.runCount + 1))

        val storedSteps: List<JsonObject> = runCatching {
            SideKickJson.parseToJsonElement(rule.actionStepsJson).jsonArray
                .mapNotNull { runCatching { it.jsonObject }.getOrNull() }
                .filter { it["action"]?.jsonPrimitive?.contentOrNull !in setOf("create_automation", "run_automation", "manage_automation") }
        }.getOrDefault(emptyList())

        val cfg = prefs.configFlow.first()
        val plan = if (storedSteps.isNotEmpty()) {
            ActionPlanDto(
                planId = UUID.randomUUID().toString().take(8),
                aiTier = AiTier.LOCAL_RULE.name,
                spokenReply = "Ran automation: ${rule.name}",
                requiresConfirmation = false,
                confidence = 0.95,
                steps = storedSteps
            )
        } else if (rule.actionCommand.isNotBlank()) {
            val routed = AndroidInferenceRouter.route(
                context,
                cfg,
                rule.actionCommand,
                RouterContext(notifications = SideKickNotificationListener.listActive().take(8))
            )
            routed.plan.copy(
                steps = routed.plan.steps.filter {
                    it["action"]?.jsonPrimitive?.contentOrNull !in setOf("create_automation", "run_automation", "manage_automation")
                }
            )
        } else return

        val outcome = ActionExecutor.execute(
            context = context,
            dao = dao,
            config = cfg,
            plan = plan,
            onPcControl = { cmd, v -> syncClient.sendPcControl(cmd, v); "Sent PC command: $cmd" },
            onOpenPcApp = { app, url -> syncClient.openPcApp(app, url); "Opened on PC: ${app.ifBlank { url }}" }
        )

        dao.upsertActivity(
            ActivityEntity(
                id = UUID.randomUUID().toString(),
                ts = now,
                source = "automation",
                transcript = "Automation: ${rule.name}",
                status = "completed",
                aiTier = plan.aiTier,
                spokenReply = plan.spokenReply,
                stepsSummary = (listOf(reason) + outcome.logs).joinToString(" · "),
                planJson = null,
                requiresConfirmation = false,
                dryRun = false
            )
        )
    }
}
