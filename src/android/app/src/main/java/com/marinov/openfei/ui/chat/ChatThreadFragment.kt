package com.marinov.openfei.ui.chat

import android.app.Activity
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.marinov.openfei.R
import com.marinov.openfei.data.ChatRepository
import com.marinov.openfei.data.DownloadsPublisher
import com.marinov.openfei.ui.main.MainActivity
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class ChatThreadFragment : Fragment(), ChatFragment.Refreshable {

    companion object {
        private const val ARG_CONV = "conv_id"
        private const val ARG_TEACHER = "teacher_id"
        private const val ARG_TITLE = "title"
        private const val POLL_INTERVAL_MS = 10_000L
        fun newInstance(conversationId: Long, teacherId: Long, title: String) =
            ChatThreadFragment().apply {
                arguments = Bundle().apply {
                    putLong(ARG_CONV, conversationId)
                    putLong(ARG_TEACHER, teacherId)
                    putString(ARG_TITLE, title)
                }
            }
    }

    private val vm: ChatViewModel by lazy { ViewModelProvider(requireParentFragment())[ChatViewModel::class.java] }
    private val nav get() = (parentFragment as? ChatFragment)?.chatNavigator

    private var convId = 0L
    private var teacherId = 0L
    private var argTitle = ""
    private var peerId = 0L
    private var collectJob: Job? = null
    private var pollJob: Job? = null
    private var lastRowCount = 0
    private var exporting = false

    private lateinit var root: View
    private lateinit var recycler: RecyclerView
    private lateinit var progress: ProgressBar
    private lateinit var emptyText: TextView
    private lateinit var name: TextView
    private lateinit var subtitle: TextView
    private lateinit var input: TextInputEditText
    private lateinit var send: MaterialButton
    private lateinit var more: ImageButton
    private lateinit var adapter: MessageAdapter

    private val tonePicker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK || !isAdded) return@registerForActivityResult
        @Suppress("DEPRECATION")
        val uri = result.data?.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
        ChatAudio.setTone(requireContext(), toneKey(), uri?.toString() ?: ChatAudio.TONE_SILENT)
        Toast.makeText(requireContext(), R.string.chat_tone_saved, Toast.LENGTH_SHORT).show()
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_chat_thread, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        convId = savedInstanceState?.getLong(ARG_CONV) ?: arguments?.getLong(ARG_CONV, 0L) ?: 0L
        teacherId = savedInstanceState?.getLong(ARG_TEACHER) ?: arguments?.getLong(ARG_TEACHER, 0L) ?: 0L
        argTitle = savedInstanceState?.getString(ARG_TITLE) ?: arguments?.getString(ARG_TITLE).orEmpty()
        peerId = teacherId

        root = view.findViewById(R.id.chat_thread_root)
        recycler = view.findViewById(R.id.recycler_messages)
        progress = view.findViewById(R.id.progress_messages)
        emptyText = view.findViewById(R.id.txt_thread_empty)
        name = view.findViewById(R.id.txt_conversation_name)
        subtitle = view.findViewById(R.id.txt_conversation_subtitle)
        input = view.findViewById(R.id.edit_chat_message)
        send = view.findViewById(R.id.btn_send_chat)
        more = view.findViewById(R.id.btn_chat_more)

        val pl = root.paddingLeft; val pt = root.paddingTop; val pr = root.paddingRight
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()).bottom
            v.setPadding(pl, pt, pr, maxOf(ime, bars))
            if (ime > 0) recycler.post {
                if (isAdded && adapter.itemCount > 0) recycler.scrollToPosition(adapter.itemCount - 1)
            }
            insets
        }
        ViewCompat.requestApplyInsets(root)

        adapter = MessageAdapter(
            onRetry = { localId -> vm.retry(convId, teacherId, localId) },
            onLongPress = { row -> onMessageLongPress(row) }
        )
        recycler.layoutManager = LinearLayoutManager(requireContext()).apply { stackFromEnd = true }
        recycler.adapter = adapter

        name.text = argTitle
        view.findViewById<ImageButton>(R.id.btn_chat_back).setOnClickListener { nav?.closeDetail() }
        more.setOnClickListener { showOverflow(it) }
        send.setOnClickListener { sendCurrent() }
        input.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) { sendCurrent(); true } else false
        }
        input.setText(vm.getDraft(key()))
        input.doAfterTextChanged { vm.setDraft(key(), it?.toString().orEmpty()) }
        emptyText.setOnClickListener {
            if (vm.threadState(key()).value.error != null) vm.openThread(convId, teacherId, argTitle, true)
        }

        observe(key())
        vm.openThread(convId, teacherId, argTitle, force = false)
    }

    override fun onStart() {
        super.onStart()
        ChatPresence.enterConversation(convId, peerId)
        startPolling()
    }

    override fun onStop() {
        pollJob?.cancel(); pollJob = null
        ChatPresence.leaveConversation()
        super.onStop()
    }

    private fun startPolling() {
        pollJob?.cancel()
        pollJob = viewLifecycleOwner.lifecycleScope.launch {
            while (isActive) {
                if (convId > 0L && ChatPresence.isForeground &&
                    viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                ) vm.pollConversation(convId)
                delay(POLL_INTERVAL_MS)
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong(ARG_CONV, convId)
        outState.putLong(ARG_TEACHER, if (teacherId > 0L) teacherId else peerId)
        outState.putString(ARG_TITLE, argTitle)
        super.onSaveInstanceState(outState)
    }

    private fun key() = if (convId > 0L) "c$convId" else "t$teacherId"
    private fun toneKey() = ChatAudio.toneKey(peerId, convId)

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
        val novoPeer = if (teacherId > 0L) teacherId
        else st.members.firstOrNull { it.id != myId && it.id > 0L }?.id ?: 0L
        if (novoPeer != peerId) {
            peerId = novoPeer
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                ChatPresence.enterConversation(convId, peerId)
            }
        }

        val rows = mutableListOf<ChatRow>()
        var divider = false
        var prevSender = -1L
        var lastDay = ""
        st.messages.sortedBy { it.timeCreated }.forEach { m ->
            val dia = chatDayKey(m.timeCreated)
            if (dia != lastDay) {
                rows.add(ChatRow.Date("d$dia", chatDateLabel(requireView(), m.timeCreated)))
                lastDay = dia
            }
            val own = myId > 0L && m.userIdFrom == myId
            val unread = st.unreadIds.contains(m.id)
            if (unread && !divider) { rows.add(ChatRow.UnreadDivider); divider = true }
            val sender = if (!own && m.userIdFrom != prevSender) {
                st.members.firstOrNull { it.id == m.userIdFrom }?.fullName?.takeIf { it.isNotBlank() }
            } else null
            prevSender = m.userIdFrom
            val status = if (own) (if (m.timeRead > 0L) MessageAdapter.STATUS_READ else MessageAdapter.STATUS_SENT) else 0
            rows.add(
                ChatRow.Message(
                    key = "m${m.id}", messageId = m.id, text = ChatRepository.toPlainText(m.text),
                    time = m.timeCreated, own = own, unread = unread, sender = sender, status = status
                )
            )
        }
        st.pending.forEach { p ->
            rows.add(
                ChatRow.Message(
                    key = "p${p.localId}", messageId = 0L, text = p.text, time = p.time, own = true,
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
        } else emptyText.setText(R.string.chat_empty_message)
        if (!st.loading) (activity as? MainActivity)?.setRefreshing(false)
    }

    /** Segurar a mensagem: apagar para mim / para todos (ou descartar rascunho). */
    private fun onMessageLongPress(row: ChatRow.Message) {
        val local = row.retryLocalId
        if (local != null) {
            nav?.confirmDiscardPending { vm.discardPending(convId, teacherId, local) }
            return
        }
        if (convId <= 0L || row.messageId <= 0L) return
        nav?.confirmDeleteMessage(convId, row.messageId, row.own)
    }

    private fun sendCurrent() {
        val text = input.text?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return
        if (convId <= 0L && teacherId <= 0L) return
        input.setText("")
        vm.setDraft(key(), "")
        vm.send(convId, teacherId, argTitle, text)
    }

    private fun showOverflow(anchor: View) {
        val popup = PopupMenu(requireContext(), anchor)
        popup.menuInflater.inflate(R.menu.menu_chat_thread, popup.menu)
        popup.menu.findItem(R.id.action_chat_delete)?.isVisible = convId > 0L
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_chat_export -> { exportar(); true }
                R.id.action_chat_tone -> { escolherToque(); true }
                R.id.action_chat_delete -> {
                    nav?.confirmDeleteConversation(convId, name.text.toString()); true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun exportar() {
        val st = vm.threadState(key()).value
        if (exporting) return
        if (st.messages.isEmpty()) {
            Toast.makeText(requireContext(), R.string.chat_export_empty, Toast.LENGTH_SHORT).show()
            return
        }
        exporting = true
        val titulo = st.title.ifBlank { argTitle }
        val appCtx = requireContext().applicationContext
        Toast.makeText(appCtx, R.string.chat_export_generating, Toast.LENGTH_SHORT).show()
        viewLifecycleOwner.lifecycleScope.launch {
            val uri = ChatExporter.exportar(appCtx, titulo, st.messages, st.members, vm.listState.value.userId)
            exporting = false
            if (!isAdded) return@launch
            if (uri == null) {
                Toast.makeText(appCtx, R.string.chat_export_error, Toast.LENGTH_LONG).show()
                return@launch
            }
            Toast.makeText(
                appCtx,
                if (DownloadsPublisher.foiParaDownloads(uri)) R.string.chat_export_done
                else R.string.chat_export_done_app,
                Toast.LENGTH_LONG
            ).show()
            runCatching {
                val share = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_SUBJECT, titulo)
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                startActivity(Intent.createChooser(share, getString(R.string.chat_export_share)))
            }
        }
    }

    private fun escolherToque() {
        val ctx = requireContext()
        val raws = ChatAudio.rawNames(ctx)
        val rotulos = mutableListOf(getString(R.string.chat_tone_default))
        val valores = mutableListOf<String?>(null)
        raws.forEach { nome ->
            rotulos.add(nome.replace('_', ' ').replaceFirstChar { it.uppercaseChar() })
            valores.add(ChatAudio.rawUri(ctx, nome)?.toString())
        }
        rotulos.add(getString(R.string.chat_tone_silent)); valores.add(ChatAudio.TONE_SILENT)
        rotulos.add(getString(R.string.chat_tone_system)); valores.add("__system__")

        AlertDialog.Builder(ctx)
            .setTitle(getString(R.string.chat_tone_title, name.text))
            .setItems(rotulos.toTypedArray()) { _, which ->
                when (val v = valores[which]) {
                    "__system__" -> abrirSeletorSistema()
                    else -> {
                        ChatAudio.setTone(ctx, toneKey(), v)
                        Toast.makeText(ctx, R.string.chat_tone_saved, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton(R.string.cancelar, null)
            .show()
    }

    private fun abrirSeletorSistema() {
        val atual = ChatAudio.tone(requireContext(), toneKey())
        val intent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
            putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_NOTIFICATION)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
            putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
            putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, getString(R.string.chat_tone_menu))
            if (atual != null && atual != ChatAudio.TONE_SILENT && atual.startsWith("content://")) {
                putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, Uri.parse(atual))
            }
        }
        runCatching { tonePicker.launch(intent) }
    }

    override fun refreshFromSwipe() = Unit
}