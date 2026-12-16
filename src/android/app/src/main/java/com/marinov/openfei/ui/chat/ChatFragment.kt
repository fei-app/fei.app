package com.marinov.openfei.ui.chat

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Parcelable
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import com.marinov.openfei.R
import com.marinov.openfei.core.CoreChatConversation
import com.marinov.openfei.core.CoreChatMessage
import com.marinov.openfei.core.CoreChatTeacher
import com.marinov.openfei.core.CoreResult
import com.marinov.openfei.data.ChatRepository
import com.marinov.openfei.ui.main.MainActivity
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class ChatFragment : Fragment(), MainActivity.RefreshableFragment {

    companion object {
        private const val ARG_CONVERSATION_ID = "conversation_id"

        fun newInstance(conversationId: Long = 0L) = ChatFragment().apply {
            arguments = Bundle().apply { putLong(ARG_CONVERSATION_ID, conversationId) }
        }
    }

    private lateinit var listPanel: View
    private lateinit var rightPanel: View
    private lateinit var emptyPanel: View
    private lateinit var threadPanel: View
    private lateinit var newPanel: View
    private lateinit var recyclerChats: RecyclerView
    private lateinit var recyclerMessages: RecyclerView
    private lateinit var recyclerTeachers: RecyclerView
    private lateinit var noChats: TextView
    private lateinit var noTeachers: TextView
    private lateinit var progressTeachers: ProgressBar
    private lateinit var progressMessages: ProgressBar
    private lateinit var conversationName: TextView
    private lateinit var conversationSubtitle: TextView
    private lateinit var messageInput: TextInputEditText
    private lateinit var sendButton: MaterialButton
    private lateinit var backButton: ImageButton

    private var splitMode = false
    private var currentUserId = 0L
    private var activeConversationId = 0L
    private var activeRecipientId = 0L
    private var activeTitle = ""
    private var showingThread = false
    private var showingNewPanel = false
    private var conversations: List<CoreChatConversation> = emptyList()
    // Chat data and in-flight requests live in ChatViewModel, surviving rotation.
    private lateinit var chatViewModel: ChatViewModel
    private var chatsLoading = false
    private var activeMessages: List<CoreChatMessage> = emptyList()
    private var activeTeacherResolved = false
    private var draftMessage = ""
    private var pendingMessagesLayoutState: Parcelable? = null
    private var sending = false
    private var backCallback: OnBackPressedCallback? = null
    private lateinit var conversationAdapter: ConversationAdapter
    private lateinit var messageAdapter: MessageAdapter
    private lateinit var teacherAdapter: TeacherAdapter

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_chat, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        (activity as? MainActivity)?.supportActionBar?.title = getString(R.string.chat_title)

        chatViewModel = ViewModelProvider(this)[ChatViewModel::class.java]
        splitMode = resources.getBoolean(R.bool.isTablet)
        listPanel = view.findViewById(R.id.chat_list_panel)
        rightPanel = view.findViewById(R.id.chat_right_panel)
        emptyPanel = view.findViewById(R.id.chat_empty_panel)
        threadPanel = view.findViewById(R.id.chat_thread_panel)
        newPanel = view.findViewById(R.id.chat_new_panel)
        recyclerChats = view.findViewById(R.id.recycler_chats)
        recyclerMessages = view.findViewById(R.id.recycler_messages)
        recyclerTeachers = view.findViewById(R.id.recycler_teachers)
        noChats = view.findViewById(R.id.txt_no_chats)
        noTeachers = view.findViewById(R.id.txt_no_teachers)
        progressTeachers = view.findViewById(R.id.progress_teachers)
        progressMessages = view.findViewById(R.id.progress_messages)
        conversationName = view.findViewById(R.id.txt_conversation_name)
        conversationSubtitle = view.findViewById(R.id.txt_conversation_subtitle)
        messageInput = view.findViewById(R.id.edit_chat_message)
        sendButton = view.findViewById(R.id.btn_send_chat)
        backButton = view.findViewById(R.id.btn_chat_back)

        conversationAdapter = ConversationAdapter { conversation -> openConversation(conversation) }
        messageAdapter = MessageAdapter { currentUserId }
        teacherAdapter = TeacherAdapter { teacher -> openTeacherChat(teacher) }

        recyclerChats.layoutManager = LinearLayoutManager(requireContext())
        recyclerChats.adapter = conversationAdapter
        recyclerMessages.layoutManager = LinearLayoutManager(requireContext()).apply {
            stackFromEnd = true
        }
        recyclerMessages.adapter = messageAdapter
        recyclerTeachers.layoutManager = LinearLayoutManager(requireContext())
        recyclerTeachers.adapter = teacherAdapter

        backButton.isVisible = !splitMode
        backButton.setOnClickListener { showListPanel() }
        view.findViewById<ImageButton>(R.id.btn_new_chat_back).setOnClickListener { showListPanel() }
        view.findViewById<MaterialButton>(R.id.btn_new_chat).setOnClickListener {
            loadTeachers(forceRefresh = true)
        }
        sendButton.isEnabled = !sending
        sendButton.setOnClickListener { sendCurrentMessage() }
        messageInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendCurrentMessage()
                true
            } else false
        }

        if (savedInstanceState != null) {
            activeConversationId = savedInstanceState.getLong(STATE_CONVERSATION_ID, activeConversationId)
            activeRecipientId = savedInstanceState.getLong(STATE_RECIPIENT_ID, activeRecipientId)
            activeTitle = savedInstanceState.getString(STATE_TITLE, activeTitle).orEmpty()
            showingThread = savedInstanceState.getBoolean(STATE_SHOWING_THREAD, showingThread)
            showingNewPanel = savedInstanceState.getBoolean(STATE_SHOWING_NEW, showingNewPanel)
            activeTeacherResolved = savedInstanceState.getBoolean(STATE_TEACHER_RESOLVED, activeTeacherResolved)
            draftMessage = savedInstanceState.getString(STATE_DRAFT, draftMessage).orEmpty()
            pendingMessagesLayoutState = savedInstanceState.getParcelable(STATE_MESSAGES_LAYOUT)
        }
        messageInput.setText(draftMessage)

        if (splitMode) {
            rightPanel.isVisible = true
            if (showingThread) showThreadPanel()
            else if (showingNewPanel) showNewPanel() else showEmptyPanel()
        } else if (showingThread || showingNewPanel) {
            listPanel.isVisible = false
            rightPanel.isVisible = true
            if (showingThread) showThreadPanel() else showNewPanel()
        } else {
            rightPanel.isVisible = false
            listPanel.isVisible = true
        }

        backCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                showListPanel()
            }
        }.also { requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, it) }

        val requestedConversationId = arguments?.getLong(ARG_CONVERSATION_ID) ?: 0L
        if (requestedConversationId > 0L) arguments?.putLong(ARG_CONVERSATION_ID, 0L)
        when {
            requestedConversationId <= 0L && showingThread && activeRecipientId > 0L && activeConversationId <= 0L ->
                restoreTeacherChat()
            requestedConversationId <= 0L && showingNewPanel ->
                loadTeachers()
            else -> loadChats(
                openConversationId = requestedConversationId,
                keepCurrent = requestedConversationId <= 0L && showingThread && activeConversationId > 0L
            )
        }
    }

    override fun onResume() {
        super.onResume()
        (activity as? MainActivity)?.supportActionBar?.title = getString(R.string.chat_title)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        if (::messageInput.isInitialized) {
            draftMessage = messageInput.text?.toString().orEmpty()
        }
        outState.putLong(STATE_CONVERSATION_ID, activeConversationId)
        outState.putLong(STATE_RECIPIENT_ID, activeRecipientId)
        outState.putString(STATE_TITLE, activeTitle)
        outState.putBoolean(STATE_SHOWING_THREAD, showingThread)
        outState.putBoolean(STATE_SHOWING_NEW, showingNewPanel)
        outState.putBoolean(STATE_TEACHER_RESOLVED, activeTeacherResolved)
        outState.putString(STATE_DRAFT, draftMessage)
        if (::recyclerMessages.isInitialized) {
            outState.putParcelable(
                STATE_MESSAGES_LAYOUT,
                recyclerMessages.layoutManager?.onSaveInstanceState()
            )
        }
        super.onSaveInstanceState(outState)
    }

    override fun onRefresh() {
        if (!isAdded || view == null) return
        loadChats(
            openConversationId = 0L,
            keepCurrent = showingThread && activeConversationId > 0L,
            forceRefresh = true
        )
    }

    private fun loadChats(
        openConversationId: Long = 0L,
        keepCurrent: Boolean = false,
        forceRefresh: Boolean = false
    ) {
        val cached = if (forceRefresh) null else chatViewModel.cachedChats()
        if (cached != null) {
            currentUserId = cached.userId
            conversations = cached.conversations.sortedWith(
                compareByDescending<CoreChatConversation> { it.messages.maxOfOrNull(CoreChatMessage::timeCreated) ?: 0L }
                    .thenBy { it.name.lowercase(Locale.ROOT) }
            )
            if (view != null) displayChats(openConversationId, keepCurrent, forceReloadThread = false)
            return
        }
        // A ViewModel-owned request survives view/Fragment recreation. Concurrent
        // callers await the same Deferred instead of downloading the list twice.
        if (chatsLoading) return
        chatsLoading = true
        val appContext = requireContext().applicationContext
        val request = chatViewModel.fetchChats(appContext, forceRefresh)
        lifecycleScope.launch {
            try {
                when (val result = request.await()) {
                    is CoreResult.Success -> {
                        currentUserId = result.data.userId
                        conversations = result.data.conversations.sortedWith(
                            compareByDescending<CoreChatConversation> { it.messages.maxOfOrNull(CoreChatMessage::timeCreated) ?: 0L }
                                .thenBy { it.name.lowercase(Locale.ROOT) }
                        )
                        if (view != null) {
                            conversationAdapter.submitList(conversations, currentUserId)
                            noChats.isVisible = conversations.isEmpty()
                            displayChats(openConversationId, keepCurrent, forceReloadThread = forceRefresh)
                        }
                    }
                    is CoreResult.Error -> {
                        if (view != null) {
                            if (keepCurrent && activeConversationId > 0L) {
                                progressMessages.isVisible = false
                                recyclerMessages.isVisible = true
                            }
                            showError(getString(R.string.chat_loading_error, result.message))
                        }
                    }
                }
            } finally {
                chatsLoading = false
            }
        }
    }

    private fun displayChats(
        openConversationId: Long,
        keepCurrent: Boolean,
        forceReloadThread: Boolean
    ) {
        conversationAdapter.submitList(conversations, currentUserId)
        noChats.isVisible = conversations.isEmpty()
        val target = when {
            openConversationId > 0L -> conversations.firstOrNull { it.id == openConversationId }
            keepCurrent -> conversations.firstOrNull { it.id == activeConversationId }
            else -> null
        }
        if (target != null) {
            openConversation(target, forceReloadThread)
        } else if (openConversationId > 0L) {
            activeConversationId = openConversationId
            activeRecipientId = 0L
            activeTitle = getString(R.string.chat_conversation_fallback)
            showThreadPanel()
            conversationName.text = activeTitle
            loadConversationMessages(openConversationId, forceReloadThread)
        } else if (keepCurrent && activeConversationId > 0L) {
            // The conversation may not be present in the first 100 list results.
            // Restore it from the retained message cache instead of leaving the pane blank.
            showThreadPanel()
            conversationName.text = activeTitle
            progressMessages.isVisible = false
            recyclerMessages.isVisible = true
            if (forceReloadThread) {
                loadConversationMessages(activeConversationId, forceReload = true)
            } else {
                val cached = chatViewModel.cachedMessages(activeConversationId)
                if (cached != null) {
                    activeMessages = cached.messages
                    renderMessages(cached.messages)
                } else renderMessages(activeMessages)
            }
        }
    }

    private fun openConversation(conversation: CoreChatConversation, forceReload: Boolean = false) {
        // The right pane is always made visible first; in split layouts this
        // leaves the conversation list in place and opens the thread alongside it.
        rightPanel.isVisible = true
        activeConversationId = conversation.id
        activeRecipientId = 0L
        activeTeacherResolved = false
        activeTitle = ChatRepository.conversationTitle(conversation, currentUserId, requireContext())
        showThreadPanel()
        conversationName.text = activeTitle
        conversationSubtitle.text = getString(R.string.chat_teacher_subtitle)
        val cached = chatViewModel.cachedMessages(conversation.id)
        if (cached != null && !forceReload) {
            progressMessages.isVisible = false
            recyclerMessages.isVisible = true
            activeMessages = cached.messages
            renderMessages(cached.messages)
            chatViewModel.markRead(requireContext(), conversation.id)
        } else {
            loadConversationMessages(conversation.id, forceReload)
        }
    }

    private fun loadConversationMessages(conversationId: Long, forceReload: Boolean = false) {
        if (!forceReload) {
            val cached = chatViewModel.cachedMessages(conversationId)
            if (cached != null) {
                activeMessages = cached.messages
                if (cached.members.isNotEmpty()) {
                    activeTitle = cached.members.firstOrNull { it.id != currentUserId }
                        ?.fullName?.takeIf { it.isNotBlank() } ?: activeTitle
                }
                conversationName.text = activeTitle
                progressMessages.isVisible = false
                recyclerMessages.isVisible = true
                renderMessages(cached.messages)
                chatViewModel.markRead(requireContext(), conversationId)
                return
            }
        }
        progressMessages.isVisible = true
        recyclerMessages.isVisible = false
        val appContext = requireContext().applicationContext
        val request = chatViewModel.fetchMessages(appContext, conversationId, forceReload)
        lifecycleScope.launch {
            when (val result = request.await()) {
                is CoreResult.Success -> {
                    val messages = result.data.messages.toList()
                    if (activeConversationId != conversationId) return@launch
                    activeMessages = messages
                    if (result.data.members.isNotEmpty()) {
                        activeTitle = result.data.members.firstOrNull { it.id != currentUserId }
                            ?.fullName?.takeIf { it.isNotBlank() } ?: activeTitle
                    }
                    // The result is cached by the ViewModel even if this Fragment's
                    // view is destroyed while the request is in flight.
                    chatViewModel.markRead(appContext, conversationId)
                    conversations = conversations.map {
                        if (it.id == conversationId) it.copy(unreadCount = 0L, isRead = true) else it
                    }
                    if (view == null) return@launch
                    conversationName.text = activeTitle
                    progressMessages.isVisible = false
                    recyclerMessages.isVisible = true
                    renderMessages(messages)
                    conversationAdapter.submitList(conversations, currentUserId)
                }
                is CoreResult.Error -> {
                    if (activeConversationId == conversationId && view != null) {
                        progressMessages.isVisible = false
                        recyclerMessages.isVisible = true
                        showError(getString(R.string.chat_loading_error, result.message))
                    }
                }
            }
        }
    }

    private fun loadTeachers(forceRefresh: Boolean = false) {
        showNewPanel()
        noTeachers.isVisible = false
        noTeachers.setText(R.string.chat_no_teachers)
        val cached = if (forceRefresh) null else chatViewModel.cachedTeachers()
        if (cached != null) {
            progressTeachers.isVisible = false
            teacherAdapter.submitList(cached)
            noTeachers.isVisible = cached.isEmpty()
            return
        }
        progressTeachers.isVisible = true
        teacherAdapter.submitList(emptyList())
        val appContext = requireContext().applicationContext
        lifecycleScope.launch {
            when (val result = chatViewModel.fetchTeachers(appContext, forceRefresh).await()) {
                is CoreResult.Success -> {
                    if (view == null) return@launch
                    progressTeachers.isVisible = false
                    teacherAdapter.submitList(result.data)
                    noTeachers.isVisible = result.data.isEmpty()
                }
                is CoreResult.Error -> {
                    if (view != null) {
                        progressTeachers.isVisible = false
                        noTeachers.isVisible = true
                        noTeachers.text = getString(R.string.chat_loading_error, result.message)
                    }
                }
            }
        }
    }

    private fun restoreTeacherChat() {
        showThreadPanel()
        conversationName.text = activeTitle
        conversationSubtitle.text = getString(R.string.chat_teacher_subtitle)
        val teacher = CoreChatTeacher(id = activeRecipientId, fullName = activeTitle)
        val cached = chatViewModel.cachedTeacherChat(activeRecipientId)
        when {
            cached != null -> applyTeacherChatResult(teacher, cached)
            activeTeacherResolved && activeMessages.isNotEmpty() -> {
                progressMessages.isVisible = false
                recyclerMessages.isVisible = true
                renderMessages(activeMessages)
            }
            else -> openTeacherChat(teacher)
        }
    }

    private fun openTeacherChat(teacher: CoreChatTeacher) {
        activeRecipientId = teacher.id
        activeConversationId = 0L
        activeTitle = teacher.fullName
        activeTeacherResolved = false
        showThreadPanel()
        conversationName.text = teacher.fullName
        conversationSubtitle.text = getString(R.string.chat_teacher_subtitle)

        val cached = chatViewModel.cachedTeacherChat(teacher.id)
        if (cached != null) {
            applyTeacherChatResult(teacher, cached)
            return
        }
        progressMessages.isVisible = true
        recyclerMessages.isVisible = false
        renderMessages(emptyList())

        val appContext = requireContext().applicationContext
        val request = chatViewModel.openTeacherChat(appContext, teacher.id)
        lifecycleScope.launch {
            when (val result = request.await()) {
                is CoreResult.Success -> {
                    if (activeRecipientId != teacher.id) return@launch
                    applyTeacherChatResult(teacher, result.data)
                }
                is CoreResult.Error -> {
                    if (activeRecipientId == teacher.id && view != null) {
                        progressMessages.isVisible = false
                        recyclerMessages.isVisible = true
                        showError(getString(R.string.chat_loading_error, result.message))
                    }
                }
            }
        }
    }

    private fun applyTeacherChatResult(teacher: CoreChatTeacher, data: com.marinov.openfei.core.CoreChatOpenData) {
        if (activeRecipientId != teacher.id) return
        activeConversationId = data.conversationId
        activeMessages = data.messages.toList()
        if (activeConversationId > 0L) {
            activeRecipientId = 0L
            chatViewModel.cacheMessages(
                activeConversationId,
                com.marinov.openfei.core.CoreChatMessagesData(
                    conversationId = activeConversationId,
                    members = data.members,
                    messages = activeMessages
                )
            )
            chatViewModel.markRead(requireContext().applicationContext, activeConversationId)
        }
        activeTeacherResolved = true
        if (view == null) return
        progressMessages.isVisible = false
        recyclerMessages.isVisible = true
        renderMessages(activeMessages)
        conversationSubtitle.text = teacher.courses.firstOrNull().orEmpty()
    }

    private fun sendCurrentMessage() {
        val text = messageInput.text?.toString()?.trim().orEmpty()
        if (sending || text.isEmpty() || (activeConversationId <= 0L && activeRecipientId <= 0L)) return
        sending = true
        sendButton.isEnabled = false
        val sentConversationId = activeConversationId
        val sentRecipientId = activeRecipientId
        val appContext = requireContext().applicationContext
        val request = chatViewModel.sendMessage(
            appContext, sentConversationId, sentRecipientId, text
        )
        lifecycleScope.launch {
            try {
                when (val result = request.await()) {
                    is CoreResult.Success -> {
                        draftMessage = ""
                        activeConversationId = result.data.conversationId
                        activeRecipientId = 0L
                        activeTeacherResolved = false
                        chatViewModel.invalidateAfterSend(activeConversationId, sentRecipientId)
                        if (view != null) {
                            messageInput.setText("")
                            progressMessages.isVisible = true
                            recyclerMessages.isVisible = false
                        }
                        loadChats(keepCurrent = true, forceRefresh = true)
                    }
                    is CoreResult.Error -> {
                        if (view != null) showError(getString(R.string.chat_send_error, result.message))
                    }
                }
            } finally {
                sending = false
                if (view != null) sendButton.isEnabled = true
            }
        }
    }

    private fun renderMessages(messages: List<CoreChatMessage>) {
        activeMessages = messages.toList()
        messageAdapter.submitList(messages.sortedBy { it.timeCreated })
        val restoredState = pendingMessagesLayoutState
        pendingMessagesLayoutState = null
        recyclerMessages.post {
            if (restoredState != null) {
                recyclerMessages.layoutManager?.onRestoreInstanceState(restoredState)
            } else if (messages.isNotEmpty()) {
                recyclerMessages.scrollToPosition(messageAdapter.itemCount - 1)
            }
        }
    }

    private fun showListPanel() {
        showingThread = false
        showingNewPanel = false
        activeConversationId = 0L
        activeRecipientId = 0L
        listPanel.isVisible = true
        if (!splitMode) rightPanel.isVisible = false
        showEmptyPanel()
        updateBackHandling()
    }

    private fun showEmptyPanel() {
        emptyPanel.isVisible = true
        threadPanel.isVisible = false
        newPanel.isVisible = false
        updateBackHandling()
    }

    private fun showThreadPanel() {
        showingThread = true
        showingNewPanel = false
        rightPanel.isVisible = true
        if (!splitMode) listPanel.isVisible = false
        emptyPanel.isVisible = false
        newPanel.isVisible = false
        threadPanel.isVisible = true
        threadPanel.bringToFront()
        updateBackHandling()
    }

    private fun showNewPanel() {
        showingThread = false
        showingNewPanel = true
        activeConversationId = 0L
        activeRecipientId = 0L
        rightPanel.isVisible = true
        if (!splitMode) listPanel.isVisible = false
        emptyPanel.isVisible = false
        threadPanel.isVisible = false
        newPanel.isVisible = true
        newPanel.bringToFront()
        updateBackHandling()
    }

    private fun updateBackHandling() {
        backCallback?.isEnabled = !splitMode && rightPanel.isVisible
    }

    private fun showError(message: String) {
        val root = view ?: return
        Snackbar.make(root, message, Snackbar.LENGTH_LONG).show()
    }
}

