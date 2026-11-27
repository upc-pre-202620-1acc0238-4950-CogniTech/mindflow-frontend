package com.cognitech.mindflow.infrastructure.adapter

import com.cognitech.mindflow.data.local.SessionManager
import com.cognitech.mindflow.domain.port.SessionPort

class AndroidSessionAdapter(private val source: SessionManager) : SessionPort {
    override fun isLoggedIn() = source.currentUserId != null
    override fun login(userId: Long) = source.login(userId)
    override fun logout() = source.logout()
    override fun currentUserId() = source.currentUserId
}
