package com.cognitech.mindflow.data.remote

import com.cognitech.mindflow.BuildConfig
import com.cognitech.mindflow.data.local.SessionManager
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNamingStrategy
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Response
import retrofit2.Retrofit
import java.util.concurrent.TimeUnit

/**
 * Composition root de la capa de red. Se inicializa una vez desde [com.cognitech.mindflow.MindFlowApplication]
 * con el [SessionManager] de la app, para que el interceptor pueda adjuntar el JWT a cada request.
 *
 * Los bodies se serializan/deserializan a mano con [json] (ver [toJsonBody]/[parseBody]) en vez de un
 * Converter.Factory de terceros: para el puñado de endpoints que hoy consume el frontend es más simple
 * y evita depender de una librería externa.
 */
object ApiClient {

    @OptIn(ExperimentalSerializationApi::class)
    private val json = Json { ignoreUnknownKeys = true; namingStrategy = JsonNamingStrategy.SnakeCase }
    private val jsonMediaType = "application/json".toMediaType()

    private lateinit var sessionManager: SessionManager

    private val _sessionExpired = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    /** Emite cuando el backend rechaza el JWT (401): la sesión ya se cerró, la UI debe ir al login. */
    val sessionExpired: SharedFlow<Unit> = _sessionExpired

    fun init(sessionManager: SessionManager) {
        this.sessionManager = sessionManager
    }

    private val okHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            // El default de OkHttp (10s) cortaba la respuesta del chat antes de que llegara: el
            // backend reintenta ante un 503 de Gemini y una respuesta real a veces tarda bastante
            // más de 10s. Con el timeout corto, la app caía al fallback local, pareciendo
            // "genérica" aunque el backend sí terminaba generando una respuesta real.
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val token = if (::sessionManager.isInitialized) sessionManager.authToken else null
                val request = chain.request().newBuilder().apply {
                    token?.let { addHeader("Authorization", "Bearer $it") }
                }.build()
                val response = chain.proceed(request)
                // Un 401 con token enviado = token vencido o invalidado: cerrar sesión y avisar a la UI.
                // (Un 401 de sign-in no lleva token, así que no entra aquí.)
                if (response.code == 401 && token != null) {
                    sessionManager.logout()
                    _sessionExpired.tryEmit(Unit)
                }
                response
            }
            .addInterceptor(
                HttpLoggingInterceptor().apply {
                    level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BODY else HttpLoggingInterceptor.Level.NONE
                }
            )
            .build()
    }

    private val retrofit: Retrofit by lazy {
        Retrofit.Builder()
            .baseUrl(BuildConfig.API_BASE_URL)
            .client(okHttpClient)
            .build()
    }

    val authApi: AuthApi by lazy { retrofit.create(AuthApi::class.java) }
    val journalApi: JournalApi by lazy { retrofit.create(JournalApi::class.java) }
    val subscriptionApi: SubscriptionApi by lazy { retrofit.create(SubscriptionApi::class.java) }
    val chatApi: ChatApi by lazy { retrofit.create(ChatApi::class.java) }
    val aiInsightsApi: AiInsightsApi by lazy { retrofit.create(AiInsightsApi::class.java) }

    fun <T> toJsonBody(strategy: SerializationStrategy<T>, value: T): RequestBody =
        json.encodeToString(strategy, value).toRequestBody(jsonMediaType)

    fun <T> parseBody(strategy: DeserializationStrategy<T>, body: ResponseBody): T =
        json.decodeFromString(strategy, body.string())

    /**
     * Extrae el mensaje legible del body de error. El backend usa `{error}`, `{message}`,
     * ProblemDetails (`detail`/`title`) y errores de validación (`errors: {Campo: [mensaje]}`).
     */
    fun errorMessage(response: Response<*>): String? {
        val raw = response.errorBody()?.string() ?: return null
        return runCatching {
            val obj = json.parseToJsonElement(raw).jsonObject
            obj["errors"]?.jsonObject?.values?.firstOrNull()?.jsonArray?.firstOrNull()?.jsonPrimitive?.contentOrNull
                ?: listOf("error", "message", "detail", "title").firstNotNullOfOrNull { obj[it]?.jsonPrimitive?.contentOrNull }
        }.getOrNull()
    }
}
