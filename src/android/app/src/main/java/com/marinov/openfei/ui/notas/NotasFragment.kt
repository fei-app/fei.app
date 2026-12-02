package com.marinov.openfei.ui.notas

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.graphics.toColorInt
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.marinov.openfei.R
import com.marinov.openfei.data.Disciplina
import com.marinov.openfei.data.DisciplinasRepository
import com.marinov.openfei.data.DownloadsPublisher
import com.marinov.openfei.data.Nota
import com.marinov.openfei.data.NotasRepository
import com.marinov.openfei.data.PerfilRepository
import com.marinov.openfei.data.SessionExpiredException
import com.marinov.openfei.login.SessionManager
import com.marinov.openfei.ui.main.MainActivity
import com.marinov.openfei.util.NotasPdfExporter
import kotlinx.coroutines.CancellationException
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
    private var headerAdapter = ExportHeaderAdapter()
    private var isRefreshing = false
    private var exportando = false

    /** Cards já montados; na rotação só re-bind, sem recarregar. */
    private var cardsAtuais: List<SubjectData>? = null

    data class SubjectData(
        val codigo: String, val nome: String, val notas: List<Nota>, val media: String
    )

    /** API <= 28: sem permissão o PDF ainda sai, mas fica na pasta do app. */
    private val storagePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { gerarPdf() }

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

        headerAdapter = ExportHeaderAdapter()

        rvNotas.layoutManager =
            if (resources.getBoolean(R.bool.isTablet)) {
                GridLayoutManager(requireContext(), 2).apply {
                    // Posição 0 = header (botão Exportar PDF): ocupa a linha toda.
                    spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                        override fun getSpanSize(position: Int) = if (position == 0) 2 else 1
                    }
                }
            } else LinearLayoutManager(requireContext())

        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner, object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() { (activity as? MainActivity)?.navigateToHome() }
            }
        )

        val cards = cardsAtuais
        if (cards != null) {
            definirAdapter(cards)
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
        definirAdapter(cards)
    }

    /** Header (botão Exportar PDF) + cards, numa única lista que rola junto. */
    private fun definirAdapter(cards: List<SubjectData>) {
        rvNotas.adapter = ConcatAdapter(headerAdapter, NotasAdapter(cards))
    }

    // ------------------------------------------------------------------
    // Exportar PDF
    // ------------------------------------------------------------------

    private fun aoClicarExportar() {
        if (exportando || !isAdded) return
        if (cardsAtuais.isNullOrEmpty()) {
            Toast.makeText(requireContext(), getString(R.string.notas_pdf_sem_notas), Toast.LENGTH_SHORT).show()
            return
        }
        if (DownloadsPublisher.precisaPermissaoLegado(requireContext())) {
            storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            gerarPdf()
        }
    }

    private fun gerarPdf() {
        val cards = cardsAtuais
        if (cards.isNullOrEmpty() || exportando || !isAdded) return
        exportando = true
        headerAdapter.botaoHabilitado = false
        val app = requireContext().applicationContext
        Toast.makeText(app, getString(R.string.notas_pdf_gerando), Toast.LENGTH_SHORT).show()

        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val perfil = withContext(Dispatchers.IO) {
                    runCatching { PerfilRepository.obterPerfilCache() }.getOrNull()
                }
                val materias = cards.map {
                    NotasPdfExporter.MateriaPdf(it.codigo, it.nome, it.notas, it.media)
                }
                val uri = NotasPdfExporter.exportar(app, materias, perfil)
                if (!isAdded) return@launch
                if (uri == null) {
                    Toast.makeText(app, getString(R.string.notas_pdf_erro), Toast.LENGTH_LONG).show()
                    return@launch
                }
                Toast.makeText(
                    app,
                    getString(
                        if (DownloadsPublisher.foiParaDownloads(uri)) R.string.notas_pdf_salvo
                        else R.string.notas_pdf_salvo_app
                    ),
                    Toast.LENGTH_LONG
                ).show()
                abrirPdf(uri)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Erro ao exportar notas", e)
                if (isAdded) Toast.makeText(app, getString(R.string.notas_pdf_erro), Toast.LENGTH_LONG).show()
            } finally {
                exportando = false
                if (isAdded && view != null) headerAdapter.botaoHabilitado = true
            }
        }
    }

    private fun abrirPdf(uri: Uri) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/pdf")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(
                requireContext().applicationContext,
                getString(R.string.boletos_nenhum_app_pdf),
                Toast.LENGTH_LONG
            ).show()
        }
    }

    // ------------------------------------------------------------------
    // Estados
    // ------------------------------------------------------------------

    private fun showContent() {
        if (!isAdded) return
        loadingContainer.visibility = View.GONE
        contentContainer.visibility = View.VISIBLE
        tvEmptyNotas.visibility = View.GONE
        rvNotas.visibility = View.VISIBLE
    }

    private fun showEmptyState() {
        if (!isAdded) return
        loadingContainer.visibility = View.GONE
        contentContainer.visibility = View.VISIBLE
        rvNotas.adapter = null
        rvNotas.visibility = View.GONE
        tvEmptyNotas.visibility = View.VISIBLE
    }

    private fun showOfflineBar() { if (isAdded) barOffline.visibility = View.VISIBLE }
    private fun hideOfflineBar() { if (isAdded) barOffline.visibility = View.GONE }

    // ------------------------------------------------------------------
    // Adapters
    // ------------------------------------------------------------------

    /** Item único no topo da lista: botão "Exportar PDF". Rola junto com os cards. */
    inner class ExportHeaderAdapter : RecyclerView.Adapter<ExportHeaderAdapter.HeaderViewHolder>() {

        var botaoHabilitado: Boolean = true
            set(value) {
                if (field != value) {
                    field = value
                    notifyItemChanged(0)
                }
            }

        inner class HeaderViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val btnExportarPdf: MaterialButton = view.findViewById(R.id.btnExportarPdf)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): HeaderViewHolder {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_notas_header, parent, false)
            return HeaderViewHolder(view)
        }

        override fun onBindViewHolder(holder: HeaderViewHolder, position: Int) {
            holder.btnExportarPdf.isEnabled = botaoHabilitado
            holder.btnExportarPdf.setOnClickListener { aoClicarExportar() }
        }

        override fun getItemCount() = 1
    }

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