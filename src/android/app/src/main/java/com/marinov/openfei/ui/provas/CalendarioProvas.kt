package com.marinov.openfei.ui.provas

import android.annotation.SuppressLint
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.ImageButton
import android.widget.PopupMenu
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.marinov.openfei.R
import com.marinov.openfei.background.CalendarSyncManager
import com.marinov.openfei.data.AgendaYearReset
import com.marinov.openfei.data.IgnoredEvents
import com.marinov.openfei.data.CalendarioRepository
import com.marinov.openfei.data.ProvaCalendario
import com.marinov.openfei.data.SessionExpiredException
import com.marinov.openfei.login.SessionManager
import com.marinov.openfei.ui.main.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar

class CalendarioProvas : Fragment() {

    private companion object {
        const val TAG = "CalendarioProvas"
        const val FILTRO_TODOS = 0; const val FILTRO_P1 = 1; const val FILTRO_P2 = 2
        const val FILTRO_P3 = 3; const val FILTRO_MOODLE = 4; const val FILTRO_IGNORADOS = 5
    }

    private lateinit var recyclerProvas: RecyclerView
    private lateinit var progressBar: View
    private lateinit var barOffline: View
    private lateinit var txtSemProvas: TextView
    private lateinit var txtSemDados: TextView
    private lateinit var btnLogin: MaterialButton
    private lateinit var spinnerMes: Spinner
    private lateinit var btnFiltro: ImageButton
    private lateinit var adapter: ProvasCalendarioAdapter

    private var todasProvasFEI: List<ProvaCalendario> = emptyList()
    private var todosEventosMoodle: List<ProvaCalendario> = emptyList()
    private var mesSelecionado: Int = Calendar.getInstance().get(Calendar.MONTH) + 1
    private var filtroAtual: Int = FILTRO_TODOS
    private var dadosCarregados: Boolean = false
    private var shouldResetScroll = false
    private var provaAberta: ProvaCalendario? = null
    var reinflandoPorRotacao = false

    /**
     * ★ Estado explícito de loading. Enquanto true, NENHUMA mensagem de
     * "sem provas" / "sem dados" nem a lista podem aparecer — só o spinner.
     */
    private var carregando = false

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_provas_calendar, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (!isAdded) return

        recyclerProvas = view.findViewById(R.id.recyclerProvas)
        progressBar = view.findViewById(R.id.progress_circular)
        barOffline = view.findViewById(R.id.barOffline)
        txtSemProvas = view.findViewById(R.id.txt_sem_provas)
        txtSemDados = view.findViewById(R.id.txt_sem_dados)
        spinnerMes = view.findViewById(R.id.spinner_mes)
        btnLogin = view.findViewById(R.id.btnLogin)
        btnFiltro = view.findViewById(R.id.btnFiltro)

        configurarSpinnerMeses(preservarMes = dadosCarregados)
        setupRecyclerView()

