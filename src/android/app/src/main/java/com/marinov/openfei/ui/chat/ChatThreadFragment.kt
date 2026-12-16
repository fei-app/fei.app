package com.marinov.openfei.ui.chat

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.marinov.openfei.R
import com.marinov.openfei.data.ChatRepository
import com.marinov.openfei.ui.main.MainActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Conversa (existente ou nova com professor). Sem cabeçalho "Chat"/"Nova conversa". */
class ChatThreadFragment : Fragment(), ChatFragment.Refreshable {

    companion object {
        private const val ARG_CONV = "conv_id"
        private const val ARG_TEACHER = "teacher_id"
        private const val ARG_TITLE = "title"
        fun newInstance(conversationId: Long, teacherId: Long, title: String) =
            ChatThreadFragment().apply {
                arguments = Bundle().apply {
                    putLong(ARG_CONV, conversationId)
                    putLong(ARG_TEACHER, teacherId)
                    putString(ARG_TITLE, title)
                }
            }
    }

    private val vm: ChatViewModel by lazy {
        ViewModelProvider(requireParentFragment())[ChatViewModel::class.java]
    }
    private val nav get() = (parentFragment as? ChatFragment)?.chatNavigator

    private var convId = 0L
    private var teacherId = 0L
    private var argTitle = ""
    private var collectJob: Job? = null
    private var lastRowCount = 0

    private lateinit var recycler: RecyclerView
    private lateinit var progress: ProgressBar
    private lateinit var emptyText: TextView
    private lateinit var name: TextView
    private lateinit var subtitle: TextView
    private lateinit var input: TextInputEditText
    private lateinit var send: MaterialButton
    private lateinit var adapter: MessageAdapter

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_chat_thread, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        convId = savedInstanceState?.getLong(ARG_CONV) ?: arguments?.getLong(ARG_CONV, 0L) ?: 0L
        teacherId = savedInstanceState?.getLong(ARG_TEACHER) ?: arguments?.getLong(ARG_TEACHER, 0L) ?: 0L
        argTitle = savedInstanceState?.getString(ARG_TITLE) ?: arguments?.getString(ARG_TITLE).orEmpty()

        recycler = view.findViewById(R.id.recycler_messages)
        progress = view.findViewById(R.id.progress_messages)
        emptyText = view.findViewById(R.id.txt_thread_empty)
        name = view.findViewById(R.id.txt_conversation_name)
        subtitle = view.findViewById(R.id.txt_conversation_subtitle)
        input = view.findViewById(R.id.edit_chat_message)
        send = view.findViewById(R.id.btn_send_chat)

        adapter = MessageAdapter { localId -> vm.retry(convId, teacherId, localId) }
        recycler.layoutManager = LinearLayoutManager(requireContext()).apply { stackFromEnd = true }
        recycler.adapter = adapter

        name.text = argTitle
        view.findViewById<ImageButton>(R.id.btn_chat_back).setOnClickListener { nav?.closeDetail() }
        send.setOnClickListener { sendCurrent() }
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) { sendCurrent(); true } else false
        }
        // Rascunho persistido no ViewModel (sobrevive à rotação/recriação).
        input.setText(vm.getDraft(key()))
        input.doAfterTextChanged { vm.setDraft(key(), it?.toString().orEmpty()) }
        emptyText.setOnClickListener {
            if (vm.threadState(key()).value.error != null) vm.openThread(convId, teacherId, argTitle, true)
        }

        observe(key())
        vm.openThread(convId, teacherId, argTitle, force = false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong(ARG_CONV, convId)
        outState.putLong(ARG_TEACHER, teacherId)
        outState.putString(ARG_TITLE, argTitle)
        super.onSaveInstanceState(outState)
    }

    private fun key() = if (convId > 0L) "c$convId" else "t$teacherId"

    private fun observe(k: String) {
        collectJob?.cancel()
        collectJob = viewLifecycleOwner.lifecycleScope.launch {
            vm.threadState(k).collect { st ->
                if (!isAdded) return@collect
                if (st.conversationId > 0L && convId <= 0L) {
                    val oldKey = key()
                    convId = st.conversationId
                    vm.setDraft(key(), vm.getDraft(oldKey))
                    nav?.onThreadConversationResolved(convId, st.title.ifBlank { argTitle })
                    observe(key())
                    return@collect
                }
                render(st)
            }
        }
    }

    private fun render(st: ChatViewModel.ThreadState) {
        name.text = st.title.ifBlank { argTitle }
        subtitle.text = st.subtitle
        subtitle.visibility = if (st.subtitle.isBlank()) View.GONE else View.VISIBLE
        send.isEnabled = !st.sending

        val myId = vm.listState.value.userId
        val sorted = st.messages.sortedBy { it.timeCreated }
        val rows = mutableListOf<ChatRow>()
        var divider = false
        var prevSender = -1L
        for ((id, userIdFrom, text, timeCreated, timeRead) in sorted) {
            val own = myId > 0L && userIdFrom == myId
            val unread = st.unreadIds.contains(id)
            if (unread && !divider) { rows.add(ChatRow.UnreadDivider); divider = true }
            val sender = if (!own && userIdFrom != prevSender) {
                st.members.firstOrNull { it.id == userIdFrom }?.fullName?.takeIf { it.isNotBlank() }
            } else null
            prevSender = userIdFrom
            val status = if (own) (if (timeRead > 0L) MessageAdapter.STATUS_READ else MessageAdapter.STATUS_SENT) else 0
            rows.add(
                ChatRow.Message(
                    key = "m$id", text = ChatRepository.toPlainText(text),
                    time = timeCreated, own = own, unread = unread,
                    sender = sender, status = status
                )
            )
        }
        st.pending.forEach { p ->
            rows.add(
                ChatRow.Message(
                    key = "p${p.localId}", text = p.text, time = p.time, own = true,
                    unread = false, sender = null,
                    status = if (p.failed) MessageAdapter.STATUS_FAILED else MessageAdapter.STATUS_SENDING,
                    retryLocalId = p.localId
                )
            )
        }
        adapter.submitList(rows)
        if (rows.size > lastRowCount) {
            recycler.post { if (isAdded && adapter.itemCount > 0) recycler.scrollToPosition(adapter.itemCount - 1) }
        }
        lastRowCount = rows.size

        val showProgress = st.loading && rows.isEmpty()
        progress.isVisible = showProgress
        recycler.isVisible = !showProgress
        emptyText.visibility = when {
            showProgress || rows.isNotEmpty() -> View.GONE
            st.error != null || st.ready -> View.VISIBLE
            else -> View.GONE
        }
        if (st.error != null && rows.isEmpty()) {
            emptyText.text = getString(R.string.chat_loading_error, st.error)
        } else {
            emptyText.setText(R.string.chat_empty_message)
        }
        if (!st.loading) (activity as? MainActivity)?.setRefreshing(false)
    }

    private fun sendCurrent() {
        val text = input.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        if (convId <= 0L && teacherId <= 0L) return
        input.setText("")
        vm.setDraft(key(), "")
        vm.send(convId, teacherId, argTitle, text)
    }

    override fun refreshFromSwipe() = vm.openThread(convId, teacherId, argTitle, force = true)
}