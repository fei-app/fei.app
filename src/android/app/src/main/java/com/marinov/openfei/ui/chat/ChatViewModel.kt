package com.marinov.openfei.ui.chat

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import com.marinov.openfei.R
import com.marinov.openfei.background.Notifications
import com.marinov.openfei.cache.ChatCache
import com.marinov.openfei.core.CoreChatConversation
import com.marinov.openfei.core.CoreChatMember
import com.marinov.openfei.core.CoreChatMessage
import com.marinov.openfei.core.CoreChatMessagesData
import com.marinov.openfei.core.CoreChatTeacher
import com.marinov.openfei.core.CoreResult
import com.marinov.openfei.data.ChatRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ChatViewModel(app: Application) : AndroidViewModel(app) {

    data class ListState(
        val loading: Boolean = true, val ready: Boolean = false, val offline: Boolean = false,
        val error: String? = null, val userId: Long = 0L,
        val conversations: List<CoreChatConversation> = emptyList()
    )

    data class TeachersState(
        val loading: Boolean = true, val ready: Boolean = false,
        val error: String? = null, val teachers: List<CoreChatTeacher> = emptyList()
    )

    data class PendingMessage(val localId: Long, val text: String, val time: Long, val failed: Boolean = false)

    data class ThreadState(
        val loading: Boolean = true, val ready: Boolean = false, val error: String? = null,
        val conversationId: Long = 0L, val title: String = "", val subtitle: String = "",
        val members: List<CoreChatMember> = emptyList(),
        val messages: List<CoreChatMessage> = emptyList(),
        val unreadIds: Set<Long> = emptySet(),
        val pending: List<PendingMessage> = emptyList(), val sending: Boolean = false
    )

    /** Feedback one-shot para o host (Toast) e fechamento de painel. */
    sealed class ChatEvent {
        data class Feedback(val message: String) : ChatEvent()
        data class ConversationRemoved(val conversationId: Long) : ChatEvent()
    }

    private val ctx get() = getApplication<Application>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _list = MutableStateFlow(ListState())
    val listState: StateFlow<ListState> = _list
    private val _teachers = MutableStateFlow(TeachersState())
    val teachersState: StateFlow<TeachersState> = _teachers
    private val _events = MutableSharedFlow<ChatEvent>(extraBufferCapacity = 8)
    val events: SharedFlow<ChatEvent> = _events

    private val threads = mutableMapOf<String, MutableStateFlow<ThreadState>>()
    private val drafts = mutableMapOf<String, String>()

    private var listJob: Job? = null
    private var teachersJob: Job? = null
    private val threadJobs = mutableMapOf<String, Job>()
    private val pollJobs = mutableMapOf<String, Job>()
    private var started = false

    fun threadState(key: String): StateFlow<ThreadState> = mutThread(key)
    private fun mutThread(key: String) = threads.getOrPut(key) { MutableStateFlow(ThreadState()) }

    fun getDraft(key: String): String = drafts[key].orEmpty()
    fun setDraft(key: String, text: String) { drafts[key] = text }

    fun start() { if (!started) { started = true; refreshList(force = false) } }

    private fun publishUnread() = ChatPresence.publishUnread(_list.value.conversations)

    private fun ordenar(lista: List<CoreChatConversation>) = lista.sortedWith(
        compareByDescending<CoreChatConversation> {
            it.messages.maxOfOrNull(CoreChatMessage::timeCreated) ?: 0L
        }.thenBy { it.name.lowercase() }
    )

    // ---------------------------------------------------------------- lista

    fun refreshList(force: Boolean) {
        if (listJob?.isActive == true && !force) return
        listJob = scope.launch {
            val cached = withContext(Dispatchers.IO) { ChatCache.loadChats(ctx) }
            if (cached != null && _list.value.conversations.isEmpty()) {
                _list.value = _list.value.copy(
                    userId = cached.userId, conversations = cached.conversations, ready = true
                )
                publishUnread()
                updateSelfConversationPresentation(cached.userId)
            }
            _list.value = _list.value.copy(loading = true, error = null)
            val result = runCatching { withContext(Dispatchers.IO) { ChatRepository.fetchChats(ctx) } }
                .getOrElse { CoreResult.Error(it.message ?: "Erro", "NATIVE") }
            when (result) {
                is CoreResult.Success -> {
                    val sorted = ordenar(result.data.conversations)
                    withContext(Dispatchers.IO) { ChatCache.saveChats(ctx, result.data.userId, sorted) }
                    _list.value = ListState(
                        loading = false, ready = true, offline = false,
                        userId = result.data.userId, conversations = sorted
                    )
                    publishUnread()
                    updateSelfConversationPresentation(result.data.userId)
                }
                is CoreResult.Error -> {
                    val hasData = _list.value.conversations.isNotEmpty()
                    _list.value = _list.value.copy(
                        loading = false, ready = true,
                        offline = result.code == "NETWORK" || result.code == "LIB_UNAVAILABLE",
                        error = if (hasData) null else result.message
                    )
                }
            }
        }
    }

    // ----------------------------------------------------------- professores

    fun startTeachers() {
        if (_teachers.value.ready || teachersJob?.isActive == true) return
        refreshTeachers(force = false)
    }

    fun refreshTeachers(force: Boolean) {
        if (teachersJob?.isActive == true && !force) return
        teachersJob = scope.launch {
            if (!force) {
                val cached = withContext(Dispatchers.IO) { ChatCache.loadTeachers(ctx) }
                if (cached != null && _teachers.value.teachers.isEmpty()) {
                    _teachers.value = TeachersState(loading = true, ready = true, teachers = cached)
                }
            }
            _teachers.value = _teachers.value.copy(loading = true, error = null)
            val result = runCatching { withContext(Dispatchers.IO) { ChatRepository.fetchTeachers(ctx) } }
                .getOrElse { CoreResult.Error(it.message ?: "Erro", "NATIVE") }
            when (result) {
                is CoreResult.Success -> {
                    withContext(Dispatchers.IO) { ChatCache.saveTeachers(ctx, result.data) }
                    _teachers.value = TeachersState(loading = false, ready = true, teachers = result.data)
                }
                is CoreResult.Error -> _teachers.value = _teachers.value.copy(
                    loading = false, ready = true,
                    error = if (_teachers.value.teachers.isEmpty()) result.message else null
                )
            }
        }
    }

    // -------------------------------------------------------------- conversa

    fun openThread(convId: Long, teacherId: Long, title: String, force: Boolean) {
        val key = if (convId > 0L) "c$convId" else "t$teacherId"
        if (threadJobs[key]?.isActive == true && !force) return
        val flow = mutThread(key)
        threadJobs[key] = scope.launch {
            if (convId > 0L && !force) {
                val cached = withContext(Dispatchers.IO) { ChatCache.loadMessages(ctx, convId) }
                if (cached != null && flow.value.messages.isEmpty()) {
                    val myId = _list.value.userId
                    val selfConversation = ChatRepository.isSelfConversation(cached.members, myId)
                    flow.value = flow.value.copy(
                        ready = true, conversationId = convId,
                        title = if (selfConversation) {
                            ChatRepository.conversationParticipantName(cached.members, myId)
                                ?.takeIf { it.isNotBlank() } ?: title
                        } else flow.value.title.ifBlank { title },
                        members = cached.members, messages = cached.messages,
                        subtitle = subtitleFor(cached.members)
                    )
                }
            }
            flow.value = flow.value.copy(loading = true, error = null, title = flow.value.title.ifBlank { title })
            if (convId > 0L) fetchConversation(convId, title, flow) else fetchTeacherChat(teacherId, title, flow)
        }
    }

    /** Polling de 10s: silencioso, anexa novas, toca o som e marca como lida. */
    fun pollConversation(convId: Long) {
        if (convId <= 0L) return
        val key = "c$convId"
        if (pollJobs[key]?.isActive == true) return
        pollJobs[key] = scope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { ChatRepository.fetchMessages(ctx, convId) } }
                .getOrElse { return@launch }
            if (result !is CoreResult.Success) return@launch
            val flow = mutThread(key)
            val anteriores = flow.value.messages
            val idsAntigos = anteriores.mapTo(HashSet()) { it.id }
            val meuId = _list.value.userId
            val novas = result.data.messages.filter { it.id !in idsAntigos }
            val recebidas = if (anteriores.isNotEmpty() && meuId > 0L)
                novas.filter { it.userIdFrom != meuId && it.userIdFrom > 0L } else emptyList()

            flow.value = flow.value.copy(
                loading = false, ready = true, error = null, conversationId = convId,
                members = result.data.members.ifEmpty { flow.value.members },
                messages = result.data.messages,
                subtitle = subtitleFor(result.data.members).ifBlank { flow.value.subtitle },
                unreadIds = flow.value.unreadIds + recebidas.map { it.id }
            )
            withContext(Dispatchers.IO) { ChatCache.saveMessages(ctx, convId, result.data) }
            if (recebidas.isNotEmpty()) { ChatAudio.playReceived(); markRead(convId) }
        }
    }

    private suspend fun fetchConversation(convId: Long, title: String, flow: MutableStateFlow<ThreadState>) {
        val result = runCatching { withContext(Dispatchers.IO) { ChatRepository.fetchMessages(ctx, convId) } }
            .getOrElse { CoreResult.Error(it.message ?: "Erro", "NATIVE") }
        when (result) {
            is CoreResult.Success -> {
                val data = result.data
                val myId = _list.value.userId
                val unread = computeUnread(data.messages, myId, unreadCountFor(convId))
                val selfConversation = ChatRepository.isSelfConversation(data.members, myId)
                val participantName = ChatRepository.conversationParticipantName(data.members, myId)
                withContext(Dispatchers.IO) { ChatCache.saveMessages(ctx, convId, data) }
                flow.value = flow.value.copy(
                    loading = false, ready = true, error = null, conversationId = convId,
                    members = data.members, messages = data.messages,
                    unreadIds = if (flow.value.messages.isEmpty()) unread else flow.value.unreadIds,
                    title = if (selfConversation) {
                        participantName ?: title
                    } else flow.value.title.ifBlank { participantName.orEmpty() }.ifBlank { title },
                    subtitle = subtitleFor(data.members)
                )
                if (unread.isNotEmpty()) markRead(convId)
            }
            is CoreResult.Error -> flow.value = flow.value.copy(
                loading = false, ready = true,
                error = if (flow.value.messages.isEmpty()) result.message else null
            )
        }
    }

    private suspend fun fetchTeacherChat(teacherId: Long, title: String, flow: MutableStateFlow<ThreadState>) {
        val result = runCatching { withContext(Dispatchers.IO) { ChatRepository.openChatWithTeacher(ctx, teacherId) } }
            .getOrElse { CoreResult.Error(it.message ?: "Erro", "NATIVE") }
        when (result) {
            is CoreResult.Success -> {
                val data = result.data
                if (data.conversationId > 0L) {
                    withContext(Dispatchers.IO) {
                        ChatCache.saveMessages(
                            ctx, data.conversationId,
                            CoreChatMessagesData(data.conversationId, data.members, data.messages)
                        )
                    }
                    mutThread("c${data.conversationId}").value = ThreadState(
                        loading = false, ready = true, conversationId = data.conversationId,
                        title = title, subtitle = subtitleFor(data.members),
                        members = data.members, messages = data.messages
                    )
                    flow.value = flow.value.copy(loading = false, ready = true, conversationId = data.conversationId)
                    markRead(data.conversationId)
                } else {
                    flow.value = flow.value.copy(
                        loading = false, ready = true, title = title,
                        subtitle = ctx.getString(R.string.chat_teacher_subtitle),
                        members = emptyList(), messages = emptyList()
                    )
                }
            }
            is CoreResult.Error -> flow.value = flow.value.copy(loading = false, ready = true, error = result.message)
        }
    }

    private fun unreadCountFor(convId: Long): Long =
        _list.value.conversations.firstOrNull { it.id == convId }?.unreadCount ?: 0L

    private fun computeUnread(messages: List<CoreChatMessage>, myId: Long, unreadCount: Long): Set<Long> {
        if (myId <= 0L) return emptySet()
        val incoming = messages.filter { it.userIdFrom != myId }
        val byFlag = incoming.filter { it.timeRead == 0L }.mapTo(HashSet()) { it.id }
        val anyRead = messages.any { it.timeRead > 0L }
        return when {
            anyRead -> byFlag
            unreadCount <= 0L -> emptySet()
            else -> incoming.sortedBy { it.timeCreated }.takeLast(unreadCount.toInt()).mapTo(HashSet()) { it.id }
        }
    }

    private fun subtitleFor(members: List<CoreChatMember>): String = when {
        ChatRepository.isSelfConversation(members, _list.value.userId) -> ""
        members.size > 2 -> ctx.getString(R.string.chat_participants, members.size)
        members.isNotEmpty() -> ctx.getString(R.string.chat_teacher_subtitle)
        else -> ""
    }

    /** Corrige também conversas abertas por notificação antes de o ID do usuário ser carregado. */
    private fun updateSelfConversationPresentation(currentUserId: Long) {
        if (currentUserId <= 0L) return
        threads.values.forEach { flow ->
            val state = flow.value
            if (ChatRepository.isSelfConversation(state.members, currentUserId)) {
                flow.value = state.copy(
                    title = ChatRepository.conversationParticipantName(state.members, currentUserId)
                        ?: state.title,
                    subtitle = ""
                )
            }
        }
    }

    fun markRead(convId: Long) {
        if (convId <= 0L) return
        ChatPresence.markRead(convId)
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { ChatRepository.markRead(ctx, convId) } }
            val updated = _list.value.conversations.map {
                if (it.id == convId) it.copy(unreadCount = 0L, isRead = true) else it
            }
            _list.value = _list.value.copy(conversations = updated)
            publishUnread()
            withContext(Dispatchers.IO) { ChatCache.saveChats(ctx, _list.value.userId, updated) }
        }
    }

    // -------------------------------------------------------------- exclusão

    /** Otimista: some da lista na hora; se a API falhar, volta pro lugar. */
    fun deleteConversation(convId: Long) {
        if (convId <= 0L) return
        val removida = _list.value.conversations.firstOrNull { it.id == convId } ?: return
        _list.value = _list.value.copy(conversations = _list.value.conversations.filterNot { it.id == convId })
        publishUnread()
        threads.remove("c$convId")
        drafts.remove("c$convId")
        Notifications.cancelChatNotification(ctx, convId)

        scope.launch {
            val r = runCatching { withContext(Dispatchers.IO) { ChatRepository.deleteConversation(ctx, convId) } }
                .getOrElse { CoreResult.Error(it.message ?: "Erro", "NATIVE") }
            when (r) {
                is CoreResult.Success -> {
                    withContext(Dispatchers.IO) {
                        ChatCache.saveChats(ctx, _list.value.userId, _list.value.conversations)
                        ChatCache.saveMessages(ctx, convId, CoreChatMessagesData(convId, emptyList(), emptyList()))
                    }
                    _events.tryEmit(ChatEvent.ConversationRemoved(convId))
                    _events.tryEmit(ChatEvent.Feedback(ctx.getString(R.string.chat_delete_conversation_done)))
                }
                is CoreResult.Error -> {
                    val atual = _list.value
                    if (atual.conversations.none { it.id == convId }) {
                        _list.value = atual.copy(conversations = ordenar(atual.conversations + removida))
                        publishUnread()
                    }
                    _events.tryEmit(ChatEvent.Feedback(ctx.getString(R.string.chat_delete_error, r.message)))
                }
            }
        }
    }

    fun deleteMessage(convId: Long, messageId: Long) {
        if (convId <= 0L || messageId <= 0L) return
        val flow = mutThread("c$convId")
        val alvo = flow.value.messages.firstOrNull { it.id == messageId } ?: return
        flow.value = flow.value.copy(
            messages = flow.value.messages.filterNot { it.id == messageId },
            unreadIds = flow.value.unreadIds - messageId
        )
        scope.launch {
            val r = runCatching { withContext(Dispatchers.IO) { ChatRepository.deleteMessage(ctx, messageId) } }
                .getOrElse { CoreResult.Error(it.message ?: "Erro", "NATIVE") }
            when (r) {
                is CoreResult.Success -> {
                    withContext(Dispatchers.IO) {
                        ChatCache.saveMessages(
                            ctx, convId, CoreChatMessagesData(convId, flow.value.members, flow.value.messages)
                        )
                    }
                    refreshList(force = true)
                    _events.tryEmit(ChatEvent.Feedback(ctx.getString(R.string.chat_delete_message_done)))
                }
                is CoreResult.Error -> {
                    flow.value = flow.value.copy(
                        messages = (flow.value.messages + alvo).sortedBy { it.timeCreated }
                    )
                    _events.tryEmit(ChatEvent.Feedback(ctx.getString(R.string.chat_delete_error, r.message)))
                }
            }
        }
    }

    /** Mensagem que nunca chegou a ser enviada: só descarta localmente. */
    fun discardPending(convId: Long, teacherId: Long, localId: Long) {
        val key = if (convId > 0L) "c$convId" else "t$teacherId"
        val flow = mutThread(key)
        flow.value = flow.value.copy(pending = flow.value.pending.filterNot { it.localId == localId })
    }

    // ----------------------------------------------------------------- envio

    fun send(convId: Long, teacherId: Long, title: String, text: String) {
        val key = if (convId > 0L) "c$convId" else "t$teacherId"
        val flow = mutThread(key)
        if (flow.value.sending) return
        val localId = System.nanoTime()
        flow.value = flow.value.copy(
            sending = true,
            pending = flow.value.pending + PendingMessage(localId, text, System.currentTimeMillis() / 1000)
        )
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) { ChatRepository.sendMessage(ctx, convId, teacherId, text) }
            }.getOrElse { CoreResult.Error(it.message ?: "Erro", "NATIVE") }
            when (result) {
                is CoreResult.Success -> {
                    ChatAudio.playSend()
                    flow.value = flow.value.copy(
                        sending = false, pending = flow.value.pending.filterNot { it.localId == localId }
                    )
                    val newConv = result.data.conversationId
                    if (convId <= 0L && newConv > 0L) {
                        mutThread("c$newConv").value = flow.value.copy(conversationId = newConv, title = title)
                        flow.value = flow.value.copy(conversationId = newConv)
                        openThread(newConv, 0L, title, force = true)
                    } else if (newConv > 0L) {
                        openThread(newConv, 0L, title, force = true)
                    }
                    refreshList(force = true)
                }
                is CoreResult.Error -> flow.value = flow.value.copy(
                    sending = false,
                    pending = flow.value.pending.map { if (it.localId == localId) it.copy(failed = true) else it }
                )
            }
        }
    }

    fun retry(convId: Long, teacherId: Long, localId: Long) {
        val key = if (convId > 0L) "c$convId" else "t$teacherId"
        val flow = mutThread(key)
        val p = flow.value.pending.firstOrNull { it.localId == localId && it.failed } ?: return
        flow.value = flow.value.copy(pending = flow.value.pending.filterNot { it.localId == localId })
        send(convId, teacherId, flow.value.title, p.text)
    }

    override fun onCleared() { scope.cancel(); super.onCleared() }
}