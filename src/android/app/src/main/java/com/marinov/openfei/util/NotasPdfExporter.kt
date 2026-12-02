package com.marinov.openfei.util

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.util.Log
import com.marinov.openfei.R
import com.marinov.openfei.data.DownloadsPublisher
import com.marinov.openfei.data.Nota
import com.marinov.openfei.data.Perfil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Gera o PDF das notas com PdfDocument (nativo, sem dependências).
 * A4 retrato, paginação automática, cabeçalho com dados do aluno,
 * uma seção por disciplina (avaliações + média) e resumo final.
 *
 * O arquivo é escrito no cache interno e publicado em
 * Download/OpenFEI/Notas/ via DownloadsPublisher; se a publicação falhar
 * (API <= 28 sem permissão), devolve a Uri do cache via FileProvider.
 */
object NotasPdfExporter {

    private const val TAG = "NotasPdfExporter"
    private const val SUB_NOTAS = "Notas"

    private const val PAGE_W = 595
    private const val PAGE_H = 842
    private const val MARGIN = 40f
    private const val LIMITE = PAGE_H - MARGIN - 30f

    data class MateriaPdf(
        val codigo: String,
        val nome: String,
        val notas: List<Nota>,
        val media: String
    )

    private fun tinta(tamanho: Float, negrito: Boolean, cor: Int): Paint =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = tamanho
            color = cor
            typeface = if (negrito) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }

    private val pMarca = tinta(9.5f, true, 0xFF0061C1.toInt())
    private val pTitulo = tinta(20f, true, 0xFF0B1220.toInt())
    private val pInfo = tinta(10.5f, false, 0xFF5A6472.toInt())
    private val pMateria = tinta(12.5f, true, 0xFF0061C1.toInt())
    private val pRotulo = tinta(11f, false, 0xFF1A1F26.toInt())
    private val pValor = tinta(11f, true, 0xFF0B1220.toInt())
    private val pAprovado = tinta(10.5f, true, 0xFF1B5E20.toInt())
    private val pReprovado = tinta(10.5f, true, 0xFFB3261E.toInt())
    private val pRodape = tinta(8.5f, false, 0xFF7A828C.toInt())
    private val pLinha = Paint().apply { color = 0xFFD8DEE6.toInt(); strokeWidth = 0.8f }
    private val pLinhaForte = Paint().apply { color = 0xFF0061C1.toInt(); strokeWidth = 1.4f }

    suspend fun exportar(
        context: Context,
        materias: List<MateriaPdf>,
        perfil: Perfil?
    ): Uri? = withContext(Dispatchers.IO) {
        if (materias.isEmpty()) return@withContext null
        val app = context.applicationContext
        val doc = PdfDocument()

        val arquivo: File? = try {
            escrever(app, doc, materias, perfil)
            val dir = File(app.cacheDir, "notas").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val f = File(dir, "Notas_FEI_$stamp.pdf")
            FileOutputStream(f).use { doc.writeTo(it) }
            f
        } catch (e: Exception) {
            Log.e(TAG, "Falha ao gerar o PDF de notas", e)
            null
        } finally {
            runCatching { doc.close() }
        }

        if (arquivo == null) return@withContext null
        DownloadsPublisher.publicar(app, arquivo, arquivo.name, "application/pdf", SUB_NOTAS)
            ?: DownloadsPublisher.uriFileProvider(app, arquivo)
    }

    private fun escrever(
        context: Context,
        doc: PdfDocument,
        materias: List<MateriaPdf>,
        perfil: Perfil?
    ) {
        val largura = PAGE_W - 2 * MARGIN
        var numero = 0
        var pagina: PdfDocument.Page? = null
        var canvas: Canvas? = null
        var y = MARGIN

        fun altura(p: Paint): Float {
            val fm = p.fontMetrics
            return fm.descent - fm.ascent
        }

        fun fecharPagina() {
            val p = pagina ?: return
            val c = p.canvas
            c.drawLine(MARGIN, PAGE_H - 42f, PAGE_W - MARGIN, PAGE_H - 42f, pLinha)
            pRodape.textAlign = Paint.Align.LEFT
            c.drawText(context.getString(R.string.notas_pdf_rodape), MARGIN, PAGE_H - 26f, pRodape)
            pRodape.textAlign = Paint.Align.RIGHT
            c.drawText(
                context.getString(R.string.notas_pdf_pagina, numero),
                PAGE_W - MARGIN, PAGE_H - 26f, pRodape
            )
            pRodape.textAlign = Paint.Align.LEFT
            doc.finishPage(p)
            pagina = null
            canvas = null
        }

        fun novaPagina() {
            fecharPagina()
            numero++
            val info = PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, numero).create()
            val p = doc.startPage(info)
            pagina = p
            canvas = p.canvas
            y = MARGIN
        }

        fun espaco(h: Float) {
            if (pagina == null || y + h > LIMITE) novaPagina()
        }

        fun draw(txt: String, p: Paint, align: Paint.Align = Paint.Align.LEFT) {
            val c = canvas ?: return
            val x = if (align == Paint.Align.RIGHT) PAGE_W - MARGIN else MARGIN
            val anterior = p.textAlign
            p.textAlign = align
            c.drawText(txt, x, y - p.fontMetrics.ascent, p)
            p.textAlign = anterior
        }

        fun linhaSimples(txt: String, p: Paint, extra: Float = 0f) {
            val h = altura(p)
            espaco(h + extra)
            draw(txt, p)
            y += h + extra
        }

        fun linhaPar(esq: String, dir: String, pEsq: Paint, pDir: Paint, extra: Float = 4f) {
            val h = maxOf(altura(pEsq), altura(pDir))
            espaco(h + extra)
            draw(esq, pEsq, Paint.Align.LEFT)
            draw(dir, pDir, Paint.Align.RIGHT)
            y += h + extra
        }

        fun quebrar(txt: String, p: Paint): List<String> {
            if (p.measureText(txt) <= largura) return listOf(txt)
            val out = mutableListOf<String>()
            var atual = ""
            for (palavra in txt.split(" ")) {
                val teste = if (atual.isEmpty()) palavra else "$atual $palavra"
                if (p.measureText(teste) <= largura) {
                    atual = teste
                } else {
                    if (atual.isNotEmpty()) out.add(atual)
                    atual = palavra
                }
            }
            if (atual.isNotEmpty()) out.add(atual)
            return out.ifEmpty { listOf(txt) }
        }

        // ------------------------- cabeçalho -------------------------
        novaPagina()
        linhaSimples(context.getString(R.string.app_name).uppercase(Locale.getDefault()), pMarca, 2f)
        linhaSimples(context.getString(R.string.notas_pdf_titulo), pTitulo, 6f)
        if (perfil != null) {
            if (perfil.nome.isNotBlank()) {
                linhaSimples(context.getString(R.string.notas_pdf_aluno, perfil.nome), pInfo, 1f)
            }
            if (perfil.matricula.isNotBlank()) {
                linhaSimples(context.getString(R.string.notas_pdf_matricula, perfil.matricula), pInfo, 1f)
            }
            if (perfil.curso.isNotBlank()) {
                linhaSimples(context.getString(R.string.notas_pdf_curso, perfil.curso), pInfo, 1f)
            }
        }
        val agora = SimpleDateFormat("dd/MM/yyyy 'às' HH:mm", Locale.forLanguageTag("pt-BR"))
            .format(Date())
        linhaSimples(context.getString(R.string.notas_pdf_emitido, agora), pInfo, 10f)
        canvas?.drawLine(MARGIN, y, PAGE_W - MARGIN, y, pLinhaForte)
        y += 16f

        val semValor = context.getString(R.string.sem_valor)

        // ------------------------- disciplinas -------------------------
        for ((codigo, nome, notas, media) in materias) {
            val titulo = if (nome.isNotBlank() && nome != codigo) {
                "$codigo — $nome"
            } else {
                codigo
            }
            val partes = quebrar(titulo, pMateria)
            espaco(altura(pMateria) * partes.size + 6f)
            partes.forEach { draw(it, pMateria); y += altura(pMateria) }
            y += 5f

            if (notas.isEmpty()) {
                linhaSimples(context.getString(R.string.notas_pdf_sem_avaliacoes), pInfo, 4f)
            } else {
                notas.forEach { n ->
                    linhaPar(n.tipoProva, n.valor.ifBlank { semValor }, pRotulo, pValor)
                }
            }

            if (media.isNotBlank()) {
                val v = media.replace(",", ".").toFloatOrNull()
                val pDir = when {
                    v == null -> pValor
                    v >= 5f -> pAprovado
                    else -> pReprovado
                }
                val sufixo = when {
                    v == null -> ""
                    v >= 5f -> "  ·  " + context.getString(R.string.notas_pdf_aprovado)
                    else -> "  ·  " + context.getString(R.string.notas_pdf_reprovado)
                }
                linhaPar(
                    context.getString(R.string.notas_pdf_media),
                    media + sufixo, pValor, pDir, 6f
                )
            }

            y += 4f
            if (y + 12f <= LIMITE) {
                canvas?.drawLine(MARGIN, y, PAGE_W - MARGIN, y, pLinha)
                y += 12f
            }
        }

        // ------------------------- resumo -------------------------
        val total = materias.size
        val aprovadas = materias.count {
            val v = it.media.replace(",", ".").toFloatOrNull(); v != null && v >= 5f
        }
        val reprovadas = materias.count {
            val v = it.media.replace(",", ".").toFloatOrNull(); v != null && v < 5f
        }
        val semMedia = total - aprovadas - reprovadas

        espaco(altura(pMateria) + 6f + 4 * (altura(pRotulo) + 4f))
        draw(context.getString(R.string.notas_pdf_resumo), pMateria)
        y += altura(pMateria) + 6f
        linhaPar(context.getString(R.string.notas_pdf_resumo_disciplinas), total.toString(), pRotulo, pValor)
        linhaPar(context.getString(R.string.notas_pdf_resumo_aprovadas), aprovadas.toString(), pRotulo, pAprovado)
        linhaPar(context.getString(R.string.notas_pdf_resumo_reprovadas), reprovadas.toString(), pRotulo, pReprovado)
        linhaPar(context.getString(R.string.notas_pdf_resumo_sem_media), semMedia.toString(), pRotulo, pValor)

        fecharPagina()
    }
}