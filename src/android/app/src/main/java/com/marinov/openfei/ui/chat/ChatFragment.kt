package com.marinov.openfei.ui.chat

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.behavior.HideBottomViewOnScrollBehavior
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.marinov.openfei.R
import com.marinov.openfei.background.Notifications
import com.marinov.openfei.ui.main.MainActivity
import kotlinx.coroutines.launch

class ChatFragment : Fragment(), MainActivity.RefreshableFragment {

    companion object {
        private const val ARG_CONVERSATION_ID = "conversation_id"
        private const val TAG_LIST = "chat_list"
        private const val TAG_DETAIL = "chat_detail"
        private const val ST_DETAIL_TYPE = "st_detail_type"
        private const val ST_CONV = "st_conv"
        private const val ST_TEACHER = "st_teacher"
        private const val ST_TITLE = "st_title"
        private const val ST_PENDING_CONV = "st_pending_conv"
        private const val DETAIL_NONE = 0
        private const val DETAIL_THREAD = 1
        private const val DETAIL_TEACHERS = 2
        fun newInstance(conversationId: Long = 0L) = ChatFragment().apply {
            arguments = Bundle().apply { putLong(ARG_CONVERSATION_ID, conversationId) }
        }
    }

    interface Navigator {
        fun openConversation(conversationId: Long, title: String)
        fun openTeacher(teacherId: Long, title: String)
        fun openTeachers()
        fun closeDetail()
        fun onThreadConversationResolved(convId: Long, title: String)
        fun confirmDeleteConversation(conversationId: Long, title: String)
        fun confirmDeleteMessage(conversationId: Long, messageId: Long)
        fun confirmDiscardPending(onConfirm: () -> Unit)
    }

    interface Refreshable { fun refreshFromSwipe() }

    private sealed class Detail {
        data class Thread(val convId: Long, val teacherId: Long, val title: String) : Detail()
        object Teachers : Detail()
    }

    private val vm: ChatViewModel by lazy { ViewModelProvider(this)[ChatViewModel::class.java] }

    private var split = false
    private var rightContainer: FrameLayout? = null
    private var emptyPanel: View? = null
    private var offlineScreen: View? = null
    private var barOffline: View? = null
    private var detail: Detail? = null
    private var savedNavBehavior: CoordinatorLayout.Behavior<View>? = null
    private var pendingConversationId = 0L

