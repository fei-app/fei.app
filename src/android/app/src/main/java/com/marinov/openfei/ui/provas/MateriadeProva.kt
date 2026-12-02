package com.marinov.openfei.ui.provas

import android.Manifest
import android.content.Intent
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.text.util.Linkify
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.MimeTypeMap
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.marinov.openfei.R
import com.marinov.openfei.background.CalendarSyncManager
import com.marinov.openfei.background.IgnoredEvents
import com.marinov.openfei.data.AnexoMoodle
import com.marinov.openfei.data.CalendarioRepository
import com.marinov.openfei.data.DownloadsPublisher
import com.marinov.openfei.ui.main.MainActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class MateriadeProva : Fragment() {

    companion object {
        private const val ARG_CODIGO = "codigo"
        private const val ARG_NOME = "nome"
        private const val ARG_DATA = "data"
        private const val ARG_TIPO = "tipo"
        private const val ARG_DESCRICAO = "descricao"
        private const val ARG_ANEXOS = "anexos"
        private const val ARG_IGNORE_KEY = "ignore_key"
    }

    private lateinit var barraCompartilhamento: LinearLayout
    private lateinit var progressBar: View
    private lateinit var txtErro: TextView
    private lateinit var txtTitulo: TextView
    private lateinit var txtConteudo: TextView
    private lateinit var containerAnexos: LinearLayout
    private lateinit var btnWhatsapp: MaterialButton
    private lateinit var btnClaude: MaterialButton
    private lateinit var btnChatgpt: MaterialButton
    private lateinit var btnPerplexity: MaterialButton
    private lateinit var btnIgnorar: MaterialButton

    private var codigoDisciplina = ""
    private var nomeDisciplina = ""
    private var dataProva = ""
    private var tipoProva = ""
    private var descricao = ""
    private var anexos: List<AnexoMoodle> = emptyList()
    private var ignoreKey = ""

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View {
        val root = inflater.inflate(R.layout.fragment_materia_prova, container, false)
        barraCompartilhamento = root.findViewById(R.id.barra_compartilhamento)
        progressBar = root.findViewById(R.id.progress_circular)
        txtErro = root.findViewById(R.id.txt_erro)
        txtTitulo = root.findViewById(R.id.txt_titulo)
        txtConteudo = root.findViewById(R.id.txt_conteudo)
        containerAnexos = root.findViewById(R.id.container_anexos)
        btnWhatsapp = root.findViewById(R.id.btn_whatsapp)
        btnClaude = root.findViewById(R.id.btn_claude)
        btnChatgpt = root.findViewById(R.id.btn_chatgpt)
        btnPerplexity = root.findViewById(R.id.btn_perplexity)
        btnIgnorar = root.findViewById(R.id.btn_ignorar_evento)

        arguments?.let {
            codigoDisciplina = it.getString(ARG_CODIGO) ?: ""
            nomeDisciplina = it.getString(ARG_NOME) ?: ""
            dataProva = it.getString(ARG_DATA) ?: ""
            tipoProva = it.getString(ARG_TIPO) ?: ""
            descricao = it.getString(ARG_DESCRICAO) ?: ""
            anexos = parseAnexos(it.getString(ARG_ANEXOS))
            ignoreKey = it.getString(ARG_IGNORE_KEY) ?: ""
        }
        exibirConteudo()
        configurarAcoesCompartilhamento()
        btnIgnorar.setOnClickListener { aoClicarIgnorar() }
        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.postDelayed({
            if (isAdded) (activity as? MainActivity)?.showBottomNavigation()
        }, 100)
    }

    /**
     * ★ FIX DO CRASH: o texto do Toast é resolvido ANTES de fechar o fragmento.
     * Na horizontal, cal.aoIgnorarEvento() remove este fragmento com
     * commitNowAllowingStateLoss() (síncrono) → depois disso getString()
     * chamaria requireContext() num fragmento já desanexado e crasharia.
     * Usamos applicationContext (sobrevive ao fragmento) para o Toast.
     */
    private fun aoClicarIgnorar() {
        if (ignoreKey.isEmpty() || !isAdded) return
        val ctx = requireContext().applicationContext
        val jaIgnorado = IgnoredEvents.isIgnoredKey(ctx, ignoreKey)

        // Resolve a mensagem ENQUANTO o fragmento ainda está attached.
        val mensagem = getString(
            if (jaIgnorado) R.string.evento_restaurado_sucesso
            else R.string.evento_ignorado_sucesso
        )

        if (jaIgnorado) IgnoredEvents.unignoreKey(ctx, ignoreKey)
        else IgnoredEvents.ignoreKey(ctx, ignoreKey)

        // Rebuild da agenda do sistema em background.
        CalendarSyncManager.requestSync(ctx, fetchOnline = false, force = true)

        val cal = parentFragment as? CalendarioProvas
        if (cal != null) {
            cal.aoIgnorarEvento()                 // painel: fecha e atualiza a lista
        } else {
            parentFragmentManager.popBackStack()  // tela cheia: volta ao calendário
        }

        Toast.makeText(ctx, mensagem, Toast.LENGTH_SHORT).show()
    }

    private fun exibirConteudo() {
        val titulo = if (tipoProva == "Moodle") nomeDisciplina
        else if (nomeDisciplina.isNotBlank()) "$codigoDisciplina - $nomeDisciplina - $dataProva ($tipoProva)"
        else "$codigoDisciplina - $dataProva ($tipoProva)"
        txtTitulo.text = titulo
        val temDescricaoMoodle = tipoProva == "Moodle" && descricao.isNotBlank()
        txtConteudo.text = when {
            temDescricaoMoodle -> descricao
            tipoProva == "Moodle" -> getString(R.string.materia_sem_descricao)
            else -> getString(R.string.materia_descricao_breve)
        }
        if (temDescricaoMoodle) {
            txtConteudo.setTextIsSelectable(true)
            Linkify.addLinks(txtConteudo, Linkify.WEB_URLS)
        }
        exibirAnexos()
        progressBar.visibility = View.GONE
        txtErro.visibility = View.GONE
        barraCompartilhamento.visibility = View.VISIBLE
        txtTitulo.visibility = View.VISIBLE
        txtConteudo.visibility = View.VISIBLE

        val ignorado = isAdded && IgnoredEvents.isIgnoredKey(requireContext(), ignoreKey)
        btnIgnorar.setText(if (ignorado) R.string.evento_restaurar else R.string.evento_ignorar)
        btnIgnorar.visibility = if (ignoreKey.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun parseAnexos(json: String?): List<AnexoMoodle> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            val type = object : TypeToken<List<AnexoMoodle>>() {}.type
            Gson().fromJson<List<AnexoMoodle>>(json, type).orEmpty()
        } catch (_: Exception) { emptyList() }
    }

    private fun exibirAnexos() {
        containerAnexos.removeAllViews()
        if (tipoProva != "Moodle" || anexos.isEmpty()) {
            containerAnexos.visibility = View.GONE
            return
        }
        val ctx = requireContext()
        val corLink = MaterialColors.getColor(containerAnexos, androidx.appcompat.R.attr.colorPrimary)
        val dp = resources.displayMetrics.density
        val outValue = android.util.TypedValue()
        ctx.theme.resolveAttribute(android.R.attr.selectableItemBackground, outValue, true)
        containerAnexos.addView(TextView(ctx).apply {
            text = getString(R.string.materia_anexos_titulo)
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(MaterialColors.getColor(containerAnexos, com.google.android.material.R.attr.colorOnSurface))
            setLineSpacing(0f, 1.25f)
            setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
        })
        anexos.forEach { anexo ->
            val tamanho = if (anexo.tamanho > 0)
                " (${android.text.format.Formatter.formatShortFileSize(ctx, anexo.tamanho)})" else ""
            containerAnexos.addView(TextView(ctx).apply {
                text = "${anexo.nome}$tamanho"
                textSize = 16f
                setLineSpacing(0f, 1.25f)
                setTextColor(corLink)
                paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG
                minHeight = (48 * dp).toInt()
                gravity = android.view.Gravity.CENTER_VERTICAL
                setBackgroundResource(outValue.resourceId)
                isClickable = true; isFocusable = true
                setOnClickListener { aoTocarAnexo(anexo, this) }
            })
        }
        containerAnexos.visibility = View.VISIBLE
    }

    private var anexoPendente: Pair<AnexoMoodle, View>? = null
    private val storagePermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            anexoPendente?.let { (anexo, item) -> baixarEAbrirAnexo(anexo, item) }
            anexoPendente = null
        }

    private fun aoTocarAnexo(anexo: AnexoMoodle, item: View) {
        if (DownloadsPublisher.precisaPermissaoLegado(requireContext())) {
            anexoPendente = anexo to item
            storagePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else baixarEAbrirAnexo(anexo, item)
    }

    private fun baixarEAbrirAnexo(anexo: AnexoMoodle, item: View) {
        item.isEnabled = false; item.alpha = 0.5f
        Toast.makeText(requireContext(), getString(R.string.materia_anexo_baixando, anexo.nome), Toast.LENGTH_SHORT).show()
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val mime = mimeDoAnexo(anexo)
                val uri = CalendarioRepository.baixarAnexoMoodle(anexo, mime)
                if (!isAdded) return@launch
                if (DownloadsPublisher.foiParaDownloads(uri))
                    Toast.makeText(requireContext(), getString(R.string.materia_anexo_salvo), Toast.LENGTH_SHORT).show()
                abrirArquivo(uri, mime)
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                if (isAdded) Toast.makeText(requireContext(), getString(R.string.materia_anexo_erro, e.message ?: ""), Toast.LENGTH_LONG).show()
            } finally { item.isEnabled = true; item.alpha = 1f }
        }
    }

    private fun mimeDoAnexo(anexo: AnexoMoodle): String {
        val doServidor = anexo.mimeType.lowercase()
        if (doServidor.isNotBlank() && !doServidor.startsWith("document/") && doServidor != "application/octet-stream")
            return doServidor
        val ext = anexo.nome.substringAfterLast('.', "").lowercase()
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
    }

    private fun abrirArquivo(uri: android.net.Uri, mime: String) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try { startActivity(intent) }
        catch (_: Exception) {
            Toast.makeText(requireContext(), getString(R.string.materia_anexo_sem_app), Toast.LENGTH_LONG).show()
        }
    }

    private fun configurarAcoesCompartilhamento() {
        btnWhatsapp.setOnClickListener { compartilharConteudo("com.whatsapp") }
        btnClaude.setOnClickListener { compartilharConteudo("com.anthropic.claude") }
        btnChatgpt.setOnClickListener { compartilharConteudo("com.openai.chatgpt") }
        btnPerplexity.setOnClickListener { compartilharConteudo("ai.perplexity.app.android") }
    }

    private fun compartilharConteudo(pacoteApp: String) {
        try {
            val texto = if (pacoteApp == "com.whatsapp") "${txtTitulo.text}\n${txtConteudo.text}"
            else getString(R.string.materia_resumo_prompt, txtTitulo.text.toString(), txtConteudo.text.toString())
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, texto)
            }
            if (isAppInstalled(pacoteApp)) { sendIntent.`package` = pacoteApp; startActivity(sendIntent) }
            else startActivity(Intent.createChooser(sendIntent, getString(R.string.compartilhar_via)))
        } catch (e: Exception) {
            android.util.Log.e("Compartilhamento", getString(R.string.materia_erro_compartilhar, e.message ?: ""))
        }
    }

    private fun isAppInstalled(packageName: String): Boolean = try {
        val pm = requireContext().packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
            pm.getApplicationInfo(packageName, android.content.pm.PackageManager.ApplicationInfoFlags.of(0))
        else @Suppress("DEPRECATION") pm.getApplicationInfo(packageName, 0)
        true
    } catch (_: android.content.pm.PackageManager.NameNotFoundException) { false }
}