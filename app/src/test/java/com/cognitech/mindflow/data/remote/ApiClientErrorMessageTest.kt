package com.cognitech.mindflow.data.remote

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import retrofit2.Response

/** El backend responde errores con varias formas; el cliente debe poder leer todas. */
class ApiClientErrorMessageTest {

    private fun error(code: Int, body: String): Response<Any> =
        Response.error(code, body.toResponseBody("application/json".toMediaType()))

    @Test
    fun `lee el campo error`() {
        assertEquals("Correo inválido", ApiClient.errorMessage(error(400, """{"error":"Correo inválido"}""")))
    }

    @Test
    fun `lee el campo message que usan chat y habit-logs`() {
        assertEquals("No encontrada", ApiClient.errorMessage(error(404, """{"message":"No encontrada"}""")))
    }

    @Test
    fun `lee detail de ProblemDetails`() {
        assertEquals(
            "Frecuencia inválida",
            ApiClient.errorMessage(error(400, """{"title":"Bad Request","detail":"Frecuencia inválida"}""")),
        )
    }

    @Test
    fun `lee el primer error de validacion de ASP NET`() {
        val body = """{"title":"One or more validation errors occurred.","errors":{"Content":["Demasiado largo"]}}"""
        assertEquals("Demasiado largo", ApiClient.errorMessage(error(400, body)))
    }

    @Test
    fun `devuelve null si el body no es JSON`() {
        assertNull(ApiClient.errorMessage(error(502, "<html>Bad gateway</html>")))
    }
}
