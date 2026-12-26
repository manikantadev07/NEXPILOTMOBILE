package com.example.control

import com.example.data.AgentAction
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SensitiveActionGuardTest {

    private fun whatsappTree(
        recipient: String = "Rahul",
        draft: String = "Running 5 mins late",
        withSendButton: Boolean = true,
    ): JSONObject {
        val nodes = JSONArray().apply {
            put(
                JSONObject()
                    .put("node_id", "n_contact")
                    .put("resourceId", "com.whatsapp:id/conversation_contact_name")
                    .put("text", recipient)
                    .put("editable", false)
                    .put("bounds", JSONObject().put("left", 140).put("top", 120).put("right", 600).put("bottom", 190))
            )
            put(
                JSONObject()
                    .put("node_id", "n_input")
                    .put("resourceId", "com.whatsapp:id/entry")
                    .put("text", draft)
                    .put("editable", true)
                    .put("bounds", JSONObject().put("left", 80).put("top", 2100).put("right", 850).put("bottom", 2210))
            )
            if (withSendButton) {
                put(
                    JSONObject()
                        .put("node_id", "n_send")
                        .put("resourceId", "com.whatsapp:id/send")
                        .put("contentDescription", "Send")
                        .put("clickable", true)
                        .put("bounds", JSONObject().put("left", 900).put("top", 2100).put("right", 1040).put("bottom", 2210))
                )
            }
        }
        return JSONObject()
            .put("packageName", "com.whatsapp")
            .put("nodeCount", nodes.length())
            .put("nodes", nodes)
    }

    @Test
    fun `blocks automation on password or otp screens`() {
        val otpTree = JSONObject()
            .put("packageName", "com.bank.app")
            .put(
                "nodes",
                JSONArray().put(
                    JSONObject()
                        .put("node_id", "n1")
                        .put("password", true)
                        .put("hint", "Enter OTP")
                        .put("editable", true)
                )
            )

        val outcome = SensitiveActionGuard.evaluate(
            currentPackage = "com.bank.app",
            uiTree = otpTree,
            action = AgentAction.Type(text = "123456", reason = "enter otp"),
            recentTypedText = null,
            approvedKeys = emptySet(),
        )
        assertTrue(outcome is SafetyCheckOutcome.PauseForSecurityScreen)
    }

    @Test
    fun `requires approval for whatsapp send and binds approval to recipient and message`() {
        val tree = whatsappTree(recipient = "Rahul", draft = "Hello bro")
        val sendTap = AgentAction.Tap(x = 970f, y = 2150f, nodeId = "n_send", reason = "Tap send")

        val first = SensitiveActionGuard.evaluate(
            currentPackage = "com.whatsapp",
            uiTree = tree,
            action = sendTap,
            recentTypedText = "Hello bro",
            approvedKeys = emptySet(),
        )
        assertTrue(first is SafetyCheckOutcome.RequireApproval)
        val req = first as SafetyCheckOutcome.RequireApproval
        assertEquals("Rahul", req.recipient)
        assertEquals("Hello bro", req.messageText)

        // Exact same package + recipient + message is allowed once approved
        val afterApprove = SensitiveActionGuard.evaluate(
            currentPackage = "com.whatsapp",
            uiTree = tree,
            action = sendTap,
            recentTypedText = "Hello bro",
            approvedKeys = setOf(req.bindingKey),
        )
        assertEquals(SafetyCheckOutcome.Allow, afterApprove)

        // Different recipient invalidates approval
        val changedRecipient = SensitiveActionGuard.evaluate(
            currentPackage = "com.whatsapp",
            uiTree = whatsappTree(recipient = "Priya", draft = "Hello bro"),
            action = sendTap,
            recentTypedText = "Hello bro",
            approvedKeys = setOf(req.bindingKey),
        )
        assertTrue(changedRecipient is SafetyCheckOutcome.RequireApproval)
        assertNotEquals(req.bindingKey, (changedRecipient as SafetyCheckOutcome.RequireApproval).bindingKey)

        // Different message invalidates approval
        val changedMessage = SensitiveActionGuard.evaluate(
            currentPackage = "com.whatsapp",
            uiTree = whatsappTree(recipient = "Rahul", draft = "Send 5000 rupees"),
            action = sendTap,
            recentTypedText = "Send 5000 rupees",
            approvedKeys = setOf(req.bindingKey),
        )
        assertTrue(changedMessage is SafetyCheckOutcome.RequireApproval)
    }

    @Test
    fun `requires approval before destructive delete tap`() {
        val filesTree = JSONObject()
            .put("packageName", "com.google.android.apps.nbu.files")
            .put(
                "nodes",
                JSONArray().put(
                    JSONObject()
                        .put("node_id", "n_del")
                        .put("text", "Delete forever")
                        .put("clickable", true)
                        .put("bounds", JSONObject().put("left", 100).put("top", 500).put("right", 500).put("bottom", 600))
                )
            )

        val res = SensitiveActionGuard.evaluate(
            currentPackage = "com.google.android.apps.nbu.files",
            uiTree = filesTree,
            action = AgentAction.Tap(x = 300f, y = 550f, nodeId = "n_del", reason = "Tap delete"),
            recentTypedText = null,
            approvedKeys = emptySet(),
        )
        assertTrue(res is SafetyCheckOutcome.RequireApproval)
    }
}
