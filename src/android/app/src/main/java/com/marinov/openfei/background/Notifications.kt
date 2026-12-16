package com.marinov.openfei.background

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.util.Log
import android.widget.RemoteViews
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.marinov.openfei.R
import com.marinov.openfei.cache.CacheHelper
import com.marinov.openfei.data.Nota
import com.marinov.openfei.ui.main.MainActivity
import androidx.core.net.toUri

/**
 * Centraliza o envio de notificações de sync.
 * Chat: título = nome do professor (ou da conversa em grupo);
 * texto = conteúdo da mensagem; som = res/raw/new_message_notification.mp3.
 * Toque → abre DIRETO na conversa correspondente (deep link preservado).
 */
object Notifications {

    private const val TAG = "Notifications"
    private const val CH_NOTAS = "notas_channel"
    private const val CH_BOLETOS = "boletos_channel"
    private const val CH_HORARIO = "calendar_update_channel"

    /** v2: canais são imutáveis depois de criados; o legado é deletado. */
    private const val CH_CHAT = "moodle_chat_channel_v2"
    private const val CH_CHAT_LEGACY = "moodle_chat_channel"

    private const val ID_NOTAS = 4001
    private const val ID_BOLETOS_ABERTO = 3001
    private const val ID_BOLETOS_PAGO = 3002
    private const val ID_HORARIO = 2001
    private const val ID_CHAT_BASE = 5000

    private const val REQ_BOLETO_OPCOES = 3100
    private const val REQ_BOLETO_SNOOZE_BASE = 3110
    private const val REQ_BOLETO_LEMBRETE = 3190
    private const val REQ_BOLETO_VOLTAR = 3191

    private const val PREFS_BOLETO_REMINDER = "boleto_reminder_prefs"
    private const val KEY_REMINDER_TRIGGER_AT = "reminder_trigger_at"
    private const val KEY_ABERTO_DATAS = "aberto_vencimentos"

    /** res/raw/new_message_notification.mp3 */
    private fun chatSoundUri(context: Context): Uri =
        "android.resource://${context.packageName}/raw/new_message_notification".toUri()

    private fun chatNotificationId(conversationId: Long): Int =
        ID_CHAT_BASE + (conversationId % 100_000L).toInt()

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CH_NOTAS, context.getString(R.string.notif_canal_notas), NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(CH_BOLETOS, context.getString(R.string.notif_canal_boletos), NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(CH_HORARIO, context.getString(R.string.notif_canal_horario), NotificationManager.IMPORTANCE_DEFAULT))

