package com.marinov.openfei.ui.chat

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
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
import com.google.android.material.textfield.TextInputEditText
import com.marinov.openfei.R
import com.marinov.openfei.core.CoreChatTeacher
import com.marinov.openfei.ui.main.MainActivity
import kotlinx.coroutines.launch
import java.util.Locale

/** Seleção de professor para nova conversa, com busca ao vivo. */
class ChatTeachersFragment : Fragment(), ChatFragment.Refreshable {

    private val vm: ChatViewModel by lazy {
        ViewModelProvider(requireParentFragment())[ChatViewModel::class.java]
    }
    private val nav get() = (parentFragment as? ChatFragment)?.chatNavigator

    private lateinit var recycler: RecyclerView
    private lateinit var empty: TextView
    private lateinit var progress: ProgressBar
    private lateinit var search: TextInputEditText
    private lateinit var adapter: TeacherAdapter
    private var all: List<CoreChatTeacher> = emptyList()
    private var lastError: String? = null
    private var ready = false
    private var loading = false

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_chat_teachers, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        recycler = view.findViewById(R.id.recycler_teachers)
        empty = view.findViewById(R.id.txt_no_teachers)
        progress = view.findViewById(R.id.progress_teachers)
        search = view.findViewById(R.id.edit_chat_search)

        adapter = TeacherAdapter { t -> nav?.openTeacher(t.id, t.fullName) }
        recycler.layoutManager = LinearLayoutManager(requireContext())
        recycler.adapter = adapter

        view.findViewById<ImageButton>(R.id.btn_teachers_back).setOnClickListener { nav?.closeDetail() }
        search.doAfterTextChanged { applyFilter() }
        empty.setOnClickListener { if (lastError != null) vm.refreshTeachers(force = true) }

        viewLifecycleOwner.lifecycleScope.launch {
            vm.teachersState.collect { st ->
                if (!isAdded) return@collect
                all = st.teachers; lastError = st.error; ready = st.ready; loading = st.loading
                applyFilter()
                if (!st.loading) (activity as? MainActivity)?.setRefreshing(false)
            }
        }
        vm.startTeachers()
    }

    private fun applyFilter() {
        val q = search.text?.toString()?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val filtered = if (q.isEmpty()) all else all.filter {
            it.fullName.lowercase(Locale.ROOT).contains(q) ||
                    it.courses.any { c -> c.lowercase(Locale.ROOT).contains(q) }
        }
        adapter.submit(filtered)

        // ★ Spinner só quando não há NADA para mostrar; com cache o refresh
        //   é silencioso. Enquanto o spinner aparece, lista e vazio ficam GONE.
        val showProgress = loading && all.isEmpty()
        progress.isVisible = showProgress
        recycler.isVisible = !showProgress && filtered.isNotEmpty()
        empty.isVisible = !showProgress && filtered.isEmpty() &&
                (lastError != null || ready || (all.isNotEmpty() && q.isNotEmpty()))
        empty.text = when {
            lastError != null -> getString(R.string.chat_loading_error, lastError)
            all.isNotEmpty() && q.isNotEmpty() -> getString(R.string.chat_no_results)
            else -> getString(R.string.chat_no_teachers)
        }
    }

    override fun refreshFromSwipe() = vm.refreshTeachers(force = true)
}