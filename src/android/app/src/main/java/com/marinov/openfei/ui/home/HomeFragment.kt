package com.marinov.openfei.ui.home

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Typeface
import android.os.Bundle
import android.util.Log
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.marinov.openfei.R
import com.marinov.openfei.background.SyncScheduler
import com.marinov.openfei.data.Aula
import com.marinov.openfei.data.AulasRepository
import com.marinov.openfei.data.Nota
import com.marinov.openfei.data.NotasRepository
import com.marinov.openfei.data.SessionExpiredException
import com.marinov.openfei.login.SessionManager
import com.marinov.openfei.ui.main.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext

class HomeFragment : Fragment() {

    private companion object {
        const val TAG = "HomeFragment"
        @Volatile private var immediateSyncRequested = false
    }

    private var swipeRefreshLayout: SwipeRefreshLayout? = null
    private var layoutSemInternet: LinearLayout? = null
    private var btnTentarNovamente: MaterialButton? = null
    private var loadingContainer: View? = null
    private var contentContainer: View? = null
    private var recentGradesSectionContainer: View? = null
    private var tableRecentGrades: TableLayout? = null
    private var topLoadingBar: View? = null
    private var aulasSectionContainer: View? = null
    private var aulasContainer: LinearLayout? = null
    private var txtSemAulas: TextView? = null
    private var txtSemNotas: TextView? = null
    private var cardRecentGrades: MaterialCardView? = null
    private var btnVerMaisNotas: MaterialButton? = null
    private var btnVerMaisAulas: MaterialButton? = null
    private var isFragmentDestroyed = false
    private var hasDisplayedData = false

