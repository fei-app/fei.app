package com.marinov.openfei.ui.chat

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.net.Uri
import android.os.Build
import androidx.core.content.edit
import com.marinov.openfei.R
import androidx.core.net.toUri

/**
 * Áudio do chat.
 *
 * - DENTRO do app (conversa aberta): send_message.mp3 ao enviar e
 *   received_message.mp3 quando o polling detecta mensagem nova.
 * - NOTIFICAÇÃO (fora da conversa): padrão new_message_notification.mp3,
 *   podendo ser trocado por professor no menu ⋮ → "Som de notificação".
 * - Os três sons do app são RESERVADOS: nunca aparecem no seletor.
 * - Cada professor tem um canal próprio (canais são imutáveis no Android,
 *   então trocar o toque recria o canal com novo id).
 */
object ChatAudio {

    private const val PREFS = "chat_audio_prefs"
    private const val KEY_TONE = "tone_"
    private const val KEY_CHANNEL = "channel_"
    const val TONE_SILENT = "silent"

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
        }
        sendId = loadRaw(app, sp, "send_message")
        receiveId = loadRaw(app, sp, "received_message")
        pool = sp
    }

    @SuppressLint("DiscouragedApi")
    private fun rawRes(ctx: Context, name: String): Int =
        ctx.resources.getIdentifier(name, "raw", ctx.packageName)

    private fun loadRaw(ctx: Context, sp: SoundPool, name: String): Int {
        val res = rawRes(ctx, name)
        return if (res != 0) runCatching { sp.load(ctx, res, 1) }.getOrDefault(0) else 0
    }

    fun rawUri(ctx: Context, name: String): Uri? {
        val res = rawRes(ctx, name)
        return if (res == 0) null else "android.resource://${ctx.packageName}/$res".toUri()
    }

    /** Toque padrão das notificações de mensagem. */
    fun defaultToneUri(ctx: Context): Uri? = rawUri(ctx, "new_message_notification")

    /** Toques oferecidos no seletor por professor (só os não reservados). */
    fun rawNames(ctx: Context): List<String> {
        val names = sortedSetOf<String>()
        runCatching { R.raw::class.java.fields.forEach { names.add(it.name) } }
        return names.filter { it !in RESERVED && rawRes(ctx, it) != 0 }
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
        val oldChannel = p.getString(KEY_CHANNEL + key, null)
        p.edit {
            if (value == null) remove(KEY_TONE + key) else putString(KEY_TONE + key, value)
            remove(KEY_CHANNEL + key)
        }
        if (oldChannel != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { nm(ctx).deleteNotificationChannel(oldChannel) }
        }
    }

    fun toneUri(ctx: Context, key: String): Uri? = when (val t = tone(ctx, key)) {
        TONE_SILENT -> null
        null -> defaultToneUri(ctx)
        else -> runCatching { t.toUri() }.getOrNull()
    }

    private fun nm(ctx: Context) =
        ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    /** Canal exclusivo do professor, com o toque escolhido. */
    fun channelId(ctx: Context, key: String, displayName: String): String {
        val toneValue = tone(ctx, key) ?: "default"
        val id = "moodle_chat_${key}_${Integer.toHexString(toneValue.hashCode())}"
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return id
        val p = prefs(ctx)
        if (p.getString(KEY_CHANNEL + key, null) == id) return id
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val channel = NotificationChannel(
            id, displayName, NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = ctx.getString(R.string.chat_tone_channel_desc, displayName)
            when {
                tone(ctx, key) == TONE_SILENT -> setSound(null, null)
                else -> toneUri(ctx, key)?.let { setSound(it, attrs) }
                // sem arquivo em res/raw → mantém o som padrão do sistema
            }
        }
        runCatching { nm(ctx).createNotificationChannel(channel) }
        p.edit { putString(KEY_CHANNEL + key, id) }
        return id
    }
}