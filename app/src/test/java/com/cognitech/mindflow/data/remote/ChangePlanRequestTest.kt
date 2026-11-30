package com.cognitech.mindflow.data.remote

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/** El cuerpo que se envía a `POST /api/v1/subscriptions/plan` debe ser exactamente `{"plan":"..."}`. */
class ChangePlanRequestTest {

    @Test
    fun `el cuerpo de bajar a freemium es un objeto con el campo plan`() {
        val body = Json.encodeToString(ChangePlanRequest.serializer(), ChangePlanRequest("freemium"))

        assertEquals("""{"plan":"freemium"}""", body)
    }
}
