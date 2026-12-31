package com.safin.sidekick.actions

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Rect
import android.os.Bundle
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.safin.sidekick.ai.AndroidInferenceRouter
import com.safin.sidekick.data.PairingConfig
import kotlinx.coroutines.delay

data class IndexedUiElement(
    val index: Int,
    val node: AccessibilityNodeInfo,
    val summary: String
)

data class ScreenSnapshot(
    val packageName: String,
    val elements: List<IndexedUiElement>,
    val promptText: String
)

class SideKickAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // On-demand screen inspection is triggered when executing commands.
    }

    override fun onInterrupt() {
        cancelRequested = true
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (instance === this) instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun captureScreenSnapshot(context: Context): ScreenSnapshot {
        val root = rootInActiveWindow ?: return ScreenSnapshot("", emptyList(), "(empty screen)")
        val pkg = root.packageName?.toString().orEmpty()
        val dm = context.resources.displayMetrics
        val w = dm.widthPixels.coerceAtLeast(1)
        val h = dm.heightPixels.coerceAtLeast(1)

        val rawNodes = mutableListOf<AccessibilityNodeInfo>()
        collectNodes(root, maxNodes = 320) { node ->
            rawNodes += node
        }

        val elements = mutableListOf<IndexedUiElement>()
        val lines = mutableListOf<String>()
        val rect = Rect()

        for (node in rawNodes) {
            if (elements.size >= 75) break
            node.getBoundsInScreen(rect)
            if (rect.width() <= 0 || rect.height() <= 0) continue
            if (rect.bottom < 0 || rect.top > h || rect.right < 0 || rect.left > w) continue

            val cls = node.className?.toString()?.substringAfterLast('.').orEmpty()
            val text = node.text?.toString()?.trim()?.replace("\n", " ")?.take(70).orEmpty()
            val desc = node.contentDescription?.toString()?.trim()?.replace("\n", " ")?.take(70).orEmpty()
            val hint = node.hintText?.toString()?.trim()?.replace("\n", " ")?.take(50).orEmpty()
            val idShort = node.viewIdResourceName?.substringAfterLast("/")?.take(40).orEmpty()
            val isEditable = cls.contains("EditText", ignoreCase = true) || node.isEditable
            val isClickable = node.isClickable
            val isScrollable = node.isScrollable

            val meaningful = isEditable || text.isNotEmpty() || desc.isNotEmpty() ||
                (isClickable && idShort.isNotEmpty()) || isScrollable
            if (!meaningful) continue

            val cy = (rect.top + rect.bottom) / 2
            val cx = (rect.left + rect.right) / 2
            val vPos = when {
                cy < h * 0.22 -> "top"
                cy > h * 0.82 -> "bottom"
                else -> "mid"
            }
            val hPos = when {
                cx < w * 0.35 -> "-left"
                cx > w * 0.65 -> "-right"
                else -> ""
            }
            val flags = buildList {
                if (isEditable) add("editable")
                if (node.isFocused) add("focused")
                if (isClickable) add("clickable")
                if (isScrollable) add("scrollable")
            }.joinToString(",")

            val parts = buildList {
                add(if (cls.isNotEmpty()) cls else "View")
                if (flags.isNotEmpty()) add("($flags)")
                add("$vPos$hPos")
                if (text.isNotEmpty()) add("text=\"$text\"")
                if (desc.isNotEmpty()) add("desc=\"$desc\"")
                if (hint.isNotEmpty()) add("hint=\"$hint\"")
                if (idShort.isNotEmpty()) add("id=$idShort")
            }
            val summary = parts.joinToString(" ")
            val idx = elements.size
            elements += IndexedUiElement(idx, node, summary)
            lines += "[$idx] $summary"
        }

        val prompt = if (lines.isEmpty()) "(no readable elements on $pkg)" else "App: $pkg\n" + lines.joinToString("\n")
        return ScreenSnapshot(pkg, elements, prompt)
    }

    private fun performSwipe(context: Context, direction: String): Boolean {
        val dm = context.resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        val (x1, y1, x2, y2) = when (direction.lowercase()) {
            "left" -> listOf(w * 0.86f, h * 0.50f, w * 0.14f, h * 0.50f)
            "right" -> listOf(w * 0.14f, h * 0.50f, w * 0.86f, h * 0.50f)
            "up" -> listOf(w * 0.50f, h * 0.72f, w * 0.50f, h * 0.28f)
            "down" -> listOf(w * 0.50f, h * 0.30f, w * 0.50f, h * 0.74f)
            else -> return false
        }
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 260L)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatchGesture(gesture, null, null)
    }

    suspend fun runScreenAgent(
        context: Context,
        config: PairingConfig,
        packageName: String?,
        goal: String,
        maxSteps: Int = 10
    ): String? {
        cancelRequested = false
        if (!packageName.isNullOrBlank()) {
            val launch = context.packageManager.getLaunchIntentForPackage(packageName)
                ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                ?: return "Could not launch app ($packageName)"
            if (runCatching { context.startActivity(launch) }.isFailure) {
                return "Could not launch app ($packageName)"
            }
            var ready = false
            repeat(14) {
                if (cancelRequested) return "Automation aborted by Kill Switch"
                if (rootInActiveWindow?.packageName?.toString() == packageName) {
                    ready = true
                    return@repeat
                }
                delay(250)
            }
            if (ready) delay(550)
        }

        val history = mutableListOf<String>()
        var anyLlmDecision = false
        for (stepNum in 1..maxSteps) {
            if (cancelRequested) return "Automation aborted by Kill Switch"
            val snapshot = captureScreenSnapshot(context)
            val decision = AndroidInferenceRouter.decideNextScreenAction(
                config = config,
                goal = goal,
                screenSnapshotText = snapshot.promptText,
                stepHistory = history
            )
            if (decision == null) {
                return if (!anyLlmDecision) null else "Screen agent paused (AI unreachable). Check screen."
            }
            anyLlmDecision = true

            when (decision.op) {
                "done" -> return decision.summary.ifBlank { "Done: $goal" }
                "fail" -> return decision.summary.ifBlank { "Could not complete '$goal' on screen." }
                "tap" -> {
                    val target = decision.node?.let { snapshot.elements.getOrNull(it) }
                    if (target != null) {
                        clickNodeOrAncestor(target.node)
                        history += "Step $stepNum: tapped [${target.index}] (${decision.reason})"
                    } else {
                        history += "Step $stepNum: tap invalid node (${decision.reason})"
                    }
                    delay(950)
                }
                "type" -> {
                    val target = decision.node?.let { snapshot.elements.getOrNull(it) }
                        ?: snapshot.elements.firstOrNull { it.summary.contains("EditText") }
                    if (target != null) {
                        setNodeText(context, target.node, decision.text)
                        history += "Step $stepNum: typed '${decision.text}' into [${target.index}] (${decision.reason})"
                    } else {
                        history += "Step $stepNum: no input box found for type"
                    }
                    delay(700)
                }
                "scroll" -> {
                    val swipeDir = if (decision.direction == "up") "down" else "up"
                    performSwipe(context, swipeDir)
                    history += "Step $stepNum: scrolled ${decision.direction.ifBlank { "down" }} (${decision.reason})"
                    delay(850)
                }
                "swipe" -> {
                    val dir = decision.direction.ifBlank { "left" }
                    performSwipe(context, dir)
                    history += "Step $stepNum: swiped $dir (${decision.reason})"
                    delay(900)
                }
                "back" -> {
                    performGlobalAction(GLOBAL_ACTION_BACK)
                    history += "Step $stepNum: pressed back (${decision.reason})"
                    delay(700)
                }
                "wait" -> {
                    history += "Step $stepNum: waited (${decision.reason})"
                    delay(1000)
                }
            }
        }
        return "Reached max steps on screen — check phone to finish."
    }

    suspend fun automateAppMessage(
        context: Context,
        config: PairingConfig,
        appName: String,
        packageName: String,
        recipient: String,
        message: String,
        autoSend: Boolean
    ): String {
        cancelRequested = false
        val sendClause = if (autoSend) "and tap Send" else "and stop before tapping Send"
        val goal = "In $appName, open the Chats/Direct/Messages inbox first, check the RECENT CHATS list for '$recipient' BEFORE searching (only scroll or use the top in-inbox chat search bar if '$recipient' is not visible), open their chat, type '$message' into the message box, $sendClause."

        // 1. Primary: AI screen-reading agent (reads what's actually on screen).
        val aiResult = runScreenAgent(context, config, packageName, goal, maxSteps = 10)
        if (aiResult != null) return aiResult

        // 2. Offline fallback (no LLM reachable): recent-chats-first heuristic.
        return automateAppMessageOfflineFallback(context, appName, packageName, recipient, message, autoSend)
    }

    private suspend fun automateAppMessageOfflineFallback(
        context: Context,
        appName: String,
        packageName: String,
        recipient: String,
        message: String,
        autoSend: Boolean
    ): String {
        val dm = context.resources.displayMetrics
        val h = dm.heightPixels
        val launch = context.packageManager.getLaunchIntentForPackage(packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            ?: return "Could not launch $appName"
        if (runCatching { context.startActivity(launch) }.isFailure) return "Could not launch $appName"

        repeat(14) {
            if (cancelRequested) return "Automation aborted by Kill Switch"
            if (rootInActiveWindow?.packageName?.toString() == packageName) return@repeat
            delay(250)
        }
        delay(600)
        if (cancelRequested) return "Automation aborted by Kill Switch"

        // On Instagram: tap top-right DM/Messages/Direct/Messenger icon OR swipe left into DMs.
        if (packageName == "com.instagram.android") {
            val dmBtn = findFirstNode(rootInActiveWindow) { node ->
                val r = Rect()
                node.getBoundsInScreen(r)
                val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
                val id = node.viewIdResourceName?.lowercase().orEmpty()
                r.top < h * 0.20 &&
                    (desc.contains("message") || desc.contains("direct") || desc.contains("messenger") || id.contains("direct")) &&
                    (node.isClickable || hasClickableAncestor(node))
            }
            if (dmBtn != null) {
                clickNodeOrAncestor(dmBtn)
            } else {
                performSwipe(context, "left")
            }
            delay(1200)
            if (cancelRequested) return "Automation aborted by Kill Switch"
        }

        val recipientLower = recipient.trim().lowercase()
        fun findRecipientInRecentChats(): AccessibilityNodeInfo? =
            findFirstNode(rootInActiveWindow) { node ->
                val cls = node.className?.toString().orEmpty()
                if (cls.contains("EditText", ignoreCase = true)) return@findFirstNode false
                val r = Rect()
                node.getBoundsInScreen(r)
                if (r.top < h * 0.10 || r.bottom > h * 0.92) return@findFirstNode false
                val tLow = node.text?.toString()?.trim()?.lowercase().orEmpty()
                val dLow = node.contentDescription?.toString()?.trim()?.lowercase().orEmpty()
                if (tLow == "search" || dLow == "search") return@findFirstNode false
                (tLow.contains(recipientLower) || dLow.contains(recipientLower)) &&
                    (node.isClickable || hasClickableAncestor(node))
            }

        // First: check visible recent chats!
        var chatNode = findRecipientInRecentChats()
        if (chatNode == null) {
            performSwipe(context, "up")
            delay(850)
            chatNode = findRecipientInRecentChats()
        }

        // Only if still not found in recent chats, use the TOP-HALF in-inbox search bar (never bottom Explore bar).
        if (chatNode == null) {
            val topSearch = findFirstNode(rootInActiveWindow) { node ->
                val r = Rect()
                node.getBoundsInScreen(r)
                if (r.top > h * 0.35) return@findFirstNode false
                val text = node.text?.toString()?.lowercase().orEmpty()
                val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
                val id = node.viewIdResourceName?.lowercase().orEmpty()
                (text.contains("search") || desc.contains("search") || id.contains("search")) &&
                    (node.isClickable || hasClickableAncestor(node))
            }
            if (topSearch != null) {
                clickNodeOrAncestor(topSearch)
                delay(700)
                val input = findFirstNode(rootInActiveWindow) { node ->
                    node.className?.toString().orEmpty().contains("EditText", ignoreCase = true)
                }
                if (input != null && setNodeText(context, input, recipient)) {
                    delay(1400)
                    chatNode = findRecipientInRecentChats()
                }
            }
        }

        if (chatNode == null) {
            return "Opened $appName — could not find '$recipient' in recent chats or search. Message copied to clipboard."
        }
        clickNodeOrAncestor(chatNode)
        delay(1200)
        if (cancelRequested) return "Automation aborted by Kill Switch"

        val composer = findComposerNode(rootInActiveWindow, h)
            ?: return "Opened chat with $recipient in $appName — could not find message box. Message copied to clipboard."
        if (!setNodeText(context, composer, message)) {
            return "Opened chat with $recipient in $appName — paste from clipboard to send."
        }
        if (!autoSend) return "Typed \"$message\" for $recipient in $appName — tap Send"

        delay(450)
        val sendBtn = findFirstNode(rootInActiveWindow) { node ->
            val combined = "${node.text} ${node.contentDescription} ${node.viewIdResourceName}".lowercase()
            val excluded = combined.contains("voice") || combined.contains("audio") ||
                combined.contains("sticker") || combined.contains("emoji") || combined.contains("like")
            combined.contains("send") && !excluded && (node.isClickable || hasClickableAncestor(node))
        }
        return if (sendBtn != null && clickNodeOrAncestor(sendBtn)) {
            "Sent \"$message\" to $recipient on $appName"
        } else {
            "Typed \"$message\" for $recipient in $appName — tap Send"
        }
    }

    fun lockScreenNow(): Boolean {
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            runCatching { performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN) }.getOrDefault(false)
        } else {
            false
        }
    }

    suspend fun automateTapFirstResult(packageName: String, query: String): String {
        cancelRequested = false
        delay(1600)
        if (cancelRequested) return "Automation aborted by Kill Switch"
        val root = rootInActiveWindow ?: return "Opened search for '$query'"
        if (root.packageName?.toString() != packageName) return "Opened search for '$query'"

        val qLower = query.trim().lowercase()
        val firstMatch = findFirstNode(root) { node ->
            val cls = node.className?.toString().orEmpty()
            if (cls.contains("EditText", ignoreCase = true)) return@findFirstNode false
            val t = node.text?.toString()?.lowercase().orEmpty()
            val d = node.contentDescription?.toString()?.lowercase().orEmpty()
            val rect = Rect()
            node.getBoundsInScreen(rect)
            rect.top > 250 && (t.contains(qLower) || d.contains(qLower)) &&
                (node.isClickable || hasClickableAncestor(node))
        }
        return if (firstMatch != null && clickNodeOrAncestor(firstMatch)) {
            "Playing first result for '$query'"
        } else {
            "Showing results for '$query'"
        }
    }

    private fun findComposerNode(root: AccessibilityNodeInfo?, displayHeight: Int): AccessibilityNodeInfo? {
        if (root == null) return null
        val edits = mutableListOf<AccessibilityNodeInfo>()
        collectNodes(root) { node ->
            if (node.className?.toString().orEmpty().contains("EditText", ignoreCase = true)) {
                edits += node
            }
        }
        if (edits.isEmpty()) return null
        return edits.firstOrNull { node ->
            val c = "${node.hintText} ${node.contentDescription} ${node.viewIdResourceName}".lowercase()
            c.contains("message") || c.contains("type") || c.contains("write") ||
                c.contains("aa") || c.contains("entry") || c.contains("composer")
        } ?: edits.maxByOrNull { node ->
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.bottom > displayHeight / 2) rect.bottom else rect.top
        }
    }

    private fun setNodeText(context: Context, node: AccessibilityNodeInfo, text: String): Boolean {
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            return true
        }
        return runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("SideKick", text))
            node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }.getOrDefault(false)
    }

    private fun hasClickableAncestor(node: AccessibilityNodeInfo): Boolean {
        var cur = node.parent
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur.isClickable) return true
            cur = cur.parent
            depth++
        }
        return false
    }

    private fun clickNodeOrAncestor(node: AccessibilityNodeInfo): Boolean {
        var cur: AccessibilityNodeInfo? = node
        var depth = 0
        while (cur != null && depth < 6) {
            if (cur.isClickable && cur.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                return true
            }
            cur = cur.parent
            depth++
        }
        return false
    }

    private fun findFirstNode(
        root: AccessibilityNodeInfo?,
        predicate: (AccessibilityNodeInfo) -> Boolean
    ): AccessibilityNodeInfo? {
        if (root == null) return null
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < 400) {
            val node = queue.removeFirst()
            visited++
            if (runCatching { predicate(node) }.getOrDefault(false)) return node
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
        return null
    }

    private fun collectNodes(
        root: AccessibilityNodeInfo,
        maxNodes: Int = 400,
        onNode: (AccessibilityNodeInfo) -> Unit
    ) {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < maxNodes) {
            val node = queue.removeFirst()
            visited++
            runCatching { onNode(node) }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { queue.add(it) }
            }
        }
    }

    companion object {
        @Volatile
        var instance: SideKickAccessibilityService? = null
            private set

        @Volatile
        private var cancelRequested: Boolean = false

        fun cancelCurrentAutomation() {
            cancelRequested = true
        }

        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ).orEmpty()
            val fullName = "${context.packageName}/${SideKickAccessibilityService::class.java.name}"
            val shortName = "${context.packageName}/.actions.SideKickAccessibilityService"
            return enabled.contains(fullName, ignoreCase = true) ||
                enabled.contains(shortName, ignoreCase = true)
        }
    }
}
