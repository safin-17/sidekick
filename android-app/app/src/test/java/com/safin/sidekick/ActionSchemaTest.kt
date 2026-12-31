package com.safin.sidekick

import com.safin.sidekick.data.ActionPlanDto
import com.safin.sidekick.data.AiTier
import com.safin.sidekick.data.PairingQrPayload
import com.safin.sidekick.data.SideKickJson
import com.safin.sidekick.data.TimelineEventDto
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionSchemaTest {
    @Test
    fun parseValidPairingQrPayload() {
        val raw = """{"v":1,"host":"192.168.1.42","port":8765,"token":"0123456789abcdef0123456789abcdef","device":"Safin RTX Laptop"}"""
        val parsed = PairingQrPayload.parse(raw)
        assertNotNull(parsed)
        assertEquals("192.168.1.42", parsed!!.host)
        assertEquals(8765, parsed.port)
        assertEquals("Safin RTX Laptop", parsed.device)
    }

    @Test
    fun rejectShortPairingToken() {
        val raw = """{"v":1,"host":"192.168.1.42","port":8765,"token":"short","device":"PC"}"""
        assertNull(PairingQrPayload.parse(raw))
    }

    @Test
    fun roundTripActionPlanJson() {
        val raw = """
            {
              "schema_version": "1.0",
              "plan_id": "plan-123",
              "ai_tier": "LAPTOP",
              "spoken_reply": "Drafting SMS to Rafi",
              "requires_confirmation": true,
              "confidence": 0.92,
              "steps": [
                {"action": "find_contact", "query": "Rafi"},
                {"action": "draft_sms", "recipient_query": "Rafi", "body": "I'll be late"}
              ]
            }
        """.trimIndent()
        val plan = SideKickJson.decodeFromString<ActionPlanDto>(raw)
        assertEquals("plan-123", plan.planId)
        assertEquals(2, plan.steps.size)
        assertTrue(plan.requiresConfirmation)
        assertEquals(AiTier.LAPTOP, AiTier.fromRaw(plan.aiTier))
    }

    @Test
    fun serializeTimelineEventDto() {
        val dto = TimelineEventDto(
            id = "evt-1",
            ts = 1797861000000L,
            source = "phone",
            transcript = "Set timer for 5 minutes",
            status = "completed",
            aiTier = AiTier.LOCAL_RULE.name,
            spokenReply = "Timer set."
        )
        val encoded = SideKickJson.encodeToString(dto)
        val decoded = SideKickJson.decodeFromString<TimelineEventDto>(encoded)
        assertEquals(dto.id, decoded.id)
        assertEquals(dto.transcript, decoded.transcript)
        assertEquals(AiTier.LOCAL_RULE.name, decoded.aiTier)
    }

    @Test
    fun parseLocalRuleAlarmDotAndPm() {
        val plan = com.safin.sidekick.ai.AndroidInferenceRouter.parseLocalRule("set an alarm for 7.30 pm")
        assertNotNull(plan)
        val step = plan!!.steps.first()
        assertEquals("create_alarm", step["action"]?.toString()?.trim('"'))
        assertEquals("19", step["hour"]?.toString())
        assertEquals("30", step["minute"]?.toString())
    }

    @Test
    fun parseLocalRuleMessengerMessage() {
        val plan = com.safin.sidekick.ai.AndroidInferenceRouter.parseLocalRule("text buritoo on messenger and say hi")
        assertNotNull(plan)
        org.junit.Assert.assertFalse(plan!!.requiresConfirmation)
        val step = plan.steps.first()
        assertEquals("send_app_message", step["action"]?.toString()?.trim('"'))
        assertEquals("Messenger", step["app_name"]?.toString()?.trim('"'))
        assertEquals("buritoo", step["recipient"]?.toString()?.trim('"'))
        assertEquals("hi", step["message"]?.toString()?.trim('"'))
    }
}