        btnLogin.setOnClickListener { carregarDados() }
        btnFiltro.setOnClickListener { mostrarMenuFiltro(it) }

        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner, object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (provaAberta != null && temPainelLateral()) fecharDetalhe()
                    else (activity as? MainActivity)?.navigateToHome()
                }
            }
        )

        if (!temPainelLateral()) removerFilhoDoPainel()

        if (dadosCarregados) {
            exibirConteudo()
            aplicarFiltros()
            when {
                temPainelLateral() -> { if (provaAberta != null) renderizarDetalhePainel() }
                !reinflandoPorRotacao -> { provaAberta = null }
            }
            reinflandoPorRotacao = false
        } else carregarDados()

        view.postDelayed({
            if (isAdded) (activity as? MainActivity)?.showBottomNavigation()
        }, 100)
    }

    override fun onDestroyView() {
        removerFilhoDoPainel()
        super.onDestroyView()
    }

    private fun removerFilhoDoPainel() {
        runCatching {
            childFragmentManager.findFragmentById(R.id.detail_container)?.let {
                childFragmentManager.beginTransaction().remove(it).commitNowAllowingStateLoss()
            }
        }
    }

    private fun temPainelLateral(): Boolean =
        view?.findViewById<View>(R.id.detail_container) != null

    private fun argsDaProva(prova: ProvaCalendario): Bundle = Bundle().apply {
        putString("codigo", prova.disciplina)
        putString("nome", prova.nomeDisciplina)
        putString("data", prova.dataProva)
        putString("tipo", prova.tipoProva)
        putString("descricao", prova.descricao)
        putString("anexos", com.google.gson.Gson().toJson(prova.anexos))
        putString("ignore_key", IgnoredEvents.key(prova))
    }

    private fun novoFragmentoDetalhe(prova: ProvaCalendario): MateriadeProva =
        MateriadeProva().apply { arguments = argsDaProva(prova) }

    fun criarDetalheFullscreen(): MateriadeProva? = provaAberta?.let { novoFragmentoDetalhe(it) }

    private fun abrirDetalhesProva(prova: ProvaCalendario) {
        provaAberta = prova
        if (temPainelLateral()) renderizarDetalhePainel()
        else (activity as? MainActivity)?.openCustomFragment(novoFragmentoDetalhe(prova))
    }

    private fun renderizarDetalhePainel() {
        val prova = provaAberta ?: return
        childFragmentManager.beginTransaction()
            .replace(R.id.detail_container, novoFragmentoDetalhe(prova)).commit()
    }

    private fun fecharDetalhe() {
        provaAberta = null
        removerFilhoDoPainel()
    }

    /** Chamado pelo MateriadeProva (painel) após ignorar/restaurar. */
    fun aoIgnorarEvento() {
        provaAberta = null
        removerFilhoDoPainel()
        if (dadosCarregados) aplicarFiltros()
    }

    private fun configurarSpinnerMeses(preservarMes: Boolean) {
        if (!isAdded) return
        val adapter = ArrayAdapter.createFromResource(
            requireContext(), R.array.meses_array, android.R.layout.simple_spinner_item
        ).apply { setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        spinnerMes.adapter = adapter
        if (!preservarMes) mesSelecionado = Calendar.getInstance().get(Calendar.MONTH) + 1
        spinnerMes.setSelection(mesSelecionado - 1)
        spinnerMes.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                mesSelecionado = position + 1
                shouldResetScroll = true
                aplicarFiltros()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    private fun setupRecyclerView() {
        if (!isAdded) return
        recyclerProvas.layoutManager = LinearLayoutManager(requireContext())
        adapter = ProvasCalendarioAdapter(emptyList()) { abrirDetalhesProva(it) }
        recyclerProvas.adapter = adapter
    }

    private fun mostrarMenuFiltro(anchor: View) {
        if (!isAdded) return
        val popup = PopupMenu(requireContext(), anchor)
        popup.menuInflater.inflate(R.menu.menu_filtro_provas_calendario, popup.menu)
        when (filtroAtual) {
            FILTRO_TODOS -> popup.menu.findItem(R.id.filtro_todos).isChecked = true
            FILTRO_P1 -> popup.menu.findItem(R.id.filtro_p1).isChecked = true
            FILTRO_P2 -> popup.menu.findItem(R.id.filtro_p2).isChecked = true
            FILTRO_P3 -> popup.menu.findItem(R.id.filtro_p3).isChecked = true
            FILTRO_MOODLE -> popup.menu.findItem(R.id.filtro_moodle).isChecked = true
            FILTRO_IGNORADOS -> popup.menu.findItem(R.id.filtro_ignorados).isChecked = true
        }
        popup.setOnMenuItemClickListener { item ->
            filtroAtual = when (item.itemId) {
                R.id.filtro_todos -> FILTRO_TODOS
                R.id.filtro_p1 -> FILTRO_P1
                R.id.filtro_p2 -> FILTRO_P2
                R.id.filtro_p3 -> FILTRO_P3
                R.id.filtro_moodle -> FILTRO_MOODLE
                R.id.filtro_ignorados -> FILTRO_IGNORADOS
                else -> return@setOnMenuItemClickListener false
            }
            shouldResetScroll = true
            aplicarFiltros()
            true
        }
        popup.show()
    }

    private fun carregarDados() {
        lifecycleScope.launch {
            // ★ VIRADA DE ANO: antes de ler o cache, garante que dados do ano
            // velho (e flags de ignorados) foram descartados. Custo zero se
            // o ano não mudou.
            val appCtx = context?.applicationContext ?: return@launch
            runCatching { AgendaYearReset.checkAndReset(appCtx) }
            if (!isAdded) return@launch

            val cached = withContext(Dispatchers.IO) {
                Pair(CalendarioRepository.obterProvasFEICache(), CalendarioRepository.obterEventosMoodleCache())
            }
            if (!isAdded) return@launch

            todasProvasFEI = cached.first
            todosEventosMoodle = cached.second
            dadosCarregados = true
            val temCache = todasProvasFEI.isNotEmpty() || todosEventosMoodle.isNotEmpty()

            if (temCache) { esconderBarraOffline(); exibirConteudo(); aplicarFiltros() }
            else exibirCarregando()

            sincronizarAgendaSeNecessario(force = false)

            val mainActivity = activity as? MainActivity ?: return@launch
            when (mainActivity.checkConnectionAndSession()) {
                SessionManager.STATUS_ONLINE_OK -> { esconderBarraOffline(); atualizarProvasOnline() }
                else -> { exibirBarraOffline(); if (!temCache) exibirSemDados() }
            }
        }
    }

    private suspend fun atualizarProvasOnline() {
        try {
            val provasFEI = try { CalendarioRepository.obterProvasFEI(true) }
            catch (_: SessionExpiredException) { CalendarioRepository.obterProvasFEICache() }
            catch (_: Exception) { CalendarioRepository.obterProvasFEICache() }

            val eventosMoodle = try { CalendarioRepository.obterEventosMoodle(true) }
            catch (_: SessionExpiredException) { CalendarioRepository.obterEventosMoodleCache() }
            catch (_: Exception) { CalendarioRepository.obterEventosMoodleCache() }

            if (!isAdded) return

            val mudou = provasFEI != todasProvasFEI || eventosMoodle != todosEventosMoodle
            todasProvasFEI = provasFEI
            todosEventosMoodle = eventosMoodle
            dadosCarregados = true

            if ((provasFEI + eventosMoodle).isEmpty()) exibirMensagemSemProvas()
            else { exibirConteudo(); aplicarFiltros() }

            sincronizarAgendaSeNecessario(force = mudou)
        } catch (e: Exception) {
            Log.e(TAG, "atualizarProvasOnline erro", e)
            if (!isAdded) return
            exibirBarraOffline()
            if (todasProvasFEI.isEmpty() && todosEventosMoodle.isEmpty()) exibirSemDados()
            else { exibirConteudo(); aplicarFiltros() }
        }
    }

    /** Em background real (não depende da Activity). */
    private fun sincronizarAgendaSeNecessario(force: Boolean) {
        val ctx = context?.applicationContext ?: return
        CalendarSyncManager.requestSync(ctx, fetchOnline = false, force = force)
    }

    private fun aplicarFiltros() {
        if (!::adapter.isInitialized || !dadosCarregados || !isAdded) return

        val ignorados = IgnoredEvents.keys(requireContext())
        val anoAtual = Calendar.getInstance().get(Calendar.YEAR)

        val lista = (todasProvasFEI + todosEventosMoodle)
            .sortedBy { parseDateTimeForSorting(it) }
            .filter { prova ->
                val partes = prova.dataProva.split("/")
                val mes = if (partes.size >= 2) partes[1].toIntOrNull() ?: 0 else 0
                if (mes != mesSelecionado) return@filter false

                // ★ VIRADA DE ANO (defesa extra): data com ano explícito de
                // outro ano nunca aparece — mesmo que sobreviva em cache antigo.
                if (partes.size >= 3) {
                    val ano = partes[2].toIntOrNull() ?: anoAtual
                    if (ano != anoAtual) return@filter false
                }

                val isIgnored = ignorados.contains(IgnoredEvents.key(prova))
                if (filtroAtual == FILTRO_IGNORADOS) {
                    isIgnored
                } else {
                    val passaTipo = when (filtroAtual) {
                        FILTRO_P1 -> prova.tipoProva == "P1"
                        FILTRO_P2 -> prova.tipoProva == "P2"
                        FILTRO_P3 -> prova.tipoProva == "P3"
                        FILTRO_MOODLE -> prova.tipoProva == "Moodle"
                        else -> true
                    }
                    !isIgnored && passaTipo
                }
            }

        adapter.updateData(lista)

        // ★ Loading na tela: só o spinner. Nada de lista nem de mensagem de vazio.
        if (carregando) {
            recyclerProvas.visibility = View.GONE
            txtSemProvas.visibility = View.GONE
            txtSemDados.visibility = View.GONE
            return
        }

        if (lista.isEmpty()) {
            txtSemProvas.visibility = View.VISIBLE
            recyclerProvas.visibility = View.GONE
        } else {
            txtSemProvas.visibility = View.GONE
            recyclerProvas.visibility = View.VISIBLE
            if (shouldResetScroll) { recyclerProvas.scrollToPosition(0); shouldResetScroll = false }
        }
    }

    private fun parseDateTimeForSorting(prova: ProvaCalendario): Long = try {
        val p = prova.dataProva.trim().split("/")
        if (p.size < 2) Long.MAX_VALUE else {
            val day = p[0].toIntOrNull() ?: return Long.MAX_VALUE
            val month = p[1].toIntOrNull() ?: return Long.MAX_VALUE
            val year = if (p.size >= 3) p[2].toIntOrNull() ?: Calendar.getInstance().get(Calendar.YEAR)
            else Calendar.getInstance().get(Calendar.YEAR)
            val m = Regex("(\\d{2}):(\\d{2})").find(prova.hora)
            Calendar.getInstance().apply {
                set(year, month - 1, day,
                    m?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0,
                    m?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        }
    } catch (_: Exception) { Long.MAX_VALUE }

    // ------------------------------------------------------------------
    // Estados de tela (mutuamente exclusivos)
    // ------------------------------------------------------------------

    private fun exibirCarregando() {
        carregando = true
        progressBar.visibility = View.VISIBLE
        recyclerProvas.visibility = View.GONE
        txtSemProvas.visibility = View.GONE
        txtSemDados.visibility = View.GONE
    }

    private fun exibirConteudo() {
        carregando = false
        progressBar.visibility = View.GONE
        recyclerProvas.visibility = View.VISIBLE
        txtSemProvas.visibility = View.GONE
        txtSemDados.visibility = View.GONE
    }

    private fun exibirMensagemSemProvas() {
        carregando = false
        progressBar.visibility = View.GONE
        recyclerProvas.visibility = View.GONE
        txtSemProvas.visibility = View.VISIBLE
        txtSemDados.visibility = View.GONE
    }

    private fun exibirSemDados() {
        carregando = false
        progressBar.visibility = View.GONE
        recyclerProvas.visibility = View.GONE
        txtSemProvas.visibility = View.GONE
        txtSemDados.visibility = View.VISIBLE
    }

    private fun exibirBarraOffline() { barOffline.visibility = View.VISIBLE }
    private fun esconderBarraOffline() { barOffline.visibility = View.GONE }

    private inner class ProvasCalendarioAdapter(
        private var items: List<ProvaCalendario>,
        private val onItemClick: (ProvaCalendario) -> Unit
    ) : RecyclerView.Adapter<ProvasCalendarioAdapter.ViewHolder>() {

        @SuppressLint("NotifyDataSetChanged")
        fun updateData(newItems: List<ProvaCalendario>) { items = newItems; notifyDataSetChanged() }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_prova_calendario, parent, false)
            return ViewHolder(view)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = items[position]
            holder.bind(item)
            holder.itemView.setOnClickListener { onItemClick(item) }
        }

        override fun getItemCount() = items.size

        inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val txtDisciplina: TextView = itemView.findViewById(R.id.txt_disciplina)
            private val txtDataHora: TextView = itemView.findViewById(R.id.txt_data_hora)
            private val txtSala: TextView = itemView.findViewById(R.id.txt_sala)
            private val txtCoordenador: TextView = itemView.findViewById(R.id.txt_coordenador)
            private val txtTipoProva: TextView = itemView.findViewById(R.id.txt_tipo_prova)

            @SuppressLint("SetTextI18n")
            fun bind(prova: ProvaCalendario) {
                if (prova.tipoProva == "Moodle") {
                    txtDisciplina.text = prova.nomeDisciplina
                    txtCoordenador.visibility = View.GONE
                    txtTipoProva.setBackgroundResource(R.drawable.bg_laranja)
                    txtTipoProva.setTextColor(android.graphics.Color.WHITE)
                } else {
                    txtDisciplina.text = "${prova.disciplina} - ${prova.nomeDisciplina}"
                    txtCoordenador.visibility = View.VISIBLE
                    txtCoordenador.text = prova.coordenador
                    if (prova.tipoProva == "P3") {
                        txtTipoProva.setBackgroundResource(R.drawable.bg_amarelo)
                        txtTipoProva.setTextColor(android.graphics.Color.BLACK)
                    } else {
                        txtTipoProva.setBackgroundResource(R.drawable.bg_azul)
                        txtTipoProva.setTextColor(android.graphics.Color.WHITE)
                    }
                }
                txtDataHora.text = "${prova.dataProva} - ${prova.hora}"
                txtSala.text = prova.sala
                txtTipoProva.text = prova.tipoProva
            }
        }
    }
}