        nm.deleteNotificationChannel(CH_CHAT_LEGACY)
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        nm.createNotificationChannel(
            NotificationChannel(CH_CHAT, context.getString(R.string.notif_canal_chat), NotificationManager.IMPORTANCE_DEFAULT).apply {
                setSound(chatSoundUri(context), attrs)
            }
        )
    }

    fun sendNotas(context: Context, notasAlteradas: List<Nota>) {
        if (!hasPermission(context)) return
        val text = buildString {
            notasAlteradas.forEach { n ->
                append("${n.nomeDisciplina} (${n.codigoDisciplina}) - ${n.tipoProva}: ${n.valor}\n")
            }
        }.trim()
        val notif = NotificationCompat.Builder(context, CH_NOTAS)
            .setSmallIcon(R.drawable.ic_new_grades)
            .setContentTitle(context.getString(R.string.notif_notas_titulo))
            .setContentText(context.getString(R.string.notif_notas_texto))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(mainPendingIntent(context, 0, "notas"))
            .setAutoCancel(true)
            .build()
        notifySafely(context, ID_NOTAS, notif)
    }

    fun sendBoletoAberto(context: Context, vencimentos: List<String>) {
        if (!hasPermission(context)) return
        val datas = vencimentos.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(", ")
        postarNotificacaoAberto(context, datas.ifBlank { context.getString(R.string.sem_valor) })
    }

    fun repostBoletoAberto(context: Context) {
        if (!hasPermission(context)) return
        var datas = reminderPrefs(context).getString(KEY_ABERTO_DATAS, null)?.trim().orEmpty()
        if (datas.isEmpty()) {
            CacheHelper.init(context)
            val abertos = CacheHelper.getCachedBoletos().filter { it.status.equals("ABERTO", ignoreCase = true) }
            if (abertos.isEmpty()) { Log.d(TAG, "Reposta abortada: nenhum boleto em aberto"); return }
            datas = abertos.map { it.vencimento.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(", ")
        }
        postarNotificacaoAberto(context, datas)
    }

    private fun postarNotificacaoAberto(context: Context, datas: String) {
        cancelBoletoReminder(context)
        reminderPrefs(context).edit { putString(KEY_ABERTO_DATAS, datas) }
        val texto = context.getString(R.string.notif_boleto_aberto_texto, datas)
        val notif = NotificationCompat.Builder(context, CH_BOLETOS)
            .setSmallIcon(R.drawable.ic_bill)
            .setContentTitle(context.getString(R.string.notif_boleto_aberto_titulo))
            .setContentText(texto)
            .setStyle(NotificationCompat.BigTextStyle().bigText(texto))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(mainPendingIntent(context, 300, "boletos"))
            .setAutoCancel(true)
            .addAction(0, context.getString(R.string.notif_boletos_lembrar_mais_tarde), boletosOpcoesPendingIntent(context))
            .build()
        notifySafely(context, ID_BOLETOS_ABERTO, notif)
    }

    fun sendBoletoPago(context: Context) {
        if (!hasPermission(context)) return
        val notif = NotificationCompat.Builder(context, CH_BOLETOS)
            .setSmallIcon(R.drawable.ic_bill)
            .setContentTitle(context.getString(R.string.notif_boleto_pago_titulo))
            .setContentText(context.getString(R.string.notif_boleto_pago_texto))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(mainPendingIntent(context, 301, "boletos"))
            .setAutoCancel(true)
            .build()
        notifySafely(context, ID_BOLETOS_PAGO, notif)
        CacheHelper.init(context)
        val restamAbertos = CacheHelper.getCachedBoletos().any { it.status.equals("ABERTO", ignoreCase = true) }
        if (!restamAbertos) {
            NotificationManagerCompat.from(context).cancel(ID_BOLETOS_ABERTO)
            cancelBoletoReminder(context)
        }
    }

    fun sendBoletosSnoozeOptions(context: Context) {
        if (!hasPermission(context)) return
        val remoteViews = RemoteViews(context.packageName, R.layout.notification_boleto_snooze).apply {
            setTextViewText(R.id.tv_snooze_titulo, context.getString(R.string.notif_boletos_lembrar_titulo))
            setTextViewText(R.id.tv_snooze_subtitulo, context.getString(R.string.notif_boletos_lembrar_texto))
            setTextViewText(R.id.btn_snooze_voltar, context.getString(R.string.notif_boletos_voltar))
            setOnClickPendingIntent(R.id.btn_snooze_voltar, boletosVoltarPendingIntent(context))
        }
        mapOf(R.id.btn_snooze_1h to 1, R.id.btn_snooze_2h to 2, R.id.btn_snooze_3h to 3, R.id.btn_snooze_6h to 6, R.id.btn_snooze_12h to 12)
            .forEach { [viewId, horas] ->
                remoteViews.setTextViewText(viewId, context.getString(R.string.notif_boletos_opcao_horas, horas))
                remoteViews.setOnClickPendingIntent(viewId, boletosSnoozePendingIntent(context, horas))
            }
        val notif = NotificationCompat.Builder(context, CH_BOLETOS)
            .setSmallIcon(R.drawable.ic_bill)
            .setContentTitle(context.getString(R.string.notif_boletos_lembrar_titulo))
            .setContentText(context.getString(R.string.notif_boletos_lembrar_texto))
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomBigContentView(remoteViews)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(mainPendingIntent(context, 300, "boletos"))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()
        notifySafely(context, ID_BOLETOS_ABERTO, notif)
    }

    fun snoozeBoletos(context: Context, horas: Int) {
        NotificationManagerCompat.from(context).cancel(ID_BOLETOS_ABERTO)
        val triggerAt = System.currentTimeMillis() + horas * 60L * 60L * 1000L
        reminderPrefs(context).edit { putLong(KEY_REMINDER_TRIGGER_AT, triggerAt) }
        scheduleBoletoReminderAt(context, triggerAt)
        Toast.makeText(context, context.getString(R.string.notif_boletos_lembrete_agendado, horas), Toast.LENGTH_SHORT).show()
    }

    fun rearmBoletoReminderIfNeeded(context: Context) {
        val triggerAt = reminderPrefs(context).getLong(KEY_REMINDER_TRIGGER_AT, 0L)
        if (triggerAt <= 0L) return
        if (triggerAt <= System.currentTimeMillis()) {
            reminderPrefs(context).edit { remove(KEY_REMINDER_TRIGGER_AT) }
            repostBoletoAberto(context)
        } else {
            scheduleBoletoReminderAt(context, triggerAt)
        }
    }

    fun sendHorario(context: Context) {
        if (!hasPermission(context)) return
        val notif = NotificationCompat.Builder(context, CH_HORARIO)
            .setSmallIcon(R.drawable.ic_new_schedule)
            .setContentTitle(context.getString(R.string.notif_horario_titulo))
            .setContentText(context.getString(R.string.notif_horario_texto))
            .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(R.string.notif_horario_big_text)))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(mainPendingIntent(context, 200, "horarios"))
            .setAutoCancel(true)
            .build()
        notifySafely(context, ID_HORARIO, notif)
    }

    /**
     * ★ Notificação de mensagem: título = nome do professor (ou grupo),
     * texto = conteúdo. Toque abre DIRETO na conversa (ver chatPendingIntent).
     */
    fun sendNewMessage(context: Context, conversationId: Long, title: String, preview: String) {
        if (!hasPermission(context) || conversationId <= 0L) return
        val content = preview.trim().ifBlank { context.getString(R.string.chat_new_message) }
        val notification = NotificationCompat.Builder(context, CH_CHAT)
            .setSmallIcon(R.drawable.ic_new_message)
            .setContentTitle(title)
            .setContentText(content)
            .setStyle(NotificationCompat.BigTextStyle().bigText(content))
            .setSound(chatSoundUri(context))
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(chatPendingIntent(context, conversationId))
            .setAutoCancel(true)
            .build()
        notifySafely(context, chatNotificationId(conversationId), notification)
    }

    /** Remove a notificação de uma conversa (ao abrir/ler a thread). */
    fun cancelChatNotification(context: Context, conversationId: Long) {
        if (conversationId <= 0L) return
        runCatching {
            NotificationManagerCompat.from(context).cancel(chatNotificationId(conversationId))
        }
    }

    /**
     * ★ Deep link da conversa.
     * CLEAR_TOP + SINGLE_TOP + NEW_TASK (com launchMode="singleTop" na Main):
     *  - app fechado  → onCreate normal, o link é consumido quando a UI fica pronta;
     *  - app aberto   → a task é trazida à frente, telas acima da Main são fechadas
     *    e a MESMA MainActivity recebe onNewIntent (estado preservado);
     *  - já no chat   → a conversa abre no próprio host, sem recriar nada.
     * Nunca usar CLEAR_TASK aqui: isso destruía a task e jogava o app na Home.
     */
    private fun chatPendingIntent(context: Context, conversationId: Long): PendingIntent =
        PendingIntent.getActivity(
            context,
            chatNotificationId(conversationId),
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra("destination", "chat")
                putExtra("conversation_id", conversationId)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun scheduleBoletoReminderAt(context: Context, triggerAtMillis: Long) {
        AlarmHelper.schedule(context, triggerAtMillis, boletosLembretePendingIntent(context))
    }

    private fun cancelBoletoReminder(context: Context) {
        reminderPrefs(context).edit {
            remove(KEY_REMINDER_TRIGGER_AT)
            remove(KEY_ABERTO_DATAS)
        }
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val pi = PendingIntent.getBroadcast(
            context, REQ_BOLETO_LEMBRETE,
            Intent(context, BoletoReminderReceiver::class.java).setAction(BoletoReminderReceiver.ACTION_REMIND),
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pi != null) { am.cancel(pi); pi.cancel() }
    }

    private fun reminderPrefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_BOLETO_REMINDER, Context.MODE_PRIVATE)

    private fun boletosOpcoesPendingIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context, REQ_BOLETO_OPCOES,
            Intent(context, BoletoReminderReceiver::class.java).setAction(BoletoReminderReceiver.ACTION_SHOW_OPTIONS),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun boletosSnoozePendingIntent(context: Context, horas: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context, REQ_BOLETO_SNOOZE_BASE + horas,
            Intent(context, BoletoReminderReceiver::class.java)
                .setAction(BoletoReminderReceiver.ACTION_SNOOZE)
                .putExtra(BoletoReminderReceiver.EXTRA_HOURS, horas),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun boletosLembretePendingIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context, REQ_BOLETO_LEMBRETE,
            Intent(context, BoletoReminderReceiver::class.java).setAction(BoletoReminderReceiver.ACTION_REMIND),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun boletosVoltarPendingIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context, REQ_BOLETO_VOLTAR,
            Intent(context, BoletoReminderReceiver::class.java).setAction(BoletoReminderReceiver.ACTION_REMIND),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    private fun mainPendingIntent(context: Context, requestCode: Int, destination: String) =
        PendingIntent.getActivity(
            context, requestCode,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra("destination", destination)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun hasPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun notifySafely(context: Context, id: Int, notif: android.app.Notification) {
        try { NotificationManagerCompat.from(context).notify(id, notif) } catch (_: SecurityException) { }
    }
}