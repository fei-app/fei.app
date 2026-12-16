package com.marinov.openfei.ui.chat

import android.content.Context
import androidx.lifecycle.ViewModel
import com.marinov.openfei.core.CoreChatData
import com.marinov.openfei.core.CoreChatMessagesData
import com.marinov.openfei.core.CoreChatOpenData
import com.marinov.openfei.core.CoreChatSendResult
import com.marinov.openfei.core.CoreChatTeacher
import com.marinov.openfei.core.CoreResult
import com.marinov.openfei.data.ChatRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps chat data and in-flight Moodle requests outside the Fragment's view
 * lifecycle. The ViewModel survives configuration changes, so rotating the
 * device neither discards downloaded data nor starts duplicate requests.
 */
class ChatViewModel : ViewModel() {
    private val requestsScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var chatsCache: CoreChatData? = null
    private var chatsRequest: Deferred<CoreResult<CoreChatData>>? = null

    private var teachersCache: List<CoreChatTeacher>? = null
    private var teachersRequest: Deferred<CoreResult<List<CoreChatTeacher>>>? = null

    private val messagesCache = mutableMapOf<Long, CoreChatMessagesData>()
    private val messagesRequests = mutableMapOf<Long, Deferred<CoreResult<CoreChatMessagesData>>>()

    private val teacherChatsCache = mutableMapOf<Long, CoreChatOpenData>()
    private val teacherChatsRequests = mutableMapOf<Long, Deferred<CoreResult<CoreChatOpenData>>>()

    fun cachedChats(): CoreChatData? = chatsCache
    fun cachedTeachers(): List<CoreChatTeacher>? = teachersCache
    fun cachedMessages(conversationId: Long): CoreChatMessagesData? = messagesCache[conversationId]

    fun cacheMessages(conversationId: Long, data: CoreChatMessagesData) {
        if (conversationId > 0L) messagesCache[conversationId] = data
    }

    fun cachedTeacherChat(teacherId: Long): CoreChatOpenData? = teacherChatsCache[teacherId]

    fun fetchChats(
        context: Context,
        forceRefresh: Boolean = false
    ): Deferred<CoreResult<CoreChatData>> {
        if (forceRefresh) {
            chatsRequest?.cancel()
            chatsRequest = null
            chatsCache = null
        }
        chatsCache?.let { return CompletableDeferred(CoreResult.Success(it)) }
        chatsRequest?.takeIf { it.isActive }?.let { return it }

        val appContext = context.applicationContext
        lateinit var request: Deferred<CoreResult<CoreChatData>>
        request = requestsScope.async(start = CoroutineStart.LAZY) {
            ChatRepository.fetchChats(appContext).also { result ->
                if (result is CoreResult.Success) chatsCache = result.data
            }
        }
        chatsRequest = request
        request.invokeOnCompletion {
            if (chatsRequest === request) chatsRequest = null
        }
        request.start()
        return request
    }

    fun fetchTeachers(
        context: Context,
        forceRefresh: Boolean = false
    ): Deferred<CoreResult<List<CoreChatTeacher>>> {
        if (forceRefresh) {
            teachersRequest?.cancel()
            teachersRequest = null
            teachersCache = null
        }
        teachersCache?.let { return CompletableDeferred(CoreResult.Success(it)) }
        teachersRequest?.takeIf { it.isActive }?.let { return it }

        val appContext = context.applicationContext
        lateinit var request: Deferred<CoreResult<List<CoreChatTeacher>>>
        request = requestsScope.async(start = CoroutineStart.LAZY) {
            ChatRepository.fetchTeachers(appContext).also { result ->
                if (result is CoreResult.Success) teachersCache = result.data.toList()
            }
        }
        teachersRequest = request
        request.invokeOnCompletion {
            if (teachersRequest === request) teachersRequest = null
        }
        request.start()
        return request
    }

    fun fetchMessages(
        context: Context,
        conversationId: Long,
        forceRefresh: Boolean = false
    ): Deferred<CoreResult<CoreChatMessagesData>> {
        if (forceRefresh) {
            messagesRequests.remove(conversationId)?.cancel()
            messagesCache.remove(conversationId)
        }
        messagesCache[conversationId]?.let {
            return CompletableDeferred(CoreResult.Success(it))
        }
        messagesRequests[conversationId]?.takeIf { it.isActive }?.let { return it }

        val appContext = context.applicationContext
        lateinit var request: Deferred<CoreResult<CoreChatMessagesData>>
        request = requestsScope.async(start = CoroutineStart.LAZY) {
            ChatRepository.fetchMessages(appContext, conversationId).also { result ->
                if (result is CoreResult.Success) messagesCache[conversationId] = result.data
            }
        }
        messagesRequests[conversationId] = request
        request.invokeOnCompletion {
            if (messagesRequests[conversationId] === request) messagesRequests.remove(conversationId)
        }
        request.start()
        return request
    }

    fun openTeacherChat(
        context: Context,
        teacherId: Long,
        forceRefresh: Boolean = false
    ): Deferred<CoreResult<CoreChatOpenData>> {
        if (forceRefresh) {
            teacherChatsRequests.remove(teacherId)?.cancel()
            teacherChatsCache.remove(teacherId)
        }
        teacherChatsCache[teacherId]?.let {
            return CompletableDeferred(CoreResult.Success(it))
        }
        teacherChatsRequests[teacherId]?.takeIf { it.isActive }?.let { return it }

        val appContext = context.applicationContext
        lateinit var request: Deferred<CoreResult<CoreChatOpenData>>
        request = requestsScope.async(start = CoroutineStart.LAZY) {
            ChatRepository.openChatWithTeacher(appContext, teacherId).also { result ->
                if (result is CoreResult.Success) teacherChatsCache[teacherId] = result.data
            }
        }
        teacherChatsRequests[teacherId] = request
        request.invokeOnCompletion {
            if (teacherChatsRequests[teacherId] === request) teacherChatsRequests.remove(teacherId)
        }
        request.start()
        return request
    }

    fun sendMessage(
        context: Context,
        conversationId: Long,
        recipientId: Long,
        message: String
    ): Deferred<CoreResult<CoreChatSendResult>> {
        val appContext = context.applicationContext
        return requestsScope.async {
            ChatRepository.sendMessage(appContext, conversationId, recipientId, message).also { result ->
                if (result is CoreResult.Success) {
                    invalidateAfterSend(result.data.conversationId, recipientId)
                }
            }
        }
    }

    fun markRead(context: Context, conversationId: Long) {
        if (conversationId <= 0L) return
        val appContext = context.applicationContext
        requestsScope.launch { ChatRepository.markRead(appContext, conversationId) }
    }

    fun invalidateAfterSend(conversationId: Long, recipientId: Long) {
        chatsCache = null
        chatsRequest?.cancel()
        chatsRequest = null
        if (conversationId > 0L) {
            messagesCache.remove(conversationId)
            messagesRequests.remove(conversationId)?.cancel()
        }
        if (recipientId > 0L) {
            teacherChatsCache.remove(recipientId)
            teacherChatsRequests.remove(recipientId)?.cancel()
        }
    }

    override fun onCleared() {
        requestsScope.cancel()
        super.onCleared()
    }
}
