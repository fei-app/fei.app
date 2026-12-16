package com.marinov.openfei.ui.chat

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.content.edit
import com.marinov.openfei.R

/**
 * Áudio do chat.
 *
 * ★ RELEASE: o AGP (shrinkResources) obfusca os NOMES das entradas em
 *   resources.arsc e encurta os caminhos (res/raw/x.mp3 → res/AB.mp3).
 *   Por isso getIdentifier("send_message","raw",…) devolve 0 e o som morre.
 *   Aqui os três sons do app são referenciados por R.raw.* (ID compilado,
 *   imune à obfuscação) e as URIs usam o ID, nunca o nome.
 *
 * - DENTRO do app: send_message ao enviar, received_message ao receber.
 * - NOTIFICAÇÃO: new_message_notification por padrão, trocável por professor.
 * - O id do canal embute o ID do recurso: como o ID muda a cada build, o
 *   canal é recriado após atualizar o app (canais são imutáveis).
 */
object ChatAudio {

    private const val TAG = "ChatAudio"
    private const val PREFS = "chat_audio_prefs"
    private const val KEY_TONE = "tone_"
    private const val KEY_CHANNEL = "channel_"
    private const val CHANNEL_VERSION = "v4"

    const val TONE_SILENT = "silent"

    /** Sons do app: nunca aparecem no seletor de toque por professor. */
    private val RESERVED = setOf(
        "send_message", "received_message", "new_message_notification", "keep"
    )

    private var appContext: Context? = null
    private var pool: SoundPool? = null
    private var sendId = 0
    private var receiveId = 0
    private val loaded = HashSet<Int>()

    fun init(context: Context) {
        if (pool != null) return
        val app = context.applicationContext
        appContext = app
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val sp = SoundPool.Builder().setMaxStreams(3).setAudioAttributes(attrs).build()
        sp.setOnLoadCompleteListener { _, sampleId, status ->
            if (status == 0) synchronized(loaded) { loaded.add(sampleId) }
            else Log.w(TAG, "SoundPool falhou ao carregar amostra $sampleId (status=$status)")
        }
        sendId = load(app, sp, R.raw.send_message)
        receiveId = load(app, sp, R.raw.received_message)
        pool = sp
    }

    private fun load(ctx: Context, sp: SoundPool, resId: Int): Int {
        if (!temConteudo(ctx, resId)) {
            Log.w(TAG, "res/raw vazio (id=$resId) — confira res/raw/keep.xml")
            return 0
        }
        return runCatching { sp.load(ctx, resId, 1) }.getOrDefault(0)
    }

    /** Detecta o dummy de ~0 bytes que o resource shrinker deixa no lugar. */
    private fun temConteudo(ctx: Context, resId: Int): Boolean {
        if (resId == 0) return false
        val porFd = runCatching {
            ctx.resources.openRawResourceFd(resId).use { it.length }
        }.getOrNull()
        if (porFd != null) return porFd > 0L
        return runCatching {
            ctx.resources.openRawResource(resId).use { it.available() > 0 }
        }.getOrDefault(false)
    }

    /** ★ URI por ID — o nome da entrada pode estar obfuscado no release. */
    private fun uriPorId(ctx: Context, resId: Int): Uri? {
        if (!temConteudo(ctx, resId)) return null
        return Uri.parse("android.resource://${ctx.packageName}/$resId")
    }

    /**
     * Resolve um raw pelo nome SEM getIdentifier: os campos de R.raw são
     * compilados com os nomes originais, mesmo que o .arsc seja obfuscado.
     * Os três sons do app vão direto ao campo estático (à prova de R8).
     */
    private fun resPorNome(ctx: Context, name: String): Int = when (name) {
        "send_message" -> R.raw.send_message
        "received_message" -> R.raw.received_message
        "new_message_notification" -> R.raw.new_message_notification
        else -> runCatching {
            R.raw::class.java.getField(name).getInt(null)
        }.getOrDefault(0)
    }

    fun rawUri(ctx: Context, name: String): Uri? = uriPorId(ctx, resPorNome(ctx, name))

    /** Som padrão das notificações de mensagem. */
    fun defaultToneUri(ctx: Context): Uri? = uriPorId(ctx, R.raw.new_message_notification)

