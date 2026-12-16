package com.marinov.openfei.ui.chat

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.marinov.openfei.core.CoreChatConversation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Estado global do chat: primeiro plano, conversa aberta e não lidas.
 * Usado para (a) suprimir notificação da conversa que está na tela e
 * (b) acender a bolinha de não lidas no ícone da topbar.
 */
object ChatPresence {

    private var startedActivities = 0

    @Volatile var isForeground: Boolean = false; private set
    @Volatile var activeConversationId: Long = 0L; private set
    @Volatile var activePeerId: Long = 0L; private set

    private val counts = LinkedHashMap<Long, Long>()
    private val _unread = MutableStateFlow(0)
    val unread: StateFlow<Int> = _unread

    fun install(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                startedActivities++
                isForeground = true
            }
            override fun onActivityStopped(activity: Activity) {
                startedActivities = (startedActivities - 1).coerceAtLeast(0)
                if (startedActivities == 0) isForeground = false
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    fun enterConversation(conversationId: Long, peerId: Long) {
        activeConversationId = conversationId
        activePeerId = peerId
    }

    fun leaveConversation() {
        activeConversationId = 0L
        activePeerId = 0L
    }

    /** Notificação deve ser ignorada: conversa aberta + app em primeiro plano. */
    fun suppressNotification(conversationId: Long, peerId: Long): Boolean {
        if (!isForeground) return false
        if (conversationId > 0L && conversationId == activeConversationId) return true
        return peerId > 0L && peerId == activePeerId
    }

    @Synchronized
    fun publishUnread(conversations: List<CoreChatConversation>) {
        counts.clear()
        conversations.forEach { if (it.id > 0L && it.unreadCount > 0L) counts[it.id] = it.unreadCount }
        _unread.value = counts.values.sum().toInt()
    }

    @Synchronized
    fun markRead(conversationId: Long) {
        if (counts.remove(conversationId) != null) _unread.value = counts.values.sum().toInt()
    }
}