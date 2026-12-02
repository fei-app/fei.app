package com.marinov.openfei.data

import android.content.Context
import android.net.Uri
import android.util.Log
import com.marinov.openfei.cache.CacheHelper
import com.marinov.openfei.cache.SyncBaseline
import com.marinov.openfei.core.CoreResult
import com.marinov.openfei.core.OpenFeiCore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * ★ Resultado do diff de boletos:
 *  - [abertos]: boletos que FICARAM em aberto (novos ou mudança de status).
 *  - [pagos]:   boletos que FICARAM pagos (novos já pagos ou mudança de status).
 * Listas vazias = nada a notificar (primeira execução, dados nulos, etc.).
 */
data class AlteracaoBoletos(
    val abertos: List<Boleto> = emptyList(),
    val pagos: List<Boleto> = emptyList()
) {
    val temAlteracao: Boolean get() = abertos.isNotEmpty() || pagos.isNotEmpty()
}

object BoletosRepository {

    private const val TAG = "BoletosRepository"

    private lateinit var appContext: Context

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    suspend fun getBoletos(online: Boolean): List<Boleto> {
        return if (online) {
            try {
                persistirBoletos(fetchBoletosFromRust())
            } catch (e: SessionExpiredException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Erro ao buscar boletos online", e)
                CacheHelper.getCachedBoletos()
            }
        } else {
            CacheHelper.getCachedBoletos()
        }
    }

    /**
     * ★ BUG 80 (mantido): nunca notifica na primeira execução nem com dados nulos.
     * ★ NOVO: devolve QUAIS boletos ficaram abertos e quais ficaram pagos,
     *   para o worker disparar notificações específicas por status.
     */
    suspend fun atualizaBoletos(): AlteracaoBoletos {
        return try {
            if (!::appContext.isInitialized) {
                Log.w(TAG, "BoletosRepository sem contexto — sync sem notificação")
                return AlteracaoBoletos()
            }

            // Linhas totalmente vazias (parse parcial) são descartadas.
            val novos = fetchBoletosFromRust()
                .filter { it.tituloId.isNotBlank() || it.vencimento.isNotBlank() }

            // 1) Dados nulos do servidor.
            if (novos.isEmpty()) {
                Log.w(TAG, "Boletos: servidor devolveu 0 registros válidos — nada a comparar")
                return AlteracaoBoletos()
            }

            val antigos = CacheHelper.getCachedBoletos()

            // 2) Primeira execução (ou cache perdido): semeia em silêncio.
            if (!SyncBaseline.isEstablished(appContext, SyncBaseline.BOLETOS) || antigos.isEmpty()) {
                Log.i(TAG, "Boletos: primeira execução — semeando ${novos.size} registros SEM notificar")
                CacheHelper.saveBoletosCache(novos)
                SyncBaseline.markEstablished(appContext, SyncBaseline.BOLETOS)
                return AlteracaoBoletos()
            }

            // 3) Comparação real por identidade estável.
            val mapaAntigos = antigos.associateBy { chaveBoleto(it) }
            val mapaNovos = novos.associateBy { chaveBoleto(it) }

            val abertos = mutableListOf<Boleto>()
            val pagos = mutableListOf<Boleto>()

            for ((chave, novo) in mapaNovos) {
                val statusAntigo = mapaAntigos[chave]?.status.orEmpty()
                when {
                    novo.status.equals("ABERTO", ignoreCase = true) &&
                            !statusAntigo.equals("ABERTO", ignoreCase = true) -> abertos.add(novo)

                    novo.status.equals("PAGO", ignoreCase = true) &&
                            !statusAntigo.equals("PAGO", ignoreCase = true) -> pagos.add(novo)
                }
            }

            // Qualquer mudança (inclusive remoções/correção de data) atualiza o cache,
            // mas só as transições de status acima geram notificação.
            val houveMudanca = mapaNovos.keys != mapaAntigos.keys ||
                    mapaNovos.any { (chave, novo) -> mapaAntigos[chave] != novo }

            if (houveMudanca) CacheHelper.saveBoletosCache(novos)

            AlteracaoBoletos(abertos = abertos, pagos = pagos)
        } catch (e: SessionExpiredException) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Erro em atualizaBoletos", e)
            AlteracaoBoletos()
        }
    }

    /**
     * ★ Identidade estável = VENCIMENTO.
     * O portal só expõe o `tituloId` (checkbox) enquanto o boleto está ABERTO;
     * quando é pago, o id some do HTML. Usar o vencimento garante que a
     * transição ABERTO → PAGO seja vista como MUDANÇA no mesmo boleto
     * (e não como "boleto removido + boleto novo").
     */
    private fun chaveBoleto(boleto: Boleto): String =
        boleto.vencimento.trim().ifBlank { boleto.tituloId.trim() }

    /** ★ BUG 80: vazio nunca destrói cache válido. */
    private fun persistirBoletos(novos: List<Boleto>): List<Boleto> {
        val cache = CacheHelper.getCachedBoletos()
        if (novos.isEmpty() && cache.isNotEmpty()) {
            Log.w(TAG, "Boletos vazios online — mantendo cache (${cache.size})")
            return cache
        }
        CacheHelper.saveBoletosCache(novos)
        return novos
    }

    /**
     * Rust grava o PDF no cache interno do app (sempre permitido) e depois o publicamos em
     * Download/OpenFEI/Boletos via [DownloadsPublisher]. Se a publicação falhar (p.ex. API <= 28
     * sem permissão), devolvemos uma Uri do arquivo em cache para o PDF ainda poder ser aberto.
     */
    suspend fun baixaBoleto(tituloId: String, vencimento: String): Uri? = withContext(Dispatchers.IO) {
        try {
            ensureFeiSessionOrThrow("baixar boleto")
            val cacheDir = File(appContext.cacheDir, "boletos").apply { mkdirs() }
            when (val result = OpenFeiCore.downloadBoleto(tituloId, vencimento, cacheDir.absolutePath)) {
                is CoreResult.Success -> {
                    val srcFile = File(result.data.path)
                    if (!srcFile.exists()) return@withContext null
                    DownloadsPublisher.publicar(
                        appContext, srcFile, srcFile.name,
                        "application/pdf", DownloadsPublisher.SUB_BOLETOS
                    ) ?: DownloadsPublisher.uriFileProvider(appContext, srcFile)
                }
                is CoreResult.Error -> {
                    Log.e(TAG, "Erro ao baixar boleto: ${result.code} - ${result.message}")
                    null
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Erro ao baixar boleto $tituloId", e)
            null
        }
    }

    private suspend fun fetchBoletosFromRust(): List<Boleto> = withContext(Dispatchers.IO) {
        ensureFeiSessionOrThrow("boletos")
        when (val result = OpenFeiCore.fetchBoletos()) {
            is CoreResult.Success -> result.data.map { core ->
                Boleto(
                    vencimento = core.vencimento,
                    status = core.status,
                    dataPagamento = core.dataPagamento,
                    tituloId = core.tituloId
                )
            }
            is CoreResult.Error -> {
                if (result.code == "SESSION_EXPIRED") throw SessionExpiredException(result.message)
                throw IOException(result.message)
            }
        }
    }
}