package com.example.actions

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ScrollDirection(val displayLabel: String) {
    DOWN("Down"),
    UP("Up")
}

sealed interface WhatsAppAutomationResult {
    data class Sent(val detail: String) : WhatsAppAutomationResult
    data class NeedsManualSend(val reason: String) : WhatsAppAutomationResult
    data class LockedOrBlocked(val reason: String) : WhatsAppAutomationResult
    data class Failed(val reason: String) : WhatsAppAutomationResult
}

/**
 * User-authorized AccessibilityService for MY AI.
 * - `canRetrieveWindowContent="true"` is enabled in XML so MY AI can inspect active screen nodes
 *   and execute explicit user-requested UI actions (click, scroll, text entry, send, navigation).
 * - Never scrapes or collects ambient screen events silently in `onAccessibilityEvent`.
 */
class MyAiAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        activeInstance = this
        _isConnected.value = true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Deliberately no-op: MY AI never scrapes or acts on screen events silently in the background.
    }

    override fun onInterrupt() {
        // No continuous background work to interrupt.
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (activeInstance === this) {
            activeInstance = null
        }
        _isConnected.value = false
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        if (activeInstance === this) {
            activeInstance = null
        }
        _isConnected.value = false
        super.onDestroy()
    }

    companion object {
        private const val MAX_TRAVERSAL_NODES = 300

        private val WHATSAPP_ENTRY_IDS = listOf(
            "com.whatsapp:id/entry",
            "com.whatsapp.w4b:id/entry"
        )
        private val WHATSAPP_SEND_IDS = listOf(
            "com.whatsapp:id/send",
            "com.whatsapp.w4b:id/send"
        )
        private val WHATSAPP_SEARCH_BUTTON_IDS = listOf(
            "com.whatsapp:id/menuitem_search",
            "com.whatsapp.w4b:id/menuitem_search"
        )
        private val WHATSAPP_SEARCH_INPUT_IDS = listOf(
            "com.whatsapp:id/search_src_text",
            "com.whatsapp.w4b:id/search_src_text"
        )
        private val WHATSAPP_CHAT_ROW_CONTACT_IDS = listOf(
            "com.whatsapp:id/conversations_row_contact_name",
            "com.whatsapp.w4b:id/conversations_row_contact_name",
            "com.whatsapp:id/contactpicker_row_name",
            "com.whatsapp.w4b:id/contactpicker_row_name"
        )

        private val _isConnected = MutableStateFlow(false)
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        @Volatile
        private var activeInstance: MyAiAccessibilityService? = null

        fun isServiceReady(): Boolean = activeInstance != null && _isConnected.value

        fun getActivePackageName(): String? {
            return activeInstance?.rootInActiveWindow?.packageName?.toString()
        }

        fun performConfirmedGlobalAction(globalActionId: Int): Boolean {
            val service = activeInstance ?: return false
            return service.performGlobalAction(globalActionId)
        }

        fun readActiveScreenSummary(maxLines: Int = 35): Result<String> {
            val service = activeInstance
                ?: return Result.failure(
                    IllegalStateException("MY AI Accessibility Service is not connected. Enable it in Android Accessibility Settings first.")
                )
            val root = service.rootInActiveWindow
                ?: return Result.failure(
                    IllegalStateException("No active screen window is currently readable.")
                )

            val packageName = root.packageName?.toString().orEmpty()
            val lines = LinkedHashSet<String>()
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0

            while (queue.isNotEmpty() && visited < MAX_TRAVERSAL_NODES && lines.size < maxLines) {
                val node = queue.removeFirst()
                visited++

                if (node.isVisibleToUser) {
                    val label = extractNodeLabel(node)
                    if (label.isNotEmpty()) {
                        val tag = when {
                            node.isEditable -> " [Input]"
                            node.isClickable -> " [Clickable]"
                            else -> ""
                        }
                        lines.add("• $label$tag")
                    }
                }

                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { child ->
                        queue.addLast(child)
                    }
                }
            }

            return if (lines.isEmpty()) {
                Result.success("Active screen (${packageName.ifBlank { "unknown" }}) had no readable visible text.")
            } else {
                val header = if (packageName.isNotBlank()) {
                    "Active screen ($packageName):"
                } else {
                    "Active screen:"
                }
                Result.success("$header\n${lines.joinToString("\n")}")
            }
        }

        fun performConfirmedClickByLabel(targetLabel: String): Result<String> {
            val query = targetLabel.trim()
            if (query.isEmpty()) {
                return Result.failure(IllegalArgumentException("No button or label name was specified."))
            }
            val service = activeInstance
                ?: return Result.failure(
                    IllegalStateException("MY AI Accessibility Service is not connected. Enable it in Android Accessibility Settings first.")
                )
            val root = service.rootInActiveWindow
                ?: return Result.failure(
                    IllegalStateException("No active screen window is available.")
                )

            val candidates = mutableListOf<Pair<AccessibilityNodeInfo, String>>()
            traverseVisibleNodes(root) { node ->
                val label = extractNodeLabel(node)
                if (label.isNotEmpty()) {
                    candidates.add(node to label)
                }
            }

            val bestIndex = findBestMatchingLabelIndex(candidates.map { it.second }, query)
            if (bestIndex < 0) {
                return Result.failure(
                    IllegalStateException("Could not find a visible item matching \"$query\" on the current screen.")
                )
            }

            val (matchedNode, matchedLabel) = candidates[bestIndex]
            return if (clickSelfOrAncestor(matchedNode)) {
                Result.success("Tapped \"$matchedLabel\"")
            } else {
                Result.failure(
                    IllegalStateException("Found \"$matchedLabel\", but it does not accept Accessibility click actions.")
                )
            }
        }

        fun enterTextInEditableField(
            text: String,
            candidateViewIds: List<String> = emptyList()
        ): Result<String> {
            val service = activeInstance
                ?: return Result.failure(IllegalStateException("Accessibility service not connected."))
            val root = service.rootInActiveWindow
                ?: return Result.failure(IllegalStateException("No active window available."))

            var targetNode: AccessibilityNodeInfo? = null
            if (candidateViewIds.isNotEmpty()) {
                for (id in candidateViewIds) {
                    val found = root.findAccessibilityNodeInfosByViewId(id)
                        ?.firstOrNull { it.isVisibleToUser && it.isEditable }
                    if (found != null) {
                        targetNode = found
                        break
                    }
                }
            }
            if (targetNode == null) {
                traverseVisibleNodes(root) { node ->
                    if (targetNode == null && node.isEditable) {
                        targetNode = node
                    }
                }
            }
            val editable = targetNode
                ?: return Result.failure(IllegalStateException("No editable text field found on screen."))

            editable.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
            }
            val ok = editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
            return if (ok) {
                Result.success("Entered text into field.")
            } else {
                Result.failure(IllegalStateException("Unable to set text in the active input field."))
            }
        }

        fun clickNodeByViewIdOrLabel(
            viewIds: List<String>,
            labels: List<String> = emptyList()
        ): Result<String> {
            val service = activeInstance
                ?: return Result.failure(IllegalStateException("Accessibility service not connected."))
            val root = service.rootInActiveWindow
                ?: return Result.failure(IllegalStateException("No active window available."))

            for (id in viewIds) {
                val node = root.findAccessibilityNodeInfosByViewId(id)
                    ?.firstOrNull { it.isVisibleToUser }
                if (node != null && clickSelfOrAncestor(node)) {
                    return Result.success("Clicked view $id")
                }
            }
            for (label in labels) {
                val result = performConfirmedClickByLabel(label)
                if (result.isSuccess) return result
            }
            return Result.failure(IllegalStateException("Matching UI control not visible."))
        }

        /**
         * Drives the WhatsApp UI safely once WhatsApp has been launched for an authorized user command.
         * Never claims [WhatsAppAutomationResult.Sent] unless Send was actually triggered and verified.
         */
        suspend fun automateWhatsAppSend(
            contactName: String,
            messageText: String,
            targetPackages: Set<String> = setOf("com.whatsapp", "com.whatsapp.w4b"),
            allowAutoSend: Boolean = true
        ): WhatsAppAutomationResult {
            val service = activeInstance
                ?: return WhatsAppAutomationResult.NeedsManualSend("MY AI Accessibility Service is disabled.")

            // Wait up to ~6.5s for WhatsApp window to surface
            var activeRoot: AccessibilityNodeInfo? = null
            repeat(18) {
                val root = service.rootInActiveWindow
                val pkg = root?.packageName?.toString().orEmpty()
                if (pkg in targetPackages) {
                    activeRoot = root
                    return@repeat
                }
                delay(350L)
            }

            var root = activeRoot
                ?: return WhatsAppAutomationResult.NeedsManualSend(
                    "WhatsApp did not open in foreground yet — please switch to WhatsApp and tap Send."
                )

            // Check if WhatsApp is locked by fingerprint/app-lock
            if (detectAppLockPrompt(root)) {
                return WhatsAppAutomationResult.LockedOrBlocked(
                    "WhatsApp is locked and requires your fingerprint/PIN authentication before sending."
                )
            }

            // If we opened the WhatsApp home screen instead of the chat composer, search & open the contact chat
            var entryNode = findFirstVisibleNodeByIds(root, WHATSAPP_ENTRY_IDS)
            if (entryNode == null && contactName.isNotBlank()) {
                val searched = tryOpenWhatsAppChatViaSearch(service, contactName, targetPackages)
                if (searched) {
                    delay(500L)
                    root = service.rootInActiveWindow ?: root
                    entryNode = findFirstVisibleNodeByIds(root, WHATSAPP_ENTRY_IDS)
                }
            }

            if (entryNode == null) {
                return WhatsAppAutomationResult.NeedsManualSend(
                    "WhatsApp opened, but the chat message box wasn't automatically reachable. Select \"$contactName\" and tap Send."
                )
            }

            // Ensure messageText is populated in composer
            val currentText = entryNode.text?.toString()?.trim().orEmpty()
            if (currentText.isBlank() || !currentText.equals(messageText.trim(), ignoreCase = false)) {
                val setRes = enterTextInEditableField(messageText, WHATSAPP_ENTRY_IDS)
                if (setRes.isFailure) {
                    return WhatsAppAutomationResult.NeedsManualSend(
                        "Opened WhatsApp chat for $contactName, but could not type message automatically."
                    )
                }
                delay(350L)
            }

            if (!allowAutoSend) {
                return WhatsAppAutomationResult.NeedsManualSend(
                    "Prepared your WhatsApp message for $contactName — tap Send in WhatsApp to confirm."
                )
            }

            // Click Send button and verify message input cleared
            val clickRes = clickNodeByViewIdOrLabel(
                viewIds = WHATSAPP_SEND_IDS,
                labels = listOf("Send", "بھیجیں", "Send message")
            )
            if (clickRes.isFailure) {
                return WhatsAppAutomationResult.NeedsManualSend(
                    "Message typed in $contactName's WhatsApp chat — please tap Send manually."
                )
            }

            delay(650L)
            val afterRoot = service.rootInActiveWindow
            val afterPkg = afterRoot?.packageName?.toString().orEmpty()
            if (afterPkg in targetPackages) {
                val afterEntry = findFirstVisibleNodeByIds(afterRoot, WHATSAPP_ENTRY_IDS)
                val remaining = afterEntry?.text?.toString()?.trim().orEmpty()
                if (remaining == messageText.trim()) {
                    return WhatsAppAutomationResult.NeedsManualSend(
                        "Send button did not clear the message text — please tap Send in WhatsApp."
                    )
                }
            }

            return WhatsAppAutomationResult.Sent(
                "Sent WhatsApp message to $contactName: \"$messageText\""
            )
        }

        private suspend fun tryOpenWhatsAppChatViaSearch(
            service: MyAiAccessibilityService,
            contactName: String,
            targetPackages: Set<String>
        ): Boolean {
            val clickedSearch = clickNodeByViewIdOrLabel(
                viewIds = WHATSAPP_SEARCH_BUTTON_IDS,
                labels = listOf("Search", "تلاش")
            )
            if (clickedSearch.isFailure) return false

            delay(450L)
            val typed = enterTextInEditableField(contactName, WHATSAPP_SEARCH_INPUT_IDS)
            if (typed.isFailure) return false

            delay(650L)
            val root = service.rootInActiveWindow ?: return false
            if (root.packageName?.toString() !in targetPackages) return false

            for (rowId in WHATSAPP_CHAT_ROW_CONTACT_IDS) {
                val rowMatches = root.findAccessibilityNodeInfosByViewId(rowId).orEmpty()
                    .filter { it.isVisibleToUser }
                val best = rowMatches.firstOrNull {
                    extractNodeLabel(it).equals(contactName, ignoreCase = true)
                } ?: rowMatches.firstOrNull {
                    extractNodeLabel(it).contains(contactName, ignoreCase = true)
                }
                if (best != null && clickSelfOrAncestor(best)) {
                    return true
                }
            }

            val fallback = performConfirmedClickByLabel(contactName)
            return fallback.isSuccess
        }

        private fun detectAppLockPrompt(root: AccessibilityNodeInfo): Boolean {
            var locked = false
            traverseVisibleNodes(root) { node ->
                if (!locked) {
                    val text = extractNodeLabel(node).lowercase()
                    if (text.contains("whatsapp locked") ||
                        text.contains("unlock whatsapp") ||
                        text.contains("touch the fingerprint sensor")
                    ) {
                        locked = true
                    }
                }
            }
            return locked
        }

        private fun findFirstVisibleNodeByIds(
            root: AccessibilityNodeInfo?,
            ids: List<String>
        ): AccessibilityNodeInfo? {
            if (root == null) return null
            for (id in ids) {
                val match = root.findAccessibilityNodeInfosByViewId(id)
                    ?.firstOrNull { it.isVisibleToUser }
                if (match != null) return match
            }
            return null
        }

        private fun clickSelfOrAncestor(node: AccessibilityNodeInfo): Boolean {
            var clickableTarget: AccessibilityNodeInfo? = node
            var depth = 0
            while (clickableTarget != null && !clickableTarget.isClickable && depth < 6) {
                clickableTarget = clickableTarget.parent
                depth++
            }
            val target = clickableTarget?.takeIf { it.isClickable } ?: node
            return target.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }

        private inline fun traverseVisibleNodes(
            root: AccessibilityNodeInfo,
            onNode: (AccessibilityNodeInfo) -> Unit
        ) {
            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0
            while (queue.isNotEmpty() && visited < MAX_TRAVERSAL_NODES) {
                val node = queue.removeFirst()
                visited++
                if (node.isVisibleToUser) {
                    onNode(node)
                }
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { queue.addLast(it) }
                }
            }
        }

        fun performConfirmedScroll(direction: ScrollDirection): Result<String> {
            val service = activeInstance
                ?: return Result.failure(
                    IllegalStateException("MY AI Accessibility Service is not connected. Enable it in Android Accessibility Settings first.")
                )
            val root = service.rootInActiveWindow
                ?: return Result.failure(
                    IllegalStateException("No active screen window is available.")
                )

            val scrollAction = when (direction) {
                ScrollDirection.DOWN -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                ScrollDirection.UP -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            }

            val queue = ArrayDeque<AccessibilityNodeInfo>()
            queue.add(root)
            var visited = 0

            while (queue.isNotEmpty() && visited < MAX_TRAVERSAL_NODES) {
                val node = queue.removeFirst()
                visited++
                if (node.isVisibleToUser && node.isScrollable) {
                    if (node.performAction(scrollAction)) {
                        return Result.success("Scrolled ${direction.displayLabel.lowercase()}")
                    }
                }
                for (i in 0 until node.childCount) {
                    node.getChild(i)?.let { child -> queue.addLast(child) }
                }
            }

            return Result.failure(
                IllegalStateException("No scrollable view found on the active screen for scrolling ${direction.displayLabel.lowercase()}.")
            )
        }

        private fun extractNodeLabel(node: AccessibilityNodeInfo): String {
            val text = node.text?.toString()?.trim().orEmpty()
            if (text.isNotEmpty()) return text
            return node.contentDescription?.toString()?.trim().orEmpty()
        }

        internal fun findBestMatchingLabelIndex(labels: List<String>, query: String): Int {
            val q = query.trim().lowercase()
            if (q.isEmpty()) return -1

            // 1. Exact case-insensitive match
            labels.indexOfFirst { it.trim().equals(q, ignoreCase = true) }
                .takeIf { it >= 0 }?.let { return it }

            // 2. Prefix match
            labels.indexOfFirst { it.trim().lowercase().startsWith(q) }
                .takeIf { it >= 0 }?.let { return it }

            // 3. Substring match
            labels.indexOfFirst { it.trim().lowercase().contains(q) }
                .takeIf { it >= 0 }?.let { return it }

            return -1
        }
    }
}
