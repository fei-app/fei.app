package com.marinov.openfei.ui.chat

import android.content.Context
import android.net.Uri
import com.marinov.openfei.R
import com.marinov.openfei.core.CoreChatMember
import com.marinov.openfei.core.CoreChatMessage
import com.marinov.openfei.data.ChatRepository
import com.marinov.openfei.data.DownloadsPublisher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Exporta a conversa aberta como .txt (agrupada por data) e publica em Downloads. */
object ChatExporter {

    private const val SUBPASTA = "Conversas"

    suspend fun exportar(
        context: Context,
        titulo: String,
        mensagens: List<CoreChatMessage>,
        membros: List<CoreChatMember>,
        meuId: Long
    ): Uri? = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        if (mensagens.isEmpty()) return@withContext null
        runCatching {
            val dia = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
            val hora = SimpleDateFormat("HH:mm", Locale.getDefault())
            val carimbo = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
            val completo = SimpleDateFormat("dd/MM/yyyy 'às' HH:mm", Locale.getDefault())

            val sb = StringBuilder()
            sb.append(app.getString(R.string.chat_export_header_title, titulo)).append('\n')
            sb.append(app.getString(R.string.chat_export_header_date, completo.format(Date())))
                .append("\n\n")

            var ultimoDia = ""
            mensagens.sortedBy { it.timeCreated }.forEach { m ->
                val data = Date(m.timeCreated * 1000L)
                val d = dia.format(data)
                if (d != ultimoDia) {
                    sb.append("\n========== ").append(d).append(" ==========\n\n")
                    ultimoDia = d
                }
                val autor = if (meuId > 0L && m.userIdFrom == meuId) {
                    app.getString(R.string.chat_me)
                } else {
                    membros.firstOrNull { it.id == m.userIdFrom }?.fullName
                        ?.takeIf { it.isNotBlank() } ?: titulo
                }
                val corpo = ChatRepository.toPlainText(m.text).replace("\n", "\n    ")
                sb.append('[').append(hora.format(data)).append("] ")
                    .append(autor).append(": ").append(corpo).append('\n')
            }

            val dir = File(app.cacheDir, "conversas").apply { mkdirs() }
            val seguro = titulo.map { c ->
                if (c.isLetterOrDigit() || c == ' ' || c == '-' || c == '_') c else '_'
            }.joinToString("").trim().replace(Regex("\\s+"), "_").take(48).ifBlank { "conversa" }
            val nome = "Conversa_${seguro}_${carimbo.format(Date())}.txt"
            val arquivo = File(dir, nome)
            arquivo.writeText(sb.toString())

            DownloadsPublisher.publicar(app, arquivo, nome, "text/plain", SUBPASTA)
                ?: DownloadsPublisher.uriFileProvider(app, arquivo)
        }.getOrNull()
    }
}