package com.marinov.openfei.ui.horarios

import android.annotation.SuppressLint
import android.graphics.Typeface
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.marinov.openfei.R
import com.marinov.openfei.data.Aula
import com.marinov.openfei.data.AulasRepository
import com.marinov.openfei.data.DiasSemana
import com.marinov.openfei.data.SessionExpiredException
import com.marinov.openfei.login.SessionManager
import com.marinov.openfei.ui.main.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class HorariosAula : Fragment() {

    private companion object { const val TAG = "HorariosAula" }

    private lateinit var viewPagerAulas: ViewPager2
    private lateinit var barOffline: LinearLayout
    private lateinit var progressBar: View
    private lateinit var tvMessage: TextView
    private lateinit var btnLogin: MaterialButton
    private var chipGroupDias: ChipGroup? = null
    private var scrollChips: HorizontalScrollView? = null
    private var layoutDias: LinearLayout? = null

    /** ★ Só existe no layout de telefone (tablet/land não tem divisor). */
    private var divisorDias: View? = null

    private val tabletDayButtons = LinkedHashMap<String, MaterialButton>()

    private var todasAulas: List<Aula> = emptyList()
    private var diasVisiveis: List<String> = emptyList()
    private val ordemDias: List<String> = DiasSemana.CANONICOS
    private var diaSelecionado: String = ""
    private var isProgrammaticChipUpdate = false

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        val root = inflater.inflate(R.layout.fragment_horarios, container, false)
        viewPagerAulas = root.findViewById(R.id.viewPagerAulas)
        barOffline = root.findViewById(R.id.barOffline)
        progressBar = root.findViewById(R.id.progressBar)
        tvMessage = root.findViewById(R.id.tvMessage)
        btnLogin = root.findViewById(R.id.btnLogin)
        chipGroupDias = root.findViewById(R.id.chipGroupDias)
        scrollChips = root.findViewById(R.id.scrollChips)
        layoutDias = root.findViewById(R.id.layoutDias)
        divisorDias = root.findViewById(R.id.divisorDias)
        btnLogin.setOnClickListener { carregarHorarios() }
        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner, object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() { (activity as? MainActivity)?.navigateToHome() }
            }
        )
        if (todasAulas.isNotEmpty()) remontarUI()   // rotação: sem reload
        else carregarHorarios()
    }

    override fun onDestroyView() {
        if (::viewPagerAulas.isInitialized) {
            viewPagerAulas.unregisterOnPageChangeCallback(pageChangeCallback)
            viewPagerAulas.adapter = null
        }
        super.onDestroyView()
    }

    private fun rotulo(dia: String) = getString(DiasSemana.stringRes(dia))
    private fun getDiaAtual() = DiasSemana.hoje() ?: ordemDias.first()

    private fun proximoDiaComAula(diasComAula: Set<String>): String {
        if (diasComAula.isEmpty()) return ordemDias.first()
        val idx = ordemDias.indexOf(getDiaAtual()).coerceAtLeast(0)
        for (off in ordemDias.indices) {
            val cand = ordemDias[(idx + off) % ordemDias.size]
            if (cand in diasComAula) return cand
        }
        return diasComAula.first()
    }

    /** Re-inflação (rotação): mantém diaSelecionado e dados. */
    private fun remontarUI() {
        montarSeletor()
        configurarViewPager()
    }

    private fun construirSeletorDias(diasComAula: Set<String>) {
        diaSelecionado = proximoDiaComAula(diasComAula)
        diasVisiveis = ordemDias.filter { it in diasComAula }
        montarSeletor()
    }

    private fun montarSeletor() {
        chipGroupDias?.let { construirChips(it) }
        layoutDias?.let { construirBotoesTablet(it) }
    }

    private fun construirChips(chipGroup: ChipGroup) {
        chipGroup.removeAllViews()
        diasVisiveis.forEachIndexed { index, dia ->
            Chip(requireContext(), null, com.google.android.material.R.attr.chipStyle).apply {
                text = rotulo(dia); isCheckable = true; isChecked = (dia == diaSelecionado)
                setOnCheckedChangeListener { _, checked ->
                    if (checked && !isProgrammaticChipUpdate && ::viewPagerAulas.isInitialized)
                        viewPagerAulas.setCurrentItem(index, true)
                }
                chipGroup.addView(this)
            }
        }
    }

    private fun construirBotoesTablet(dayLayout: LinearLayout) {
        dayLayout.removeAllViews(); tabletDayButtons.clear()
        diasVisiveis.forEach { dia ->
            val btn = MaterialButton(requireContext(), null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = rotulo(dia); isAllCaps = false
                textAlignment = View.TEXT_ALIGNMENT_VIEW_START
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 4.dp, 0, 4.dp) }
                setOnClickListener {
                    if (::viewPagerAulas.isInitialized)
                        viewPagerAulas.setCurrentItem(diasVisiveis.indexOf(dia), true)
                }
            }
            tabletDayButtons[dia] = btn
            dayLayout.addView(btn)
        }
        atualizarEstiloBotoesDia()
    }

    private fun sincronizarSeletorComDia(dia: String) {
        diaSelecionado = dia
        chipGroupDias?.let { group ->
            val index = diasVisiveis.indexOf(dia).takeIf { it >= 0 } ?: return@let
            isProgrammaticChipUpdate = true
            (group.getChildAt(index) as? Chip)?.let { chip ->
                chip.isChecked = true
                scrollChips?.post {
                    if (isAdded && view != null) {
                        val sw = scrollChips?.width ?: 0
                        scrollChips?.smoothScrollTo(chip.left - (sw - chip.width) / 2, 0)
                    }
                }
            }
            group.post { isProgrammaticChipUpdate = false }
        }
        atualizarEstiloBotoesDia()
    }

    private fun atualizarEstiloBotoesDia() {
        if (tabletDayButtons.isEmpty()) return
        val ctx = context ?: return
        val bgSel = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorSecondaryContainer, 0)
        val textSel = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSecondaryContainer, 0)
        val textNorm = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurface, 0)
        tabletDayButtons.forEach { [dia, btn] ->
            if (dia == diaSelecionado) {
                btn.setBackgroundColor(bgSel); btn.setTextColor(textSel); btn.setTypeface(null, Typeface.BOLD)
            } else {
                btn.setBackgroundColor(android.graphics.Color.TRANSPARENT)
                btn.setTextColor(textNorm); btn.setTypeface(null, Typeface.NORMAL)
            }
        }
    }

    private fun carregarHorarios() {
        val mainActivity = activity as? MainActivity ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            exibirCarregando()
            val status = mainActivity.checkConnectionAndSession()
            if (!isAdded) return@launch
            if (status == SessionManager.STATUS_LOGIN_NEEDED) { mainActivity.setRefreshing(false); return@launch }
            barOffline.visibility = if (status == SessionManager.STATUS_ONLINE_OK) View.GONE else View.VISIBLE
            try {
                val aulas = withContext(Dispatchers.IO) {
                    AulasRepository.aulas(status == SessionManager.STATUS_ONLINE_OK)
                }
                if (!isAdded) return@launch
                progressBar.visibility = View.GONE
                if (aulas.isEmpty()) mostrarMensagem(getString(R.string.horarios_nenhuma_aula))
                else {
                    todasAulas = aulas.map { it.copy(diaSemana = DiasSemana.normalizar(it.diaSemana)) }
                    construirSeletorDias(todasAulas.map { it.diaSemana }.toSet())
                    configurarViewPager()
                }
            } catch (_: SessionExpiredException) {
                if (isAdded) progressBar.visibility = View.GONE
                withContext(Dispatchers.Main) { if (isAdded) mainActivity.checkConnectionAndSession() }
            } catch (e: Exception) {
                Log.e(TAG, "Erro ao carregar horários", e)
                if (!isAdded) return@launch
                progressBar.visibility = View.GONE
                mostrarMensagem(getString(R.string.horarios_erro_carregar))
            } finally { if (isAdded) mainActivity.setRefreshing(false) }
        }
    }

    private fun configurarViewPager() {
        if (diasVisiveis.isEmpty()) { mostrarMensagem(getString(R.string.horarios_nenhuma_aula)); return }
        val aulasPorDia = diasVisiveis.associateWith { dia ->
            todasAulas.filter { it.diaSemana == dia }.sortedBy { it.horaInicio }
        }
        viewPagerAulas.orientation =
            if (layoutDias != null) ViewPager2.ORIENTATION_VERTICAL else ViewPager2.ORIENTATION_HORIZONTAL
        viewPagerAulas.adapter = DiasPageAdapter(diasVisiveis, aulasPorDia)
        viewPagerAulas.setCurrentItem(diasVisiveis.indexOf(diaSelecionado).coerceAtLeast(0), false)
        viewPagerAulas.unregisterOnPageChangeCallback(pageChangeCallback)
        viewPagerAulas.registerOnPageChangeCallback(pageChangeCallback)
        tvMessage.visibility = View.GONE
        viewPagerAulas.visibility = View.VISIBLE
        divisorDias?.visibility = View.VISIBLE   // ★ seletor tem conteúdo → divisor aparece
    }

    private val pageChangeCallback = object : ViewPager2.OnPageChangeCallback() {
        override fun onPageSelected(position: Int) {
            if (position in diasVisiveis.indices) sincronizarSeletorComDia(diasVisiveis[position])
        }
    }

    private fun exibirCarregando() {
        progressBar.visibility = View.VISIBLE
        viewPagerAulas.visibility = View.GONE
        tvMessage.visibility = View.GONE
        barOffline.visibility = View.GONE
        divisorDias?.visibility = View.GONE      // ★ FIX: sem divisor durante o loading
    }

    private fun mostrarMensagem(msg: String) {
        tvMessage.text = msg; tvMessage.visibility = View.VISIBLE
        viewPagerAulas.visibility = View.GONE
        progressBar.visibility = View.GONE
        divisorDias?.visibility = View.GONE      // ★ sem seletor → sem divisor
    }

    private val Int.dp: Int get() = (this * resources.displayMetrics.density).toInt()

    private inner class DiasPageAdapter(
        private val dias: List<String>, private val aulasPorDia: Map<String, List<Aula>>
    ) : RecyclerView.Adapter<DiasPageAdapter.PageHolder>() {
        override fun getItemCount() = dias.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_dia_page, parent, false)
            return PageHolder(view)
        }
        override fun onBindViewHolder(holder: PageHolder, position: Int) {
            holder.bind(aulasPorDia[dias[position]] ?: emptyList(), dias[position])
        }
        inner class PageHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val recycler: RecyclerView = itemView.findViewById(R.id.recyclerAulasPage)
            private val tvEmpty: TextView = itemView.findViewById(R.id.tvEmptyPage)
            init { recycler.layoutManager = LinearLayoutManager(itemView.context) }
            fun bind(aulas: List<Aula>, dia: String) {
                if (aulas.isEmpty()) {
                    recycler.visibility = View.GONE; recycler.adapter = null
                    tvEmpty.visibility = View.VISIBLE
                    tvEmpty.text = getString(R.string.horarios_nenhuma_aula_dia, rotulo(dia))
                } else {
                    tvEmpty.visibility = View.GONE; recycler.visibility = View.VISIBLE
                    recycler.adapter = AulasAdapter(aulas)
                }
            }
        }
    }

    private inner class AulasAdapter(private val items: List<Aula>) :
        RecyclerView.Adapter<AulasAdapter.ViewHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_aula_horario, parent, false)
            return ViewHolder(view)
        }
        override fun onBindViewHolder(holder: ViewHolder, position: Int) = holder.bind(items[position])
        override fun getItemCount() = items.size
        inner class ViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            private val txtCodigo: TextView = itemView.findViewById(R.id.txtCodigoDisciplina)
            private val txtNome: TextView = itemView.findViewById(R.id.txtNomeDisciplina)
            private val txtHorario: TextView = itemView.findViewById(R.id.txtHorario)
            private val txtSala: TextView = itemView.findViewById(R.id.txtSala)
            @SuppressLint("SetTextI18n")
            fun bind(aula: Aula) {
                txtCodigo.text = aula.codigoDisciplina
                txtNome.text = aula.nomeDisciplina.ifBlank { aula.codigoDisciplina }
                txtHorario.text = "${aula.horaInicio} – ${aula.horaFim}"
                txtSala.text = aula.sala.ifBlank { getString(R.string.horarios_sala_nao_informada) }
            }
        }
    }
}