private class ConversationAdapter(
    private val onClick: (CoreChatConversation) -> Unit
) : RecyclerView.Adapter<ConversationAdapter.Holder>() {
    private var items: List<CoreChatConversation> = emptyList()
    private var userId: Long = 0L

    fun submitList(newItems: List<CoreChatConversation>, currentUserId: Long) {
        items = newItems.toList()
        userId = currentUserId
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(createChatRow(parent, withBadge = true))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        val name = ChatRepository.conversationTitle(item, userId, holder.itemView.context)
        val last = item.messages.maxByOrNull { it.timeCreated }
        holder.bind(name, last?.text.orEmpty(), item.unreadCount, item)
    }

    override fun getItemCount(): Int = items.size

    inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
        private val avatar = view.findViewById<TextView>(ROW_AVATAR)
        private val title = view.findViewById<TextView>(ROW_TITLE)
        private val preview = view.findViewById<TextView>(ROW_SUBTITLE)
        private val badge = view.findViewById<TextView>(ROW_BADGE)
        fun bind(name: String, message: String, unread: Long, item: CoreChatConversation) {
            itemView.isEnabled = true
            itemView.isClickable = true
            itemView.isFocusable = true
            title.text = name
            avatar.text = name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
            preview.text = ChatRepository.toPlainText(message)
            .ifBlank { itemView.context.getString(R.string.chat_empty_message) }
            badge.isVisible = unread > 0L
            badge.text = if (unread > 99L) "99+" else unread.toString()
            itemView.setOnClickListener { onClick(item) }
        }
    }
}

