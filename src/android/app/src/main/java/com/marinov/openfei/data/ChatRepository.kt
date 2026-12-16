package com.marinov.openfei.data

import android.content.Context
import android.text.Html
import android.util.Log
import androidx.core.content.edit
import com.marinov.openfei.background.Notifications
import com.marinov.openfei.cache.ChatCache
import com.marinov.openfei.core.CoreChatConversation
import com.marinov.openfei.core.CoreChatData
import com.marinov.openfei.core.CoreChatMember
import com.marinov.openfei.core.CoreChatMessagesData
import com.marinov.openfei.core.CoreChatOpenData
import com.marinov.openfei.core.CoreChatSendResult
import com.marinov.openfei.core.CoreChatTeacher
import com.marinov.openfei.core.CoreResult
import com.marinov.openfei.core.OpenFeiCore
import com.marinov.openfei.login.CredentialsStore
import com.marinov.openfei.ui.chat.ChatPresence
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object ChatRepository {

    private const val TAG = "ChatRepository"
    private const val PREFS_SYNC = "moodle_chat_sync"
    private const val KEY_INITIALIZED = "initialized"
    private const val KEY_OWNER = "owner"
    private const val KEY_MESSAGE_PREFIX = "last_message_"

    suspend fun fetchChats(context: Context): CoreResult<CoreChatData> = withContext(Dispatchers.IO) {
        val (u, p) = credentials(context); OpenFeiCore.fetchChats(u, p)
    }

    suspend fun fetchMessages(context: Context, conversationId: Long): CoreResult<CoreChatMessagesData> =
        withContext(Dispatchers.IO) {
            val (u, p) = credentials(context); OpenFeiCore.fetchChatMessages(u, p, conversationId)
        }

    suspend fun fetchTeachers(context: Context): CoreResult<List<CoreChatTeacher>> =
        withContext(Dispatchers.IO) {
            val (u, p) = credentials(context); OpenFeiCore.fetchChatTeachers(u, p)
        }

    suspend fun openChatWithTeacher(context: Context, teacherId: Long): CoreResult<CoreChatOpenData> =
        withContext(Dispatchers.IO) {
            val (u, p) = credentials(context); OpenFeiCore.openChatWithUser(u, p, teacherId)
        }

    suspend fun sendMessage(
        context: Context, conversationId: Long, recipientId: Long, message: String
    ): CoreResult<CoreChatSendResult> = withContext(Dispatchers.IO) {
        val (u, p) = credentials(context); OpenFeiCore.sendChatMessage(u, p, conversationId, recipientId, message)
    }

    suspend fun markRead(context: Context, conversationId: Long): CoreResult<Boolean> =
        withContext(Dispatchers.IO) {
            val (u, p) = credentials(context); OpenFeiCore.markChatRead(u, p, conversationId)
        }

    /** Apaga a mensagem somente para o usuário atual. */
    suspend fun deleteMessage(context: Context, messageId: Long): CoreResult<Boolean> =
        withContext(Dispatchers.IO) {
            val (u, p) = credentials(context); OpenFeiCore.deleteChatMessage(u, p, messageId)
        }

    /** Apaga a conversa apenas para o usuário atual. */
    suspend fun deleteConversation(context: Context, conversationId: Long): CoreResult<Boolean> =
        withContext(Dispatchers.IO) {
            val (u, p) = credentials(context); OpenFeiCore.deleteChatConversation(u, p, conversationId)
        }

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

        runCatching { ChatCache.saveChats(context, data.userId, data.conversations) }
        ChatPresence.publishUnread(data.conversations)

        for (conversation in data.conversations) {
            if (conversation.id <= 0L) continue
            val peerId = peerOf(conversation, data.userId)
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

            val suppress = ChatPresence.suppressNotification(conversation.id, peerId)
            if (newIncoming.isNotEmpty() && !suppress) {
                Notifications.sendNewMessage(
                    context = context,
                    conversationId = conversation.id,
                    peerId = peerId,
                    title = conversationTitle(conversation, data.userId, context),
                    preview = toPlainText(newIncoming.last().text)
                )
            }
            updates.putLong(key, maxOf(previousId, latestId))
        }
        updates.putString(KEY_OWNER, owner)
        updates.putBoolean(KEY_INITIALIZED, true).apply()
    }

    fun peerOf(conversation: CoreChatConversation, currentUserId: Long): Long =
        conversation.members.firstOrNull { it.id != currentUserId && it.id > 0L }?.id ?: 0L

    /** Uma conversa consigo mesmo tem o usuário atual como único participante. */
    fun isSelfConversation(members: List<CoreChatMember>, currentUserId: Long): Boolean =
        currentUserId > 0L &&
            members.any { it.id == currentUserId } &&
            members.none { it.id > 0L && it.id != currentUserId }

    /** Retorna o outro participante ou, em uma conversa consigo mesmo, o próprio usuário. */
    fun conversationParticipantName(members: List<CoreChatMember>, currentUserId: Long): String? {
        val participant = members.firstOrNull { it.id > 0L && it.id != currentUserId }
            ?: if (isSelfConversation(members, currentUserId)) {
                members.firstOrNull { it.id == currentUserId }
            } else null
        return participant?.fullName?.takeIf { it.isNotBlank() }
    }

    /** HTML do Moodle → texto preservando quebras de linha, parágrafos e listas. */
    fun toPlainText(raw: String): String {
        if (raw.isBlank()) return ""
        val br = "\u2028"
        var s = raw.replace(Regex("(?is)<(script|style)\\b[^>]*>.*?</\\1\\s*>"), "")
        s = s.replace(Regex("(?i)<br\\s*/?>"), br)
        s = s.replace(Regex("(?i)<hr\\s*/?>"), "$br---$br")
        s = s.replace(Regex("(?i)<li\\b[^>]*>"), "$br• ")
        s = s.replace(Regex("(?i)</(p|div|li|ul|ol|tr|table|h[1-6]|blockquote|pre|section|article)\\s*>"), br)
        s = s.replace(Regex("(?i)<(p|div|ul|ol|tr|table|h[1-6]|blockquote|pre|section|article)\\b[^>]*>"), br)
        s = s.replace(Regex("(?i)</td\\s*>"), " ")
        var out = Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY).toString()
        out = out.replace('\u2028', '\n').replace('\u00A0', ' ').replace("\r", "")
        out = out.lines().joinToString("\n") { it.trimEnd() }
        out = out.replace(Regex("\n{3,}"), "\n\n")
        return out.trim()
    }

    fun conversationTitle(
        conversation: CoreChatConversation, currentUserId: Long, context: Context
    ): String {
        if (isSelfConversation(conversation.members, currentUserId)) {
            return conversationParticipantName(conversation.members, currentUserId)
                ?: context.getString(com.marinov.openfei.R.string.chat_conversation_fallback)
        }
        if (conversation.name.isNotBlank()) return conversation.name
        return conversationParticipantName(conversation.members, currentUserId)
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