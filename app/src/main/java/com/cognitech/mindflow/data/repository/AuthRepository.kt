package com.cognitech.mindflow.data.repository

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.cognitech.mindflow.data.local.MindFlowDatabase
import com.cognitech.mindflow.data.local.MindFlowDatabase.Companion.TABLE_USERS
import com.cognitech.mindflow.data.local.SessionManager
import com.cognitech.mindflow.data.model.User
import com.cognitech.mindflow.data.remote.ApiClient
import com.cognitech.mindflow.data.remote.CheckoutSessionResponse
import com.cognitech.mindflow.data.remote.ChangePlanRequest
import com.cognitech.mindflow.data.remote.SubscriptionResponse
import com.cognitech.mindflow.data.remote.dto.AuthenticatedUserResponse
import com.cognitech.mindflow.data.remote.dto.GoogleAuthRequest
import com.cognitech.mindflow.data.remote.dto.SignInRequest
import com.cognitech.mindflow.data.remote.dto.SignUpRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import kotlin.coroutines.cancellation.CancellationException
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * El inicio de sesión / registro ahora vive en el backend (IAM) — es la fuente de verdad de
 * identidad y la que emite el JWT. La tabla local `users` queda como caché offline del perfil
 * (lo que permite a Journal/Habits, que siguen siendo 100% locales por ahora, seguir operando
 * sin red). Sincronizar Journal/Habits con el backend queda pendiente para un paso posterior.
 */
