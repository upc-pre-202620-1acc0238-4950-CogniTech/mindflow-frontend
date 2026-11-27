package com.cognitech.mindflow.application

import com.cognitech.mindflow.domain.model.*
import com.cognitech.mindflow.domain.port.*

class AuthUseCases(private val users: UserRepository, private val habits: HabitRepository, private val session: SessionPort) {
    // The current SQLite adapter keeps the legacy transaction (user + default habits + session)
    // atomic. Once Room replaces it, this use case owns that orchestration without API changes.
    suspend fun signUp(name: String, email: String, password: String): Result<User> = users.signUp(name, email, password)
    suspend fun signIn(email: String, password: String): Result<User> = users.signIn(email, password)
    suspend fun currentUser() = users.currentUser(); fun isLoggedIn() = session.isLoggedIn(); fun logout() = session.logout()
}

class ChatUseCases(private val chat: ChatResponder) {
    fun welcome() = ChatMessage(WELCOME_MESSAGE, fromUser = false)
    suspend fun reply(text: String) = chat.reply(text)
    private companion object { const val WELCOME_MESSAGE = "Hola, soy MindFlow AI. Estoy aquí para escucharte. ¿Cómo te sientes en este momento?" }
}
