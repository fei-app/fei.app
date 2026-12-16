package com.marinov.openfei.ui.chat

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.marinov.openfei.R
import com.marinov.openfei.core.CoreChatConversation
import com.marinov.openfei.ui.main.MainActivity
import kotlinx.coroutines.launch

/** Lista de conversas — única tela com o cabeçalho "Chat" + "Nova conversa". */
class ChatListFragment : Fragment(), ChatFragment.Refreshable {

    private val vm: ChatViewModel by lazy {
        ViewModelProvider(requireParentFragment())[ChatViewModel::class.java]
    }
    private val nav get() = (parentFragment as? ChatFragment)?.chatNavigator

    private lateinit var recycler: RecyclerView
    private lateinit var empty: TextView
    private lateinit var loading: View
    private lateinit var topProgress: LinearProgressIndicator
    private lateinit var adapter: ConversationAdapter

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_chat_list, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        recycler = view.findViewById(R.id.recycler_chats)
        empty = view.findViewById(R.id.txt_no_chats)
        loading = view.findViewById(R.id.chat_list_loading)
        topProgress = view.findViewById(R.id.chat_list_progress)

        adapter = ConversationAdapter { conv -> onConversationClick(conv) }
        recycler.layoutManager = LinearLayoutManager(requireContext())
        recycler.adapter = adapter

        view.findViewById<MaterialButton>(R.id.btn_new_chat).setOnClickListener {
            nav?.openTeachers()
        }
        empty.setOnClickListener {
            if (vm.listState.value.error != null) vm.refreshList(force = true)
        }

        viewLifecycleOwner.lifecycleScope.launch {
            vm.listState.collect { st ->
                if (!isAdded) return@collect
                adapter.submit(st.conversations, st.userId)

                // Barra fina no topo (padrão Home) quando já há conteúdo e
                // está atualizando em segundo plano. Não sobrepõe a lista.
                topProgress.isVisible = st.loading && st.conversations.isNotEmpty()

                // Spinner central SOMENTE quando não há nada para mostrar.
                val showLoading = st.loading && st.conversations.isEmpty() &&
                        st.error == null && !st.offline
                loading.isVisible = showLoading
                recycler.isVisible = !showLoading && st.conversations.isNotEmpty()
                empty.visibility = when {
                    showLoading || st.conversations.isNotEmpty() || st.loading -> View.GONE
                    st.error != null -> View.VISIBLE
                    st.ready -> View.VISIBLE
                    else -> View.GONE
                }
                if (st.error != null && st.conversations.isEmpty() && !st.loading) {
                    empty.text = getString(R.string.chat_loading_error, st.error)
                } else {
                    empty.setText(R.string.chat_empty)
                }
                if (!st.loading) (activity as? MainActivity)?.setRefreshing(false)
            }
        }
    }

    private fun onConversationClick(conv: CoreChatConversation) {
        val title = com.marinov.openfei.data.ChatRepository.conversationTitle(
            conv, vm.listState.value.userId, requireContext()
        )
        nav?.openConversation(conv.id, title)
    }

    override fun refreshFromSwipe() = vm.refreshList(force = true)
}