private class TeacherAdapter(
    private val onClick: (CoreChatTeacher) -> Unit
) : RecyclerView.Adapter<TeacherAdapter.Holder>() {
    private var items: List<CoreChatTeacher> = emptyList()

    fun submitList(newItems: List<CoreChatTeacher>) {
        items = newItems.toList()
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(createChatRow(parent, withBadge = false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val teacher = items[position]
        holder.bind(teacher) { onClick(teacher) }
    }

    override fun getItemCount(): Int = items.size

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        private val avatar = view.findViewById<TextView>(ROW_AVATAR)
        private val title = view.findViewById<TextView>(ROW_TITLE)
        private val preview = view.findViewById<TextView>(ROW_SUBTITLE)
        private val badge = view.findViewById<TextView>(ROW_BADGE)
        fun bind(teacher: CoreChatTeacher, click: () -> Unit) {
            itemView.isEnabled = true
            itemView.isClickable = true
            itemView.isFocusable = true
            title.text = teacher.fullName
            avatar.text = teacher.fullName.firstOrNull()?.uppercaseChar()?.toString() ?: "?"
            preview.text = teacher.courses.joinToString(" • ")
            badge.isVisible = false
            itemView.setOnClickListener { click() }
        }
    }
}

private class MessageAdapter(
    private val currentUserId: () -> Long
) : RecyclerView.Adapter<MessageAdapter.Holder>() {
    private var items: List<CoreChatMessage> = emptyList()

    fun submitList(newItems: List<CoreChatMessage>) {
        items = newItems.toList()
        notifyDataSetChanged()
    }

    override fun getItemViewType(position: Int): Int =
        if (items[position].userIdFrom == currentUserId()) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val context = parent.context
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = if (viewType == 1) Gravity.END else Gravity.START
            setPadding(0, dp(context, 3), 0, dp(context, 3))
        }
        val card = MaterialCardView(context).apply {
            radius = dp(context, 20).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                width = ViewGroup.LayoutParams.WRAP_CONTENT
                marginStart = dp(context, 28)
                marginEnd = dp(context, 28)
            }
        }
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 8))
        }
        val text = TextView(context).apply {
            textSize = 15f
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface))
            maxWidth = dp(context, 340)
        }
        val time = TextView(context).apply {
            textSize = 11f
            gravity = Gravity.END
            setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
        }
        body.addView(text)
        body.addView(time, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 3) })
        card.addView(body)
        row.addView(card)
        return Holder(row, card, text, time)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val item = items[position]
        val own = item.userIdFrom == currentUserId()
        holder.card.setCardBackgroundColor(
            MaterialColors.getColor(
                holder.card,
                if (own) com.google.android.material.R.attr.colorPrimaryContainer
                else com.google.android.material.R.attr.colorSurfaceVariant
            )
        )
        holder.text.text = ChatRepository.toPlainText(item.text)
        holder.time.text = runCatching {
            Instant.ofEpochSecond(item.timeCreated).atZone(ZoneId.systemDefault())
                .format(DateTimeFormatter.ofPattern("HH:mm", Locale.getDefault()))
        }.getOrDefault("")
    }

    override fun getItemCount(): Int = items.size

    class Holder(
        view: View,
        val card: MaterialCardView,
        val text: TextView,
        val time: TextView
    ) : RecyclerView.ViewHolder(view)
}

