package com.example.control

import com.example.data.AgentAction
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

sealed interface SafetyCheckOutcome {
    data object Allow : SafetyCheckOutcome
    data class PauseForSecurityScreen(val userMessage: String) : SafetyCheckOutcome
    data class RequireApproval(
        val prompt: String,
        val bindingKey: String,
        val recipient: String?,
        val messageText: String?,
    ) : SafetyCheckOutcome
}

/**
 * Deterministic client-side approval and security guardrail:
 * - Prevents automating password, PIN, or OTP verification fields.
 * - Forces explicit confirmation before sending WhatsApp/Gmail/SMS messages, initiating
 *   sensitive calls/UPI payments, or deleting/uninstalling user items.
 * - Binds every approval to the exact `(packageName, recipient, messageText)` tuple so any
 *   change in recipient or message automatically re-prompts for approval.
 */
object SensitiveActionGuard {

    private val MESSAGING_PACKAGES = setOf(
        "com.whatsapp",
        "com.whatsapp.w4b",
        "com.google.android.gm",
        "com.google.android.apps.messaging",
        "com.samsung.android.messaging",
        "com.android.mms",
        "org.telegram.messenger",
    )

    private val PAYMENT_PACKAGES = setOf(
        "com.phonepe.app",
        "com.google.android.apps.nbu.paisa.user",
        "net.one97.paytm",
        "in.org.npci.upiapp",
    )

    private val DIALER_PACKAGES = setOf(
        "com.google.android.dialer",
        "com.samsung.android.dialer",
        "com.android.dialer",
    )

    private val SEND_ACTION_KEYWORDS = listOf(
        "send", "send message", "send email", "send sms", "reply",
        "పంపు", "పంపించు", "भेजें",
    )

    private val PAY_ACTION_KEYWORDS = listOf(
        "pay", "pay now", "proceed to pay", "send money", "transfer", "confirm payment", "upi",
    )

    private val DESTRUCTIVE_KEYWORDS = listOf(
        "delete", "delete for everyone", "delete forever", "remove", "erase", "uninstall", "clear all",
    )

    private val CALL_ACTION_KEYWORDS = listOf(
        "call", "voice call", "video call", "dial",
    )

    fun buildApprovalBindingKey(
        packageName: String,
        recipient: String?,
        messageText: String?,
        fallbackPrompt: String = "",
    ): String {
        val normPkg = packageName.trim().lowercase(Locale.ROOT)
        val normRecip = recipient.orEmpty().trim().lowercase(Locale.ROOT)
        val normMsg = messageText.orEmpty().trim().lowercase(Locale.ROOT)
        return if (normRecip.isNotEmpty() || normMsg.isNotEmpty()) {
            "$normPkg|$normRecip|$normMsg"
        } else {
            "$normPkg|prompt|${fallbackPrompt.trim().lowercase(Locale.ROOT)}"
        }
    }

    fun hasPasswordOrOtpScreen(uiTree: JSONObject): Boolean {
        val nodes = uiTree.optJSONArray("nodes") ?: return false
        for (i in 0 until nodes.length()) {
            val n = nodes.optJSONObject(i) ?: continue
            if (n.optBoolean("password", false)) return true
            val combined = buildString {
                append(n.optString("text")).append(' ')
                append(n.optString("hint")).append(' ')
                append(n.optString("contentDescription")).append(' ')
                append(n.optString("resourceId"))
            }.lowercase(Locale.ROOT)
            if (
                combined.contains("enter otp") ||
                combined.contains("enter pin") ||
                combined.contains("upi pin") ||
                combined.contains("one time password") ||
                combined.contains("captcha")
            ) {
                return true
            }
        }
        return false
    }

    /**
     * Detects whether the currently visible screen is a login/sign-in screen so NexPilot
     * can safely offer Android Autofill / user-completed authentication handoff without
     * ever reading, storing, logging, or transmitting credentials.
     */
    fun isLoginScreen(uiTree: JSONObject): Boolean {
        val nodes = uiTree.optJSONArray("nodes") ?: return false
        var hasLoginLabel = false
        var hasCredentialField = false
        for (i in 0 until nodes.length()) {
            val n = nodes.optJSONObject(i) ?: continue
            if (n.optBoolean("password", false)) {
                hasCredentialField = true
            }
            val combined = buildString {
                append(n.optString("text")).append(' ')
                append(n.optString("hint")).append(' ')
                append(n.optString("contentDescription")).append(' ')
                append(n.optString("resourceId"))
            }.lowercase(Locale.ROOT)
            if (
                combined.contains("log in") ||
                combined.contains("login") ||
                combined.contains("sign in") ||
                combined.contains("signin") ||
                combined.contains("continue with google") ||
                combined.contains("forgot password") ||
                combined.contains("లాగిన్") ||
                combined.contains("लॉगिन")
            ) {
                hasLoginLabel = true
            }
            if (n.optBoolean("editable", false) && (
                    combined.contains("email") ||
                        combined.contains("phone") ||
                        combined.contains("username") ||
                        combined.contains("password") ||
                        combined.contains("otp")
                    )
            ) {
                hasCredentialField = true
            }
        }
        return hasLoginLabel || (hasCredentialField && hasPasswordOrOtpScreen(uiTree))
    }