class AuthRepository(
    private val database: MindFlowDatabase,
    val session: SessionManager,
    private val habitRepository: HabitRepository,
) {

    suspend fun signUp(name: String, email: String, password: String): Result<User> =
        withContext(Dispatchers.IO) {
            try {
                val trimmedEmail = email.trim().lowercase()
                val signUpBody = ApiClient.toJsonBody(
                    SignUpRequest.serializer(), SignUpRequest(trimmedEmail, password, name.trim())
                )
                val signUpResponse = ApiClient.authApi.signUp(signUpBody)
                if (!signUpResponse.isSuccessful) {
                    return@withContext Result.failure(
                        AuthException(ApiClient.errorMessage(signUpResponse) ?: "No se pudo crear la cuenta")
                    )
                }

                // El backend no emite un JWT en /sign-up; se inicia sesión justo después para obtenerlo.
                val signInBody = ApiClient.toJsonBody(SignInRequest.serializer(), SignInRequest(trimmedEmail, password))
                val signInResponse = ApiClient.authApi.signIn(signInBody)
                val signInBodyResult = signInResponse.body()
                if (!signInResponse.isSuccessful || signInBodyResult == null) {
                    return@withContext Result.failure(
                        AuthException("Cuenta creada, pero no se pudo iniciar sesión automáticamente.")
                    )
                }
                val auth = ApiClient.parseBody(AuthenticatedUserResponse.serializer(), signInBodyResult)

                val userId = auth.id.toLong()
                cacheUser(userId, auth.email, password, name.trim())
                habitRepository.seedDefaults(userId)
                session.login(userId, auth.token)
                Result.success(findById(userId)!!)
            } catch (e: IOException) {
                Result.failure(AuthException("No se pudo conectar con el servidor. Verifica tu conexión."))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // p. ej. SerializationException si el servidor responde algo inesperado
                Result.failure(AuthException("No se pudo completar la solicitud. Intenta de nuevo."))
            }
        }

    suspend fun signIn(email: String, password: String): Result<User> =
        withContext(Dispatchers.IO) {
            try {
                val trimmedEmail = email.trim().lowercase()
                val body = ApiClient.toJsonBody(SignInRequest.serializer(), SignInRequest(trimmedEmail, password))
                val response = ApiClient.authApi.signIn(body)
                val responseBody = response.body()
                if (!response.isSuccessful || responseBody == null) {
                    return@withContext Result.failure(
                        AuthException(ApiClient.errorMessage(response) ?: "Correo o contraseña incorrectos")
                    )
                }
                val auth = ApiClient.parseBody(AuthenticatedUserResponse.serializer(), responseBody)

                val userId = auth.id.toLong()
                val isNewLocalAccount = findById(userId) == null
                cacheUser(userId, auth.email, password)
                if (isNewLocalAccount) habitRepository.seedDefaults(userId)
                session.login(userId, auth.token)
                Result.success(findById(userId)!!)
            } catch (e: IOException) {
                Result.failure(AuthException("No se pudo conectar con el servidor. Verifica tu conexión."))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // p. ej. SerializationException si el servidor responde algo inesperado
                Result.failure(AuthException("No se pudo completar la solicitud. Intenta de nuevo."))
            }
        }

    /** Intercambia el ID token emitido por Google por el JWT propio de MindFlow. */
    suspend fun signInWithGoogle(credential: String): Result<User> = withContext(Dispatchers.IO) {
        try {
            val body = ApiClient.toJsonBody(GoogleAuthRequest.serializer(), GoogleAuthRequest(credential))
            val response = ApiClient.authApi.googleAuth(body)
            val responseBody = response.body()
            if (!response.isSuccessful || responseBody == null) {
                return@withContext Result.failure(
                    AuthException(ApiClient.errorMessage(response) ?: "No se pudo iniciar sesión con Google")
                )
            }

            val auth = ApiClient.parseBody(AuthenticatedUserResponse.serializer(), responseBody)
            val userId = auth.id.toLong()
            val isNewLocalAccount = findById(userId) == null
            // Google nunca entrega una contraseña: se guarda una marca local no reutilizable.
            cacheUser(userId, auth.email, "google:$userId")
            if (isNewLocalAccount) habitRepository.seedDefaults(userId)
            session.login(userId, auth.token)
            Result.success(findById(userId)!!)
        } catch (e: IOException) {
            Result.failure(AuthException("No se pudo conectar con el servidor. Verifica tu conexión."))
        } catch (e: Exception) {
            Result.failure(AuthException("No se pudo iniciar sesión con Google."))
        }
    }

    suspend fun currentUser(): User? = withContext(Dispatchers.IO) {
        session.currentUserId?.let(::findById)
    }

    suspend fun updateProfile(userId: Long, name: String, occupation: String, timezone: String) =
        withContext(Dispatchers.IO) {
            val values = ContentValues().apply {
                put("name", name.trim())
                put("occupation", occupation.trim())
                put("timezone", timezone.trim())
            }
            database.writableDatabase.update(TABLE_USERS, values, "id = ?", arrayOf(userId.toString()))
        }

    /** Crea una sesión Checkout de prueba. El backend, nunca la app, usa la clave secreta Stripe. */
    suspend fun createCheckout(): Result<String> = withContext(Dispatchers.IO) {
        try {
            val response = ApiClient.subscriptionApi.createCheckout()
            val body = response.body()
            if (!response.isSuccessful || body == null) {
                return@withContext Result.failure(
                    AuthException(ApiClient.errorMessage(response) ?: "No se pudo iniciar el pago de prueba")
                )
            }
            val checkout = ApiClient.parseBody(CheckoutSessionResponse.serializer(), body)
            if (checkout.checkoutUrl.isBlank()) {
                Result.failure(AuthException("Stripe no devolvió una URL de Checkout"))
            } else {
                Result.success(checkout.checkoutUrl)
            }
        } catch (e: IOException) {
            Result.failure(AuthException("No se pudo conectar con el servidor."))
        } catch (e: Exception) {
            Result.failure(AuthException("No se pudo iniciar Checkout."))
        }
    }

    /**
     * Baja a Freemium. El servidor cancela la suscripción de pago si existe y responde con el plan
     * vigente; después se sincroniza el plan local desde la suscripción confirmada.
     */
    suspend fun downgradeToFreemium(): Result<User?> = withContext(Dispatchers.IO) {
        try {
            val response = ApiClient.subscriptionApi.changePlan(
                ApiClient.toJsonBody(ChangePlanRequest.serializer(), ChangePlanRequest("freemium"))
            )
            if (!response.isSuccessful) {
                return@withContext Result.failure(
                    AuthException(ApiClient.errorMessage(response) ?: "No se pudo cambiar el plan")
                )
            }
            refreshSubscription()
        } catch (e: IOException) {
            Result.failure(AuthException("No se pudo conectar con el servidor."))
        } catch (e: Exception) {
            Result.failure(AuthException("No se pudo cambiar el plan."))
        }
    }

    /** Sincroniza el plan local únicamente desde la suscripción confirmada por el backend. */
    suspend fun refreshSubscription(): Result<User?> = withContext(Dispatchers.IO) {
        val userId = session.currentUserId ?: return@withContext Result.success(null)
        try {
            val response = ApiClient.subscriptionApi.getMine()
            val body = response.body()
            if (!response.isSuccessful || body == null) {
                return@withContext Result.failure(
                    AuthException(ApiClient.errorMessage(response) ?: "No se pudo actualizar la suscripción")
                )
            }
            val subscription = ApiClient.parseBody(SubscriptionResponse.serializer(), body)
            val localPlan = if (subscription.plan.equals("premium", ignoreCase = true)) {
                User.PLAN_PREMIUM
            } else {
                User.PLAN_FREEMIUM
            }
            database.writableDatabase.update(
                TABLE_USERS,
                ContentValues().apply { put("plan", localPlan) },
                "id = ?",
                arrayOf(userId.toString()),
            )
            Result.success(findById(userId))
        } catch (e: IOException) {
            Result.failure(AuthException("No se pudo conectar con el servidor."))
        } catch (e: Exception) {
            Result.failure(AuthException("No se pudo actualizar la suscripción."))
        }
    }

    /**
     * Borra la cuenta en el backend (que elimina el diario cifrado, hábitos, chat, suscripción y
     * tickets) y solo entonces limpia el caché local y la sesión. Si el servidor no confirma, la
     * cuenta local se conserva y se devuelve el error para mostrarlo.
     * Una sesión puramente local (sin JWT) solo borra el caché.
     */
    suspend fun deleteAccount(userId: Long): Result<Unit> = withContext(Dispatchers.IO) {
        if (session.authToken != null) {
            try {
                val response = ApiClient.authApi.deleteAccount()
                // 401/404: la cuenta ya no existe en el servidor; se puede limpiar lo local.
                if (!response.isSuccessful && response.code() != 401 && response.code() != 404) {
                    return@withContext Result.failure(
                        AuthException(ApiClient.errorMessage(response) ?: "No se pudo eliminar la cuenta. Intenta de nuevo.")
                    )
                }
            } catch (e: IOException) {
                return@withContext Result.failure(
                    AuthException("No se pudo conectar con el servidor. La cuenta no se eliminó.")
                )
            }
        }
        database.writableDatabase.delete(TABLE_USERS, "id = ?", arrayOf(userId.toString()))
        session.logout()
        Result.success(Unit)
    }

    fun isLoggedIn(): Boolean = session.currentUserId != null

    fun logout() = session.logout()

    /** Upsert del perfil remoto en el caché local (tabla `users`), preservando campos solo-locales existentes. */
    private fun cacheUser(id: Long, email: String, password: String, name: String? = null) {
        val existing = findById(id)
        val values = ContentValues().apply {
            put("id", id)
            put("email", email)
            put("name", name ?: existing?.name ?: email.substringBefore("@"))
            put("password_hash", hashPassword(password))
            put("occupation", existing?.occupation ?: "")
            put("timezone", existing?.timezone ?: "GMT-5 (Lima, Perú)")
            put("plan", existing?.plan ?: User.PLAN_PREMIUM)
            put("created_at", existing?.createdAt ?: System.currentTimeMillis())
        }
        database.writableDatabase.insertWithOnConflict(TABLE_USERS, null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    private fun findById(id: Long): User? = database.readableDatabase.query(
        TABLE_USERS,
        arrayOf("id", "email", "name", "occupation", "timezone", "plan", "created_at"),
        "id = ?", arrayOf(id.toString()), null, null, null,
    ).use { if (it.moveToFirst()) it.toUser() else null }

    private fun Cursor.toUser() = User(
        id = getLong(0),
        email = getString(1),
        name = getString(2),
        occupation = getString(3),
        timezone = getString(4),
        plan = getString(5),
        createdAt = getLong(6),
    )

    // salt:hash en hex con SHA-256. Mirror local de la contraseña para el caché offline;
    // la validación real ahora ocurre en el backend (BCrypt) en cada sign-in.
    private fun hashPassword(password: String): String {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return salt.toHex() + ":" + sha256(salt + password.toByteArray()).toHex()
    }

    private fun sha256(bytes: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
}

class AuthException(message: String) : Exception(message)
