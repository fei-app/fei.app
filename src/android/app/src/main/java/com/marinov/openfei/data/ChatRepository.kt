package com.marinov.openfei.data

import android.content.Context
import android.text.Html
import android.util.Log
import androidx.core.content.edit
import com.marinov.openfei.background.Notifications
import com.marinov.openfei.cache.ChatCache
import com.marinov.openfei.core.CoreChatConversation
import com.marinov.openfei.core.CoreChatData
import com.marinov.openfei.core.CoreChatMessagesData
import com.marinov.openfei.core.CoreChatOpenData
import com.marinov.openfei.core.CoreChatSendResult
import com.marinov.openfei.core.CoreChatTeacher
import com.marinov.openfei.core.CoreResult
import com.marinov.openfei.core.OpenFeiCore
import com.marinov.openfei.login.CredentialsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Acesso ao chat Moodle. HTTP/parsing pesado ficam no core Rust, fora da Main. */
object ChatRepository {

    private const val TAG = "ChatRepository"
    private const val PREFS_SYNC = "moodle_chat_sync"
    private const val KEY_INITIALIZED = "initialized"
    private const val KEY_OWNER = "owner"
    private const val KEY_MESSAGE_PREFIX = "last_message_"

    suspend fun fetchChats(context: Context): CoreResult<CoreChatData> = withContext(Dispatchers.IO) {
        val (user, pass) = credentials(context)
        OpenFeiCore.fetchChats(user, pass)
    }

    suspend fun fetchMessages(context: Context, conversationId: Long): CoreResult<CoreChatMessagesData> =
        withContext(Dispatchers.IO) {
            val (user, pass) = credentials(context)
            OpenFeiCore.fetchChatMessages(user, pass, conversationId)
        }

    suspend fun fetchTeachers(context: Context): CoreResult<List<CoreChatTeacher>> =
        withContext(Dispatchers.IO) {
            val (user, pass) = credentials(context)
            OpenFeiCore.fetchChatTeachers(user, pass)
        }

    suspend fun openChatWithTeacher(context: Context, teacherId: Long): CoreResult<CoreChatOpenData> =
        withContext(Dispatchers.IO) {
            val (user, pass) = credentials(context)
            OpenFeiCore.openChatWithUser(user, pass, teacherId)
        }

    suspend fun sendMessage(
        context: Context, conversationId: Long, recipientId: Long, message: String
    ): CoreResult<CoreChatSendResult> = withContext(Dispatchers.IO) {
        val (user, pass) = credentials(context)
        OpenFeiCore.sendChatMessage(user, pass, conversationId, recipientId, message)
    }

    suspend fun markRead(context: Context, conversationId: Long): CoreResult<Boolean> =
        withContext(Dispatchers.IO) {
            val (user, pass) = credentials(context)
            OpenFeiCore.markChatRead(user, pass, conversationId)
        }

    /**
     * Sync de notificações no ciclo Moodle. Baseline por CONTA (troca de
     * usuário nunca compara dados de alunos diferentes). Também aquece o
     * ChatCache para a UI abrir instantaneamente.
     * Notificação: título = nome do professor (ou da conversa em grupo),
     * texto = conteúdo da mensagem.
     */
    suspend fun syncNotifications(context: Context) = withContext(Dispatchers.IO) {
        val (user, pass) = credentials(context)
        when (val result = OpenFeiCore.fetchChats(user, pass)) {
            is CoreResult.Error -> Log.w(TAG, "Sync de chats falhou: ${result.message}")
            is CoreResult.Success -> processChatNotifications(context, user, pass, result.data)
        }
    }

    private suspend fun processChatNotifications(
        context: Context, user: String, pass: String, data: CoreChatData
    ) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS_SYNC, Context.MODE_PRIVATE)
        val owner = Integer.toHexString(user.trim().lowercase().hashCode())
        if (prefs.getString(KEY_OWNER, null) != owner) prefs.edit { clear() }
        val initialSync = !prefs.getBoolean(KEY_INITIALIZED, false)
        val updates = prefs.edit()

        // Aquece o cache da UI com a lista mais recente.
        runCatching { ChatCache.saveChats(context, data.userId, data.conversations) }

        for (conversation in data.conversations) {
            if (conversation.id <= 0L) continue
            val messages = if (conversation.unreadCount > 0L) {
                when (val history = OpenFeiCore.fetchChatMessages(user, pass, conversation.id)) {
                    is CoreResult.Success -> {
                        runCatching { ChatCache.saveMessages(context, conversation.id, history.data) }
                        history.data.messages.ifEmpty { conversation.messages }
                    }
                    is CoreResult.Error -> conversation.messages
                }
            } else conversation.messages

            val latestId = messages.maxOfOrNull { it.id } ?: continue
            val key = KEY_MESSAGE_PREFIX + conversation.id
            val hasBaseline = prefs.contains(key)
            val previousId = prefs.getLong(key, 0L)
            val newIncoming = if (initialSync || !hasBaseline) emptyList() else messages
                .asSequence()
                .filter { it.id > previousId && it.userIdFrom != data.userId }
                .sortedBy { it.id }
                .toList()

            if (newIncoming.isNotEmpty()) {
                val latest = newIncoming.last()
                val title = conversationTitle(conversation, data.userId, context)
                Notifications.sendNewMessage(
                    context = context,
                    conversationId = conversation.id,
                    title = title,
                    preview = toPlainText(latest.text)
                )
            }
            updates.putLong(key, maxOf(previousId, latestId))
        }
        updates.putString(KEY_OWNER, owner)
        updates.putBoolean(KEY_INITIALIZED, true).apply()
    }

    /** HTML do Moodle → texto puro legível. */
    fun toPlainText(raw: String): String {
        var value = raw.replace(Regex("(?is)<(script|style)\\b[^>]*>.*?</\\1\\s*>"), "")
        repeat(3) {
            val parsed = Html.fromHtml(value, Html.FROM_HTML_MODE_COMPACT).toString()
            if (parsed == value) return parsed.replace('\u00A0', ' ').trim()
            value = parsed.replace(Regex("(?is)<(script|style)\\b[^>]*>.*?</\\1\\s*>"), "")
        }
        return value.replace('\u00A0', ' ')
            .replace(Regex("[ \\t]+\n"), "\n")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }

    fun conversationTitle(
        conversation: CoreChatConversation, currentUserId: Long, context: Context
    ): String {
        if (conversation.name.isNotBlank()) return conversation.name
        return conversation.members
            .firstOrNull { it.id != currentUserId }
            ?.fullName
            ?.takeIf { it.isNotBlank() }
            ?: context.getString(com.marinov.openfei.R.string.chat_conversation_fallback)
    }

    private fun credentials(context: Context): Pair<String, String> {
        val user = CredentialsStore.user(context)
        val pass = CredentialsStore.pass(context)
        require(user.isNotBlank() && pass.isNotBlank()) {
            context.getString(com.marinov.openfei.R.string.chat_credentials_missing)
        }
        return user to pass
    }
}