    fun evaluate(
        currentPackage: String,
        uiTree: JSONObject,
        action: AgentAction,
        recentTypedText: String?,
        approvedKeys: Set<String>,
    ): SafetyCheckOutcome {
        val pkg = currentPackage.trim().lowercase(Locale.ROOT)

        if (action !is AgentAction.Done && action !is AgentAction.ConfirmRequired &&
            action !is AgentAction.Wait && action !is AgentAction.OpenApp &&
            hasPasswordOrOtpScreen(uiTree)
        ) {
            return SafetyCheckOutcome.PauseForSecurityScreen(
                "Please enter your password or verification code directly on the screen."
            )
        }

        val extractedRecipient = extractRecipient(uiTree)
        val extractedMessage = extractComposedMessage(uiTree) ?: recentTypedText

        if (action is AgentAction.ConfirmRequired) {
            val recip = action.recipient ?: extractedRecipient
            val msg = action.messageText ?: extractedMessage
            val key = buildApprovalBindingKey(pkg, recip, msg, action.prompt)
            if (approvedKeys.contains(key)) {
                return SafetyCheckOutcome.Allow
            }
            val displayPrompt = formatConfirmPrompt(action.prompt, recip, msg)
            return SafetyCheckOutcome.RequireApproval(
                prompt = displayPrompt,
                bindingKey = key,
                recipient = recip,
                messageText = msg,
            )
        }

        // Guard Tap / LongPress / Type(submit=true) targeting sensitive actions
        val nodes = uiTree.optJSONArray("nodes") ?: JSONArray()
        val targetNode = when (action) {
            is AgentAction.Tap -> findTargetNode(nodes, action.nodeId, action.x, action.y)
            is AgentAction.LongPress -> findTargetNode(nodes, action.nodeId, action.x, action.y)
            is AgentAction.Type -> if (action.submit) findTargetNode(nodes, action.nodeId, action.x, action.y) else null
            else -> null
        }

        val targetText = buildString {
            append(targetNode?.optString("text").orEmpty()).append(' ')
            append(targetNode?.optString("contentDescription").orEmpty()).append(' ')
            append(targetNode?.optString("resourceId").orEmpty()).append(' ')
            append(action.reason)
        }.lowercase(Locale.ROOT)

        val isSendTap = (action is AgentAction.Tap || (action is AgentAction.Type && action.submit)) &&
            pkg in MESSAGING_PACKAGES &&
            SEND_ACTION_KEYWORDS.any { kw -> targetText.contains(kw) }

        val isPayTap = (action is AgentAction.Tap) &&
            (pkg in PAYMENT_PACKAGES || PAY_ACTION_KEYWORDS.any { kw -> targetText.contains(kw) })

        val isDestructiveTap = (action is AgentAction.Tap || action is AgentAction.LongPress) &&
            DESTRUCTIVE_KEYWORDS.any { kw -> targetText.contains(kw) }

        val isCallTap = (action is AgentAction.Tap) &&
            pkg in DIALER_PACKAGES &&
            CALL_ACTION_KEYWORDS.any { kw -> targetText.contains(kw) }

        if (isSendTap) {
            val messageToVerify = if (action is AgentAction.Type) action.text else extractedMessage
            val key = buildApprovalBindingKey(pkg, extractedRecipient, messageToVerify, "send")
            if (!approvedKeys.contains(key)) {
                val prompt = buildString {
                    append("Send ")
                    if (!messageToVerify.isNullOrBlank()) {
                        append("\"${messageToVerify.take(120)}\" ")
                    } else {
                        append("this message ")
                    }
                    if (!extractedRecipient.isNullOrBlank()) {
                        append("to $extractedRecipient?")
                    } else {
                        append("now?")
                    }
                }
                return SafetyCheckOutcome.RequireApproval(
                    prompt = prompt,
                    bindingKey = key,
                    recipient = extractedRecipient,
                    messageText = messageToVerify,
                )
            }
        }

        if (isPayTap) {
            val key = buildApprovalBindingKey(pkg, extractedRecipient, extractedMessage, "payment")
            if (!approvedKeys.contains(key)) {
                return SafetyCheckOutcome.RequireApproval(
                    prompt = "Approve payment action" +
                        (extractedRecipient?.let { " for $it" } ?: "") + "?",
                    bindingKey = key,
                    recipient = extractedRecipient,
                    messageText = extractedMessage,
                )
            }
        }

        if (isDestructiveTap) {
            val label = targetNode?.optString("text")?.takeIf { it.isNotBlank() } ?: "this item"
            val key = buildApprovalBindingKey(pkg, label, null, "delete")
            if (!approvedKeys.contains(key)) {
                return SafetyCheckOutcome.RequireApproval(
                    prompt = "Confirm destructive action: $label?",
                    bindingKey = key,
                    recipient = label,
                    messageText = null,
                )
            }
        }

        if (isCallTap) {
            val key = buildApprovalBindingKey(pkg, extractedRecipient, null, "call")
            if (!approvedKeys.contains(key)) {
                return SafetyCheckOutcome.RequireApproval(
                    prompt = "Place call" + (extractedRecipient?.let { " to $it" } ?: "") + "?",
                    bindingKey = key,
                    recipient = extractedRecipient,
                    messageText = null,
                )
            }
        }

        return SafetyCheckOutcome.Allow
    }