    /** ★ Últimos dados exibidos; na rotação só re-render, sem reload. */
    private var ultimasNotas: List<Nota>? = null
    private var ultimasAulas: List<Aula>? = null

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_home, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        isFragmentDestroyed = false
        initializeViews(view)
        setupListeners()
        ensureSyncScheduled()
        val n = ultimasNotas; val a = ultimasAulas
        if (n != null && a != null) {
            setupNotasTable(n); setupAulasDia(a); hasDisplayedData = true; showContentState()
        } else loadInitialData()
    }

    override fun onDestroyView() { super.onDestroyView(); isFragmentDestroyed = true }

    private fun ensureSyncScheduled() {
        val appContext = context?.applicationContext ?: return
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            runCatching { SyncScheduler.scheduleAll(appContext) }
        }
    }

    private fun maybeRequestImmediateSync(hasCachedData: Boolean) {
        if (hasCachedData || immediateSyncRequested) return
        val appContext = context?.applicationContext ?: return
        immediateSyncRequested = true
        runCatching { SyncScheduler.syncNow(appContext, SyncScheduler.TYPE_BOOT) }
            .onFailure { immediateSyncRequested = false }
    }

    private fun initializeViews(view: View) {
        swipeRefreshLayout = view.findViewById(R.id.swipe_refresh_layout)
        loadingContainer = view.findViewById(R.id.loadingContainer)
        contentContainer = view.findViewById(R.id.contentContainer)
        layoutSemInternet = view.findViewById(R.id.layout_sem_internet)
        btnTentarNovamente = view.findViewById(R.id.btn_tentar_novamente)
        recentGradesSectionContainer = view.findViewById(R.id.recentGradesSectionContainer)
        tableRecentGrades = view.findViewById(R.id.tableRecentGrades)
        topLoadingBar = view.findViewById(R.id.top_loading_bar)
        aulasSectionContainer = view.findViewById(R.id.aulasSectionContainer)
        aulasContainer = view.findViewById(R.id.aulasContainer)
        txtSemAulas = view.findViewById(R.id.txtSemAulas)
        txtSemNotas = view.findViewById(R.id.txtSemNotas)
        cardRecentGrades = view.findViewById(R.id.cardRecentGrades)
        btnVerMaisNotas = view.findViewById(R.id.btnVerMaisNotas)
        btnVerMaisAulas = view.findViewById(R.id.btnVerMaisAulas)
    }

    private fun setupListeners() {
        btnTentarNovamente?.setOnClickListener { loadInitialData() }
        btnVerMaisNotas?.setOnClickListener { (activity as? MainActivity)?.openFragment(R.id.navigation_notas) }
        btnVerMaisAulas?.setOnClickListener { (activity as? MainActivity)?.openFragment(R.id.option_horarios_aula) }
        swipeRefreshLayout?.setOnRefreshListener {
            if (isAdded && !isFragmentDestroyed && contentContainer?.visibility == View.VISIBLE &&
                layoutSemInternet?.visibility != View.VISIBLE
            ) fetchDataFromServer() else swipeRefreshLayout?.isRefreshing = false
        }
    }

    private fun updateSwipeRefreshState() {
        if (isFragmentDestroyed || swipeRefreshLayout == null) return
        val normal = contentContainer?.visibility == View.VISIBLE && layoutSemInternet?.visibility != View.VISIBLE
        swipeRefreshLayout?.isEnabled = normal
        if (!normal) swipeRefreshLayout?.isRefreshing = false
    }

    private fun loadInitialData() {
        val mainActivity = activity as? MainActivity ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val cached = withContext(Dispatchers.IO) {
                Pair(NotasRepository.obterNotas(false), AulasRepository.retornaAulasDia(false))
            }
            if (!isAdded || isFragmentDestroyed) return@launch
            val (cn, ca) = cached
            val hasCache = cn.isNotEmpty() || ca.isNotEmpty()
            maybeRequestImmediateSync(hasCache)
            if (hasCache) {
                ultimasNotas = cn; ultimasAulas = ca
                setupNotasTable(cn); setupAulasDia(ca); hasDisplayedData = true; showContentState()
            } else showLoadingState()
            when (mainActivity.checkConnectionAndSession()) {
                SessionManager.STATUS_LOGIN_NEEDED -> return@launch
                SessionManager.STATUS_OFFLINE -> showOfflineState()
                SessionManager.STATUS_ONLINE_OK -> fetchDataFromServer()
            }
        }
    }

    private fun fetchDataFromServer() {
        if (contentContainer?.visibility == View.VISIBLE) topLoadingBar?.visibility = View.VISIBLE
        val mainActivity = activity as? MainActivity ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val result = supervisorScope {
                    val nd = async(Dispatchers.IO) { NotasRepository.obterNotas(true) }
                    val ad = async(Dispatchers.IO) { AulasRepository.retornaAulasDia(true) }
                    try { Pair(nd.await(), ad.await()) }
                    catch (e: SessionExpiredException) { coroutineContext.cancelChildren(); throw e }
                }
                if (!isAdded || isFragmentDestroyed) return@launch
                val (notas, aulas) = result
                ultimasNotas = notas; ultimasAulas = aulas
                setupNotasTable(notas); setupAulasDia(aulas)
                when {
                    notas.isNotEmpty() || aulas.isNotEmpty() -> { hasDisplayedData = true; showContentState() }
                    hasDisplayedData -> showContentState()
                    else -> showOfflineState()
                }
            } catch (_: SessionExpiredException) {
                withContext(Dispatchers.Main) { if (isAdded && !isFragmentDestroyed) mainActivity.checkConnectionAndSession() }
            } catch (e: Exception) {
                Log.e(TAG, "Erro ao buscar dados", e)
                withContext(Dispatchers.Main) { if (isAdded && !isFragmentDestroyed && !hasDisplayedData) showOfflineState() }
            } finally {
                withContext(Dispatchers.Main) {
                    topLoadingBar?.visibility = View.GONE
                    swipeRefreshLayout?.isRefreshing = false
                    updateSwipeRefreshState()
                }
            }
        }
    }

    private fun setupNotasTable(notas: List<Nota>) {
        if (isFragmentDestroyed || tableRecentGrades == null) return
        val context = context ?: return
        tableRecentGrades?.removeAllViews()
        recentGradesSectionContainer?.visibility = View.VISIBLE
        val preenchidas = notas.filter { it.valor.isNotEmpty() }
        if (preenchidas.isEmpty()) {
            cardRecentGrades?.visibility = View.GONE; txtSemNotas?.visibility = View.VISIBLE; return
        }
        cardRecentGrades?.visibility = View.VISIBLE; txtSemNotas?.visibility = View.GONE
        tableRecentGrades?.addView(TableRow(context).apply {
            setBackgroundColor(ContextCompat.getColor(context, R.color.header_bg))
            addView(createTableCell(getString(R.string.home_coluna_disciplina), true, context))
            addView(createTableCell(getString(R.string.home_coluna_prova), true, context))
            addView(createTableCell(getString(R.string.home_coluna_nota), true, context))
        })
        for ((_, nome, tipo, valor) in preenchidas.take(3)) {
            tableRecentGrades?.addView(TableRow(context).apply {
                addView(createTableCell(nome, false, context))
                addView(createTableCell(tipo, false, context))
                addView(createTableCell(valor, false, context))
            })
        }
    }

    @SuppressLint("SetTextI18n")
    private fun setupAulasDia(aulas: List<Aula>) {
        if (isFragmentDestroyed) return
        val context = context ?: return
        aulasContainer?.removeAllViews()
        aulasSectionContainer?.visibility = View.VISIBLE
        if (aulas.isEmpty()) {
            aulasContainer?.visibility = View.GONE; txtSemAulas?.visibility = View.VISIBLE; return
        }
        aulasContainer?.visibility = View.VISIBLE; txtSemAulas?.visibility = View.GONE
        for ((_, _, nome, sala, ini, fim) in aulas) {
            val card = LayoutInflater.from(context).inflate(R.layout.item_aula_card, aulasContainer, false) as MaterialCardView
            card.findViewById<TextView>(R.id.txtAulaDisciplina).text = nome
            card.findViewById<TextView>(R.id.txtAulaHorario).text = "$ini - $fim"
            card.findViewById<TextView>(R.id.txtAulaSala).text = sala
            aulasContainer?.addView(card)
        }
    }

    private fun createTableCell(txt: String, isHeader: Boolean, context: Context): TextView =
        TextView(context).apply {
            text = txt
            setTypeface(null, if (isHeader) Typeface.BOLD else Typeface.NORMAL)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isHeader) 13f else 12f)
            val h = (12 * resources.displayMetrics.density).toInt()
            val v = (8 * resources.displayMetrics.density).toInt()
            setPadding(h, v, h, v)
            textAlignment = View.TEXT_ALIGNMENT_CENTER
            setTextColor(ContextCompat.getColor(context, R.color.colorOnSurface))
        }

    private fun showLoadingState() {
        if (isFragmentDestroyed) return
        loadingContainer?.visibility = View.VISIBLE; contentContainer?.visibility = View.GONE
        layoutSemInternet?.visibility = View.GONE; updateSwipeRefreshState()
    }
    private fun showContentState() {
        if (isFragmentDestroyed) return
        loadingContainer?.visibility = View.GONE; contentContainer?.visibility = View.VISIBLE
        layoutSemInternet?.visibility = View.GONE; updateSwipeRefreshState()
    }
    private fun showOfflineState() {
        if (isFragmentDestroyed) return
        loadingContainer?.visibility = View.GONE; contentContainer?.visibility = View.GONE
        layoutSemInternet?.visibility = View.VISIBLE; updateSwipeRefreshState()
    }
}