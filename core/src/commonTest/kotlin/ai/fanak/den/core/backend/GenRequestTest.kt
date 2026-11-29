package ai.fanak.den.core.backend

import kotlin.test.Test
import kotlin.test.assertEquals

class GenRequestTest {
    @Test
    fun onlyTurningReasoningOffIsAFeature() {
        val hi = listOf(ChatMessage(Role.USER, "hi"))
        assertEquals(setOf(Features.NO_REASONING), GenRequest(hi, reasoning = false).features)
        assertEquals(emptySet(), GenRequest(hi, reasoning = true).features)
        assertEquals(emptySet(), GenRequest(hi).features)
    }
}