private const val STATE_CONVERSATION_ID = "chat_state_conversation_id"
private const val STATE_RECIPIENT_ID = "chat_state_recipient_id"
private const val STATE_TITLE = "chat_state_title"
private const val STATE_SHOWING_THREAD = "chat_state_showing_thread"
private const val STATE_SHOWING_NEW = "chat_state_showing_new"
private const val STATE_TEACHER_RESOLVED = "chat_state_teacher_resolved"
private const val STATE_DRAFT = "chat_state_draft"
private const val STATE_MESSAGES_LAYOUT = "chat_state_messages_layout"

private const val ROW_AVATAR = 0x00F101
private const val ROW_TITLE = 0x00F102
private const val ROW_SUBTITLE = 0x00F103
private const val ROW_BADGE = 0x00F104

private fun createChatRow(parent: ViewGroup, withBadge: Boolean): View {
    val context = parent.context
    val card = MaterialCardView(context).apply {
        radius = dp(context, 22).toFloat()
        cardElevation = 0f
        strokeWidth = 0
        isClickable = true
        isFocusable = true
        foreground = ContextCompat.getDrawable(context, android.R.drawable.list_selector_background)
        setCardBackgroundColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceVariant))
        layoutParams = RecyclerView.LayoutParams(-1, -2).apply {
            bottomMargin = dp(context, 7)
        }
    }
    val line = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = false
        isFocusable = false
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        setPadding(dp(context, 12), dp(context, 11), dp(context, 12), dp(context, 11))
    }
    val avatarBackground = MaterialColors.getColor(parent, com.google.android.material.R.attr.colorPrimaryContainer)
    val avatarForeground = MaterialColors.getColor(parent, com.google.android.material.R.attr.colorOnPrimaryContainer)
    val badgeBackground = MaterialColors.getColor(parent, androidx.appcompat.R.attr.colorPrimary)
    val badgeForeground = MaterialColors.getColor(parent, com.google.android.material.R.attr.colorOnPrimary)
    val avatar = TextView(context).apply {
        id = ROW_AVATAR
        gravity = Gravity.CENTER
        textSize = 18f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(avatarForeground)
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(avatarBackground)
        }
    }
    line.addView(avatar, LinearLayout.LayoutParams(dp(context, 48), dp(context, 48)))

    val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    val title = TextView(context).apply {
        id = ROW_TITLE
        textSize = 15.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface))
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }
    val subtitle = TextView(context).apply {
        id = ROW_SUBTITLE
        textSize = 13f
        setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant))
        maxLines = 2
        ellipsize = TextUtils.TruncateAt.END
    }
    column.addView(title)
    column.addView(subtitle, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(context, 3) })
    line.addView(column, LinearLayout.LayoutParams(0, -2, 1f).apply {
        marginStart = dp(context, 12)
        marginEnd = dp(context, 8)
    })

    val badge = TextView(context).apply {
        id = ROW_BADGE
        gravity = Gravity.CENTER
        textSize = 11f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(badgeForeground)
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(badgeBackground)
        }
        visibility = if (withBadge) View.GONE else View.GONE
    }
    line.addView(badge, LinearLayout.LayoutParams(dp(context, 24), dp(context, 24)))
    card.addView(line)
    return card
}

private fun dp(context: android.content.Context, value: Int): Int =
    (value * context.resources.displayMetrics.density).toInt()