    private fun formatConfirmPrompt(
        basePrompt: String,
        recipient: String?,
        messageText: String?,
    ): String {
        val parts = mutableListOf(basePrompt.trim())
        if (!recipient.isNullOrBlank() && !basePrompt.contains(recipient, ignoreCase = true)) {
            parts.add("To: $recipient")
        }
        if (!messageText.isNullOrBlank() && !basePrompt.contains(messageText, ignoreCase = true)) {
            parts.add("Message: \"${messageText.take(140)}\"")
        }
        return parts.joinToString("\n").take(360)
    }

    private fun findTargetNode(
        nodes: JSONArray,
        nodeId: String?,
        x: Float?,
        y: Float?,
    ): JSONObject? {
        if (!nodeId.isNullOrBlank()) {
            for (i in 0 until nodes.length()) {
                val n = nodes.optJSONObject(i) ?: continue
                if (n.optString("node_id") == nodeId) return n
            }
        }
        if (x != null && y != null && (x > 0f || y > 0f)) {
            for (i in 0 until nodes.length()) {
                val n = nodes.optJSONObject(i) ?: continue
                val b = n.optJSONObject("bounds") ?: continue
                if (x >= b.optInt("left") && x <= b.optInt("right") &&
                    y >= b.optInt("top") && y <= b.optInt("bottom")
                ) {
                    return n
                }
            }
        }
        return null
    }

    internal fun extractRecipient(uiTree: JSONObject): String? {
        val nodes = uiTree.optJSONArray("nodes") ?: return null
        // Look for toolbar title / contact header near top of screen or known resourceIds
        var topCandidate: Pair<Int, String>? = null
        for (i in 0 until nodes.length()) {
            val n = nodes.optJSONObject(i) ?: continue
            val res = n.optString("resourceId").lowercase(Locale.ROOT)
            val txt = n.optString("text").trim()
            if (txt.isEmpty()) continue
            if (res.contains("contact_name") || res.contains("conversation_contact") || res.contains("to")) {
                return txt.take(100)
            }
            val bounds = n.optJSONObject("bounds")
            val top = bounds?.optInt("top", Int.MAX_VALUE) ?: Int.MAX_VALUE
            if (!n.optBoolean("editable", false) && top in 60..280 && txt.length in 2..60) {
                if (topCandidate == null || top < topCandidate.first) {
                    topCandidate = top to txt
                }
            }
        }
        return topCandidate?.second
    }

    internal fun extractComposedMessage(uiTree: JSONObject): String? {
        val nodes = uiTree.optJSONArray("nodes") ?: return null
        for (i in 0 until nodes.length()) {
            val n = nodes.optJSONObject(i) ?: continue
            if (!n.optBoolean("editable", false)) continue
            val txt = n.optString("text").trim()
            val hint = n.optString("hint").trim()
            if (txt.isNotEmpty() && !txt.equals(hint, ignoreCase = true)) {
                return txt.take(500)
            }
        }
        return null
    }
}
