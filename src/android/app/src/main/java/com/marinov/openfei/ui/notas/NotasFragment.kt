package com.marinov.openfei.ui.notas

import android.annotation.SuppressLint
import android.content.res.Configuration
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.core.content.ContextCompat
import androidx.core.graphics.toColorInt
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.marinov.openfei.R
import com.marinov.openfei.data.Disciplina
import com.marinov.openfei.data.DisciplinasRepository
import com.marinov.openfei.data.Nota
import com.marinov.openfei.data.NotasRepository
import com.marinov.openfei.data.SessionExpiredException
import com.marinov.openfei.login.SessionManager
import com.marinov.openfei.ui.main.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class NotasFragment : Fragment(), MainActivity.RefreshableFragment {

    private companion object { const val TAG = "NotasFragment" }

    private lateinit var loadingContainer: FrameLayout
    private lateinit var contentContainer: LinearLayout
    private lateinit var barOffline: LinearLayout
    private lateinit var rvNotas: RecyclerView
    private lateinit var tvEmptyNotas: TextView
    private var isRefreshing = false

    /** ★ Cards já montados; na rotação só re-bind, sem recarregar. */
    private var cardsAtuais: List<SubjectData>? = null

    data class SubjectData(
        val codigo: String, val nome: String, val notas: List<Nota>, val media: String
    )

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_notas, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        loadingContainer = view.findViewById(R.id.loadingContainer)
        contentContainer = view.findViewById(R.id.contentContainer)
        barOffline = view.findViewById(R.id.barOffline)
        rvNotas = view.findViewById(R.id.rvNotas)
        tvEmptyNotas = view.findViewById(R.id.tvEmptyNotas)
        view.findViewById<Button>(R.id.btnLogin).setOnClickListener { loadNotas() }

        rvNotas.layoutManager =
            if (resources.getBoolean(R.bool.isTablet)) GridLayoutManager(requireContext(), 2)
            else LinearLayoutManager(requireContext())

        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner, object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() { (activity as? MainActivity)?.navigateToHome() }
            }
        )

        val cards = cardsAtuais
        if (cards != null) {
            rvNotas.adapter = NotasAdapter(cards)
            showContent()
        } else loadNotas()
    }

    override fun onRefresh() { isRefreshing = true; loadNotas() }

    private fun loadNotas() {
        viewLifecycleOwner.lifecycleScope.launch {
            val mainActivity = activity as? MainActivity ?: return@launch
            when (mainActivity.checkConnectionAndSession()) {
                SessionManager.STATUS_OFFLINE -> { showOfflineBar(); loadNotasData(false) }
                SessionManager.STATUS_ONLINE_OK -> { hideOfflineBar(); loadNotasData(true) }
            }
            if (isRefreshing) { mainActivity.setRefreshing(false); isRefreshing = false }
        }
    }

    private suspend fun loadNotasData(online: Boolean) {
        try {
            val notasDeferred = viewLifecycleOwner.lifecycleScope.async(Dispatchers.IO) {
                NotasRepository.obterNotas(online = online)
            }
            val disciplinasDeferred = viewLifecycleOwner.lifecycleScope.async(Dispatchers.IO) {
                runCatching { DisciplinasRepository.obterDisciplinas(online = online) }.getOrElse { emptyList() }
            }
            val mediasDeferred = viewLifecycleOwner.lifecycleScope.async(Dispatchers.IO) {
                runCatching { NotasRepository.obterMedias(online = online) }.getOrElse { emptyMap() }
            }
            val notas = notasDeferred.await()
            val disciplinas = disciplinasDeferred.await()
            val medias = mediasDeferred.await()
            if (!isAdded) return
            withContext(Dispatchers.Main) {
                if (!isAdded) return@withContext
                if (notas.isNotEmpty()) { buildCards(notas, disciplinas, medias); showContent() }
                else showEmptyState()
            }
        } catch (_: SessionExpiredException) {
            withContext(Dispatchers.Main) { if (isAdded) (activity as? MainActivity)?.checkConnectionAndSession() }
        } catch (e: Exception) {
            Log.e(TAG, "Erro ao obter notas", e)
            withContext(Dispatchers.Main) { if (isAdded) showEmptyState() }
        }
    }

    private fun buildCards(notas: List<Nota>, disciplinas: List<Disciplina>, medias: Map<String, String>) {
        val mapa = disciplinas.associateBy { it.codigo }
        val cards = notas.groupBy { it.codigoDisciplina }.map { (codigo, lista) ->
            SubjectData(codigo, mapa[codigo]?.nome ?: codigo, lista, medias[codigo] ?: "")
        }.sortedBy { it.nome }
        cardsAtuais = cards
        rvNotas.adapter = NotasAdapter(cards)
    }

    private fun showContent() {
        if (!isAdded) return
        loadingContainer.visibility = View.GONE; contentContainer.visibility = View.VISIBLE
        tvEmptyNotas.visibility = View.GONE; rvNotas.visibility = View.VISIBLE
    }
    private fun showEmptyState() {
        if (!isAdded) return
        loadingContainer.visibility = View.GONE; contentContainer.visibility = View.VISIBLE
        rvNotas.adapter = null; rvNotas.visibility = View.GONE; tvEmptyNotas.visibility = View.VISIBLE
    }
    private fun showOfflineBar() { if (isAdded) barOffline.visibility = View.VISIBLE }
    private fun hideOfflineBar() { if (isAdded) barOffline.visibility = View.GONE }

    inner class NotasAdapter(private val items: List<SubjectData>) :
        RecyclerView.Adapter<NotasAdapter.ViewHolder>() {

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val tvDisciplinaTitle: TextView = view.findViewById(R.id.tvDisciplinaTitle)
            val llNotasContainer: LinearLayout = view.findViewById(R.id.llNotasContainer)
            val tvMedia: TextView = view.findViewById(R.id.tvMedia)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val view = LayoutInflater.from(parent.context).inflate(R.layout.item_nota_card, parent, false)
            return ViewHolder(view)
        }

        @SuppressLint("SetTextI18n")
        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = items[position]
            val context = holder.itemView.context
            holder.tvDisciplinaTitle.text = "${item.codigo} - ${item.nome}"
            holder.llNotasContainer.removeAllViews()
            for ((_, _, tipoProva, valor) in item.notas) {
                holder.llNotasContainer.addView(TextView(context).apply {
                    text = "$tipoProva: ${valor.takeIf { it.isNotBlank() } ?: context.getString(R.string.sem_valor)}"
                    setTextColor(ContextCompat.getColor(context, R.color.colorOnSurface))
                    textSize = 14f; setPadding(0, 4, 0, 4)
                })
            }
            if (item.media.isNotBlank()) {
                holder.tvMedia.visibility = View.VISIBLE
                val night = (context.resources.configuration.uiMode and
                        Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
                val aprovado = if (night) "#81C784".toColorInt() else "#2E7D32".toColorInt()
                val reprovado = if (night) "#E57373".toColorInt() else "#C62828".toColorInt()
                val value = item.media.replace(",", ".").toFloatOrNull()
                when {
                    value != null && value >= 5f -> {
                        holder.tvMedia.text = context.getString(R.string.notas_media_aprovado, item.media)
                        holder.tvMedia.setTextColor(aprovado)
                    }
                    value != null -> {
                        holder.tvMedia.text = context.getString(R.string.notas_media_reprovado, item.media)
                        holder.tvMedia.setTextColor(reprovado)
                    }
                    else -> {
                        holder.tvMedia.text = context.getString(R.string.notas_media, item.media)
                        holder.tvMedia.setTextColor(ContextCompat.getColor(context, R.color.colorOnSurface))
                    }
                }
            } else holder.tvMedia.visibility = View.GONE
        }

        override fun getItemCount() = items.size
    }
}