    /** Toques oferecidos no seletor por professor (só os não reservados). */
    fun rawNames(ctx: Context): List<String> {
        val nomes = runCatching {
            R.raw::class.java.fields.map { it.name }
        }.getOrDefault(emptyList())
        return nomes.filter { it !in RESERVED && temConteudo(ctx, resPorNome(ctx, it)) }.sorted()
    }

    fun playSend() = play(sendId)
    fun playReceived() = play(receiveId)

    private fun play(sampleId: Int) {
        val sp = pool ?: return
        val ctx = appContext ?: return
        if (sampleId == 0) return
        synchronized(loaded) { if (!loaded.contains(sampleId)) return }
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (am != null && am.ringerMode == AudioManager.RINGER_MODE_SILENT) return
        val volume = am?.getStreamVolume(AudioManager.STREAM_NOTIFICATION)?.toFloat() ?: 1f
        val max = am?.getStreamMaxVolume(AudioManager.STREAM_NOTIFICATION)?.toFloat() ?: 1f
        val v = if (max > 0f) (volume / max).coerceIn(0f, 1f) else 1f
        if (v <= 0f) return
        runCatching { sp.play(sampleId, v, v, 1, 0, 1f) }
    }

    // ---------------------------------------------------------------- toques

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun toneKey(peerId: Long, conversationId: Long): String =
        if (peerId > 0L) "p$peerId" else "c$conversationId"

    fun tone(ctx: Context, key: String): String? = prefs(ctx).getString(KEY_TONE + key, null)

    fun setTone(ctx: Context, key: String, value: String?) {
        val p = prefs(ctx)
        val antigo = p.getString(KEY_CHANNEL + key, null)
        p.edit {
            if (value == null) remove(KEY_TONE + key) else putString(KEY_TONE + key, value)
            remove(KEY_CHANNEL + key)
        }
        if (antigo != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { nm(ctx).deleteNotificationChannel(antigo) }
        }
    }

    /**
     * ★ Migração de toques gravados por versões antigas:
     *   android.resource://pkg/raw/NOME  →  android.resource://pkg/<ID>
     * Se não resolver mais, volta ao padrão.
     */
    private fun normalizar(ctx: Context, valor: String?): String? {
        if (valor == null || valor == TONE_SILENT) return valor
        if (!valor.startsWith("android.resource://")) return valor
        val uri = runCatching { Uri.parse(valor) }.getOrNull() ?: return null
        val segs = uri.pathSegments
        if (segs.size == 1) {
            val id = segs[0].toIntOrNull() ?: return null
            return if (temConteudo(ctx, id)) valor else null
        }
        val nome = segs.lastOrNull() ?: return null
        val id = resPorNome(ctx, nome)
        return uriPorId(ctx, id)?.toString()
    }

    fun toneUri(ctx: Context, key: String): Uri? {
        val bruto = tone(ctx, key)
        if (bruto == TONE_SILENT) return null
        val normal = normalizar(ctx, bruto)
        if (normal != bruto) {
            prefs(ctx).edit {
                if (normal == null) remove(KEY_TONE + key) else putString(KEY_TONE + key, normal)
                remove(KEY_CHANNEL + key)
            }
        }
        return when {
            normal == null -> defaultToneUri(ctx)
            else -> runCatching { Uri.parse(normal) }.getOrNull() ?: defaultToneUri(ctx)
        }
    }

    private fun nm(ctx: Context) =
        ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    /** Canal exclusivo do professor, com o toque escolhido. */
    fun channelId(ctx: Context, key: String, displayName: String): String {
        val uri = toneUri(ctx, key)
        val base = uri?.toString() ?: tone(ctx, key) ?: "default"
        val id = "moodle_chat_${CHANNEL_VERSION}_${key}_${Integer.toHexString(base.hashCode())}"
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return id
        val p = prefs(ctx)
        val anterior = p.getString(KEY_CHANNEL + key, null)
        if (anterior == id) return id
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val canal = NotificationChannel(
            id, displayName, NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = ctx.getString(R.string.chat_tone_channel_desc, displayName)
            when {
                tone(ctx, key) == TONE_SILENT -> setSound(null, null)
                uri != null -> setSound(uri, attrs)
                // arquivo ausente → mantém o som padrão do sistema
            }
        }
        runCatching {
            val manager = nm(ctx)
            if (anterior != null && anterior != id) manager.deleteNotificationChannel(anterior)
            manager.createNotificationChannel(canal)
        }
        p.edit { putString(KEY_CHANNEL + key, id) }
        return id
    }
}