    private val navigator = object : Navigator {
        override fun openConversation(conversationId: Long, title: String) {
            cancelarNotificacao(conversationId)
            detail = Detail.Thread(conversationId, 0L, title); render()
        }
        override fun openTeacher(teacherId: Long, title: String) {
            detail = Detail.Thread(0L, teacherId, title); render()
        }
        override fun openTeachers() { detail = Detail.Teachers; render() }
        override fun closeDetail() { detail = null; render() }
        override fun onThreadConversationResolved(convId: Long, title: String) {
            cancelarNotificacao(convId)
            detail = Detail.Thread(convId, 0L, title)
        }
        override fun confirmDeleteConversation(conversationId: Long, title: String) {
            if (!isAdded || conversationId <= 0L) return
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.chat_delete_conversation_title)
                .setMessage(getString(R.string.chat_delete_conversation_msg, title))
                .setPositiveButton(R.string.chat_delete) { _, _ -> vm.deleteConversation(conversationId) }
                .setNegativeButton(R.string.cancelar, null)
                .show()
        }
        override fun confirmDeleteMessage(conversationId: Long, messageId: Long) {
            if (!isAdded || conversationId <= 0L || messageId <= 0L) return
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.chat_delete_message_title)
                .setMessage(R.string.chat_delete_message_msg)
                .setPositiveButton(R.string.chat_delete_message_title) { _, _ ->
                    vm.deleteMessage(conversationId, messageId)
                }
                .setNegativeButton(R.string.cancelar, null)
                .show()
        }
        override fun confirmDiscardPending(onConfirm: () -> Unit) {
            if (!isAdded) return
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.chat_discard_pending_title)
                .setMessage(R.string.chat_discard_pending_msg)
                .setPositiveButton(R.string.chat_discard) { _, _ -> onConfirm() }
                .setNegativeButton(R.string.cancelar, null)
                .show()
        }
    }

    val chatNavigator: Navigator get() = navigator

    fun abrirConversaDireta(conversationId: Long) {
        if (conversationId <= 0L) return
        cancelarNotificacao(conversationId)
        if (view == null) { pendingConversationId = conversationId; return }
        detail = Detail.Thread(conversationId, 0L, tituloFallback())
        render()
    }

    private fun tituloFallback(): String =
        context?.getString(R.string.chat_conversation_fallback).orEmpty()

    private fun cancelarNotificacao(conversationId: Long) {
        if (conversationId <= 0L) return
        val ctx = context?.applicationContext ?: return
        Notifications.cancelChatNotification(ctx, conversationId)
    }

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_chat, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        rightContainer = view.findViewById(R.id.chat_right_container)
        split = rightContainer != null
        emptyPanel = view.findViewById(R.id.chat_empty_panel)
        offlineScreen = view.findViewById(R.id.layout_sem_internet)
        barOffline = view.findViewById(R.id.barOffline)

        if (savedInstanceState != null) {
            detail = when (savedInstanceState.getInt(ST_DETAIL_TYPE, DETAIL_NONE)) {
                DETAIL_THREAD -> Detail.Thread(
                    savedInstanceState.getLong(ST_CONV, 0L),
                    savedInstanceState.getLong(ST_TEACHER, 0L),
                    savedInstanceState.getString(ST_TITLE).orEmpty()
                )
                DETAIL_TEACHERS -> Detail.Teachers
                else -> null
            }
            pendingConversationId = savedInstanceState.getLong(ST_PENDING_CONV, 0L)
        } else {
            val requested = arguments?.getLong(ARG_CONVERSATION_ID, 0L) ?: 0L
            if (requested > 0L) {
                arguments?.putLong(ARG_CONVERSATION_ID, 0L)
                pendingConversationId = requested
            }
        }

        if (pendingConversationId > 0L) {
            val id = pendingConversationId
            pendingConversationId = 0L
            cancelarNotificacao(id)
            detail = Detail.Thread(id, 0L, tituloFallback())
        }

        render()
        lockBottomNav()

        view.findViewById<View>(R.id.btn_tentar_novamente)?.setOnClickListener { retryAll() }
        view.findViewById<View>(R.id.btnLogin)?.setOnClickListener { retryAll() }

        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (detail != null) navigator.closeDetail()
                    else (activity as? MainActivity)?.navigateToHome()
                }
            }
        )

        vm.start()

        viewLifecycleOwner.lifecycleScope.launch {
            vm.listState.collect { st ->
                if (!isAdded) return@collect
                val empty = st.conversations.isEmpty()
                offlineScreen?.visibility =
                    if (st.offline && empty && !st.loading) View.VISIBLE else View.GONE
                barOffline?.visibility = if (st.offline && !empty) View.VISIBLE else View.GONE
                if (!st.loading) (activity as? MainActivity)?.setRefreshing(false)
            }
        }

        // Feedback das exclusões + fechamento do painel se a conversa sumiu.
        viewLifecycleOwner.lifecycleScope.launch {
            vm.events.collect { ev ->
                if (!isAdded) return@collect
                when (ev) {
                    is ChatViewModel.ChatEvent.Feedback ->
                        Toast.makeText(requireContext(), ev.message, Toast.LENGTH_LONG).show()
                    is ChatViewModel.ChatEvent.ConversationRemoved -> {
                        val d = detail
                        if (d is Detail.Thread && d.convId == ev.conversationId) navigator.closeDetail()
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        when (val d = detail) {
            is Detail.Thread -> {
                outState.putInt(ST_DETAIL_TYPE, DETAIL_THREAD)
                outState.putLong(ST_CONV, d.convId)
                outState.putLong(ST_TEACHER, d.teacherId)
                outState.putString(ST_TITLE, d.title)
            }
            Detail.Teachers -> outState.putInt(ST_DETAIL_TYPE, DETAIL_TEACHERS)
            null -> outState.putInt(ST_DETAIL_TYPE, DETAIL_NONE)
        }
        outState.putLong(ST_PENDING_CONV, pendingConversationId)
        super.onSaveInstanceState(outState)
    }

    private fun render() {
        val fm = childFragmentManager
        val d = detail

        if (split) {
            // No layout dividido, a lista é permanente: trocar de conversa deve
            // atualizar apenas o painel da direita, preservando RecyclerView,
            // posição de rolagem e estado visual da coluna esquerda.
            val listFragment = fm.findFragmentByTag(TAG_LIST)
            val detailFragment = fm.findFragmentByTag(TAG_DETAIL)
            val transaction = fm.beginTransaction().setReorderingAllowed(true)
            var changed = false
            var removedDetailFromList = false

            // Ao voltar do modo retrato, o detalhe pode ter sido restaurado no
            // antigo chat_list_container. Libere esse contêiner antes de inserir
            // a lista e mova o detalhe para o painel correto, se necessário.
            if (listFragment == null || listFragment.id != R.id.chat_list_container) {
                if (listFragment != null) {
                    transaction.remove(listFragment)
                    changed = true
                }
                if (detailFragment?.id == R.id.chat_list_container) {
                    transaction.remove(detailFragment)
                    changed = true
                    removedDetailFromList = true
                }
                transaction.add(R.id.chat_list_container, ChatListFragment(), TAG_LIST)
                changed = true
            }

            if (d == null) {
                if (detailFragment != null && !removedDetailFromList) {
                    transaction.remove(detailFragment)
                    changed = true
                }
                emptyPanel?.visibility = View.VISIBLE
            } else {
                emptyPanel?.visibility = View.GONE
                if (removedDetailFromList || detailFragment == null ||
                    detailFragment.id != R.id.chat_right_container
                ) {
                    // Se veio de retrato, o fragmento antigo já foi removido;
                    // em outros casos, retire-o antes de adicioná-lo à direita.
                    if (detailFragment != null && !removedDetailFromList) {
                        transaction.remove(detailFragment)
                        changed = true
                    }
                    transaction.add(R.id.chat_right_container, createDetail(d), TAG_DETAIL)
                    changed = true
                } else {
                    // A seleção mudou: substitua somente o detalhe. A lista não
                    // participa desta transação e permanece anexada à tela.
                    transaction.replace(R.id.chat_right_container, createDetail(d), TAG_DETAIL)
                    changed = true
                }
            }

            if (changed) transaction.commit()
        } else {
            // Em tela estreita há apenas um painel; nele a lista e o detalhe são
            // telas mutuamente exclusivas, então a substituição continua sendo total.
            fm.fragments.toList().forEach {
                fm.beginTransaction().remove(it).commitNowAllowingStateLoss()
            }
            val frag = if (d == null) ChatListFragment() else createDetail(d)
            val tag = if (d == null) TAG_LIST else TAG_DETAIL
            fm.beginTransaction().replace(R.id.chat_list_container, frag, tag).commit()
        }

        (activity as? MainActivity)?.setChatRefreshEnabled(d !is Detail.Thread)
        lockBottomNav()
    }

    private fun createDetail(d: Detail): Fragment = when (d) {
        is Detail.Thread -> ChatThreadFragment.newInstance(d.convId, d.teacherId, d.title)
        Detail.Teachers -> ChatTeachersFragment()
    }

    private fun visibleChild(): Fragment? =
        if (split) childFragmentManager.findFragmentById(R.id.chat_right_container)
            ?: childFragmentManager.findFragmentById(R.id.chat_list_container)
        else childFragmentManager.findFragmentById(R.id.chat_list_container)

    private fun retryAll() {
        vm.refreshList(force = true)
        (visibleChild() as? Refreshable)?.refreshFromSwipe()
    }

    override fun onRefresh() {
        (visibleChild() as? Refreshable)?.refreshFromSwipe() ?: vm.refreshList(force = true)
    }

    private fun lockBottomNav() {
        val container = activity?.findViewById<View>(R.id.bottom_nav_container) ?: return
        val lp = container.layoutParams as? CoordinatorLayout.LayoutParams ?: return
        @Suppress("UNCHECKED_CAST")
        val behavior = lp.behavior as? HideBottomViewOnScrollBehavior<View>
        if (behavior != null) {
            savedNavBehavior = behavior
            behavior.slideDown(container)
            lp.behavior = null
        } else {
            container.animate().cancel()
            val margin = (lp as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: 0
            val off = (container.height + margin).toFloat()
            if (off > 0f) container.translationY = off
        }
    }

    private fun unlockBottomNav() {
        val container = activity?.findViewById<View>(R.id.bottom_nav_container) ?: return
        val lp = container.layoutParams as? CoordinatorLayout.LayoutParams ?: return
        val behavior = savedNavBehavior ?: return
        savedNavBehavior = null
        container.animate().cancel()
        lp.behavior = behavior
        @Suppress("UNCHECKED_CAST")
        (behavior as? HideBottomViewOnScrollBehavior<View>)?.let {
            it.slideDown(container); it.slideUp(container)
        }
    }

    override fun onDestroyView() {
        (activity as? MainActivity)?.setChatRefreshEnabled(true)
        ChatPresence.leaveConversation()
        unlockBottomNav()
        super.onDestroyView()
    }
}