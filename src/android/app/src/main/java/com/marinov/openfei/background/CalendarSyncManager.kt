package com.marinov.openfei.background

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentProviderOperation
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.marinov.openfei.cache.CacheHelper
import com.marinov.openfei.data.AgendaYearReset
import com.marinov.openfei.data.CalendarioRepository
import com.marinov.openfei.data.IgnoredEvents
import com.marinov.openfei.data.ProvaCalendario
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone
import java.util.UUID

@SuppressLint("MissingPermission")
object CalendarSyncManager {

    private const val TAG = "CalendarSyncManager"
    private const val PREFS_NAME = "CalendarSyncPrefs"
    private const val KEY_ENABLED = "exibir_eventos_agenda_sistema"
    private const val ACCOUNT_NAME = "com.marinov.openfei.calendar"
    private const val ACCOUNT_TYPE = CalendarContract.ACCOUNT_TYPE_LOCAL
    private const val CALENDAR_NAME = "OpenFEI - Provas e Tarefas"
    private const val EVENT_URI_PREFIX = "openfei://event/"
    private const val CALENDAR_COLOR = 0xFF3F51B5.toInt()
    private val REMINDER_MINUTES = listOf(360, 1440, 2880, 4320)

    /**
     * ★ Scope de aplicação: sobrevive à Activity. Garante que o download e o
     * rebuild da agenda continuem mesmo se o usuário sair da Settings/Calendar.
     */
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Fire-and-forget em background (não depende de lifecycle de UI). */
    fun requestSync(context: Context, fetchOnline: Boolean = false, force: Boolean = false) {
        val app = context.applicationContext
        backgroundScope.launch {
            runCatching { syncIfNeeded(app, fetchOnline, force) }
                .onFailure { Log.e(TAG, "requestSync falhou", it) }
        }
    }

    private data class CalendarEventItem(
        val uid: String,
        val prova: ProvaCalendario,
        val start: ZonedDateTime,
        val end: ZonedDateTime,
        val title: String,
        val description: String,
        val location: String
    )

    private data class ExistingEvent(val id: Long, val uid: String?)

    private data class FetchResult(
        val eventos: List<ProvaCalendario>,
        val allowDeleteMissing: Boolean
    )

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit { putBoolean(KEY_ENABLED, enabled) }
        Log.d(TAG, "Agenda do sistema enabled=$enabled")
    }

    fun hasCalendarPermission(context: Context): Boolean {
        val read = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED
        val write = ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED
        return read && write
    }

    suspend fun syncIfNeeded(context: Context, fetchOnline: Boolean = false, force: Boolean = false) {
        // ★ VIRADA DE ANO: garante reset antes de qualquer rebuild.
        runCatching { AgendaYearReset.checkAndReset(context) }

        if (!isEnabled(context) || !hasCalendarPermission(context)) {
            Log.d(TAG, "syncIfNeeded abortado (disabled ou sem permissão)")
            return
        }
        withContext(Dispatchers.IO) {
            try {
                CacheHelper.init(context)
                CalendarioRepository.init(context)
                val result = if (fetchOnline) fetchOnlineWithFallback()
                else FetchResult(getCachedEvents(), false)
                rebuildCalendar(context, result.eventos)
            } catch (e: Exception) {
                Log.e(TAG, "Erro ao sincronizar agenda", e)
            }
        }
    }

    suspend fun syncCached(context: Context, force: Boolean = false, allowDeleteMissing: Boolean = false) {
        // ★ VIRADA DE ANO: garante reset antes de qualquer rebuild.
        runCatching { AgendaYearReset.checkAndReset(context) }

        if (!isEnabled(context) || !hasCalendarPermission(context)) return
        withContext(Dispatchers.IO) {
            try {
                CacheHelper.init(context)
                rebuildCalendar(context, getCachedEvents())
            } catch (e: Exception) {
                Log.e(TAG, "Erro ao sincronizar agenda do cache", e)
            }
        }
    }

    suspend fun removeAll(context: Context) {
        withContext(Dispatchers.IO) {
            try {
                if (!hasCalendarPermission(context)) return@withContext
                deleteAllAppEvents(context)
                deleteAppCalendarRows(context)
                Log.d(TAG, "Agenda OpenFEI removida")
            } catch (e: Exception) {
                Log.e(TAG, "Erro ao remover agenda", e)
            }
        }
    }

    private fun getCachedEvents(): List<ProvaCalendario> =
        CacheHelper.getCachedProvasFEI() + CacheHelper.getCachedEventosMoodle()

    private suspend fun fetchOnlineWithFallback(): FetchResult {
        val fei = CalendarioRepository.obterProvasFEIOnlineOrNull()
        val moodle = CalendarioRepository.obterEventosMoodleOnlineOrNull()
        val provas = fei ?: CacheHelper.getCachedProvasFEI()
        val eventos = moodle ?: CacheHelper.getCachedEventosMoodle()
        return FetchResult(provas + eventos, fei != null && moodle != null)
    }

    /**
     * ★ REBUILD: apaga o calendário antigo do app (resolve duplicatas deixadas
     * por desinstalação) e cria um novo, inserindo apenas os NÃO ignorados.
     * Proteção BUG 80: se não há nenhum evento válido, não toca na agenda.
     */
    private fun rebuildCalendar(context: Context, eventos: List<ProvaCalendario>) {
        if (eventos.isEmpty()) {
            Log.w(TAG, "rebuild ignorado: 0 eventos válidos (proteção de dados nulos)")
            return
        }

        val visiveis = eventos.filterNot { IgnoredEvents.isIgnored(context, it) }

        deleteAllAppEvents(context)
        deleteAppCalendarRows(context)

        val calendarId = createCalendar(context, asSyncAdapter = true)
            ?: createCalendar(context, asSyncAdapter = false)
        if (calendarId == null) {
            Log.e(TAG, "rebuild abortado: não foi possível criar calendário")
            return
        }

        val currentYear = ZonedDateTime.now(ZoneId.systemDefault()).year
        val items = buildEventItems(visiveis, currentYear)

        val ops = ArrayList<ContentProviderOperation>()
        for (item in items) {
            val index = ops.size
            ops.add(
                ContentProviderOperation.newInsert(CalendarContract.Events.CONTENT_URI)
                    .withValues(buildEventValues(context, calendarId, item)).build()
            )
            addReminderOps(ops, eventId = null, eventIndex = index)
        }

        try {
            if (ops.isNotEmpty()) {
                ops.chunked(200).forEach { chunk ->
                    context.contentResolver.applyBatch(CalendarContract.AUTHORITY, ArrayList(chunk))
                }
            }
            Log.d(TAG, "rebuild concluído | inseridos=${items.size} | ignorados=${eventos.size - visiveis.size}")
        } catch (e: Exception) {
            Log.e(TAG, "Erro ao aplicar rebuild", e)
        }
    }

    private fun buildEventItems(eventos: List<ProvaCalendario>, currentYear: Int): List<CalendarEventItem> {
        data class Parsed(val prova: ProvaCalendario, val start: ZonedDateTime, val end: ZonedDateTime)
        val parsed = mutableListOf<Parsed>()
        for (prova in eventos) {
            val start = parseStart(prova, currentYear) ?: continue
            val end = parseEnd(prova, start)
            if (!end.isAfter(start)) continue
            parsed.add(Parsed(prova, start, end))
        }

        val sorted = parsed.sortedWith(compareBy({ IgnoredEvents.key(it.prova) }, { it.start.toEpochSecond() }, { it.prova.nomeDisciplina }))
        val occurrence = HashMap<String, Int>()
        val result = mutableListOf<CalendarEventItem>()
        for (p in sorted) {
            val k = IgnoredEvents.key(p.prova)
            val occ = occurrence[k] ?: 0
            occurrence[k] = occ + 1
            val uid = UUID.nameUUIDFromBytes("$k#$occ".toByteArray()).toString()
            result.add(
                CalendarEventItem(
                    uid, p.prova, p.start, p.end,
                    buildTitle(p.prova), buildDescription(p.prova), p.prova.sala.orEmpty()
                )
            )
        }
        return result
    }

    private fun parseStart(prova: ProvaCalendario, currentYear: Int): ZonedDateTime? {
        val parts = prova.dataProva.trim().split("/")
        if (parts.size < 2) return null
        val day = parts[0].toIntOrNull() ?: return null
        val month = parts[1].toIntOrNull() ?: return null
        val year = if (parts.size >= 3) {
            val y = parts[2].toIntOrNull() ?: return null
            if (y != currentYear) return null else y
        } else currentYear

        val m = Regex("(\\d{2}):(\\d{2})").find(prova.hora)
        val hour = m?.groupValues?.getOrNull(1)?.toIntOrNull() ?: 0
        val minute = m?.groupValues?.getOrNull(2)?.toIntOrNull() ?: 0

        return try {
            ZonedDateTime.of(LocalDateTime.of(year, month, day, hour, minute, 0), ZoneId.systemDefault())
        } catch (_: Exception) { null }
    }

    private fun parseEnd(prova: ProvaCalendario, start: ZonedDateTime): ZonedDateTime {
        return try {
            val times = Regex("(\\d{2}:\\d{2})").findAll(prova.hora).map { it.value }.toList()
            if (times.size >= 2) {
                val ep = times[1].split(":")
                val eh = ep[0].toIntOrNull() ?: return start.plusHours(1)
                val em = ep[1].toIntOrNull() ?: return start.plusHours(1)
                var end = start.withHour(eh).withMinute(em).withSecond(0).withNano(0)
                if (!end.isAfter(start)) end = end.plusDays(1)
                end
            } else start.plusHours(1)
        } catch (_: Exception) { start.plusHours(1) }
    }

    private fun buildTitle(prova: ProvaCalendario): String =
        if (prova.tipoProva == "Moodle") prova.nomeDisciplina
        else "${prova.disciplina} - ${prova.nomeDisciplina} (${prova.tipoProva})"

    private fun buildDescription(prova: ProvaCalendario): String = buildString {
        append("Tipo: ").append(prova.tipoProva)
        if (prova.coordenador.isNotBlank()) append("\nCoordenador: ").append(prova.coordenador)
        if (prova.tipoProva != "Moodle" && prova.disciplina.isNotBlank())
            append("\nCódigo: ").append(prova.disciplina)
    }

    private fun buildEventValues(context: Context, calendarId: Long, item: CalendarEventItem): ContentValues =
        ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calendarId)
            put(CalendarContract.Events.UID_2445, item.uid)
            put(CalendarContract.Events.CUSTOM_APP_URI, "$EVENT_URI_PREFIX${item.uid}")
            put(CalendarContract.Events.CUSTOM_APP_PACKAGE, context.packageName)
            put(CalendarContract.Events.TITLE, item.title)
            put(CalendarContract.Events.DESCRIPTION, item.description)
            put(CalendarContract.Events.EVENT_LOCATION, item.location)
            put(CalendarContract.Events.DTSTART, item.start.toInstant().toEpochMilli())
            put(CalendarContract.Events.DTEND, item.end.toInstant().toEpochMilli())
            put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
            put(CalendarContract.Events.ALL_DAY, 0)
            put(CalendarContract.Events.HAS_ALARM, 1)
            put(CalendarContract.Events.AVAILABILITY, CalendarContract.Events.AVAILABILITY_BUSY)
            put(CalendarContract.Events.STATUS, CalendarContract.Events.STATUS_CONFIRMED)
        }

    private fun addReminderOps(ops: ArrayList<ContentProviderOperation>, eventId: Long?, eventIndex: Int?) {
        REMINDER_MINUTES.forEach { minutes ->
            val b = ContentProviderOperation.newInsert(CalendarContract.Reminders.CONTENT_URI)
            if (eventId != null) b.withValue(CalendarContract.Reminders.EVENT_ID, eventId)
            else if (eventIndex != null) b.withValueBackReference(CalendarContract.Reminders.EVENT_ID, eventIndex)
            b.withValue(CalendarContract.Reminders.MINUTES, minutes)
            b.withValue(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
            ops.add(b.build())
        }
    }

    private fun getCalendarIds(context: Context): List<Long> {
        return try {
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(CalendarContract.Calendars._ID),
                "${CalendarContract.Calendars.ACCOUNT_NAME}=? AND ${CalendarContract.Calendars.ACCOUNT_TYPE}=?",
                arrayOf(ACCOUNT_NAME, ACCOUNT_TYPE), null
            )?.use { c ->
                val list = mutableListOf<Long>()
                while (c.moveToNext()) list.add(c.getLong(0))
                list
            } ?: emptyList()
        } catch (_: Exception) { emptyList() }
    }

    private fun createCalendar(context: Context, asSyncAdapter: Boolean): Long? {
        return try {
            val values = ContentValues().apply {
                put(CalendarContract.Calendars.ACCOUNT_NAME, ACCOUNT_NAME)
                put(CalendarContract.Calendars.ACCOUNT_TYPE, ACCOUNT_TYPE)
                put(CalendarContract.Calendars.NAME, CALENDAR_NAME)
                put(CalendarContract.Calendars.CALENDAR_DISPLAY_NAME, CALENDAR_NAME)
                put(CalendarContract.Calendars.CALENDAR_COLOR, CALENDAR_COLOR)
                put(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL, CalendarContract.Calendars.CAL_ACCESS_OWNER)
                put(CalendarContract.Calendars.OWNER_ACCOUNT, ACCOUNT_NAME)
                put(CalendarContract.Calendars.VISIBLE, 1)
                put(CalendarContract.Calendars.SYNC_EVENTS, 1)
                put(CalendarContract.Calendars.CALENDAR_TIME_ZONE, TimeZone.getDefault().id)
            }
            val uri = if (asSyncAdapter) {
                CalendarContract.Calendars.CONTENT_URI.buildUpon()
                    .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
                    .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER + "", "true")
                    .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, ACCOUNT_NAME)
                    .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, ACCOUNT_TYPE)
                    .build()
            } else CalendarContract.Calendars.CONTENT_URI
            context.contentResolver.insert(uri, values)?.lastPathSegment?.toLongOrNull()
        } catch (e: Exception) {
            Log.e(TAG, "Erro ao criar calendário asSyncAdapter=$asSyncAdapter", e)
            null
        }
    }

    /** Apaga as LINHAS de calendário do app (após remover eventos). */
    private fun deleteAppCalendarRows(context: Context) {
        try {
            val uri = CalendarContract.Calendars.CONTENT_URI.buildUpon()
                .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
                .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_NAME, ACCOUNT_NAME)
                .appendQueryParameter(CalendarContract.Calendars.ACCOUNT_TYPE, ACCOUNT_TYPE)
                .build()
            val n = context.contentResolver.delete(
                uri,
                "${CalendarContract.Calendars.ACCOUNT_NAME}=? AND ${CalendarContract.Calendars.ACCOUNT_TYPE}=?",
                arrayOf(ACCOUNT_NAME, ACCOUNT_TYPE)
            )
            Log.d(TAG, "deleteAppCalendarRows=$n")
        } catch (e: Exception) {
            Log.e(TAG, "Erro ao apagar linhas de calendário", e)
        }
    }

    private fun deleteAllAppEvents(context: Context) {
        try {
            for (calendarId in getCalendarIds(context)) {
                val eventIds = queryEventIds(context, calendarId)
                for (id in eventIds) {
                    context.contentResolver.delete(
                        CalendarContract.Reminders.CONTENT_URI,
                        "${CalendarContract.Reminders.EVENT_ID}=?", arrayOf(id.toString())
                    )
                }
                context.contentResolver.delete(
                    CalendarContract.Events.CONTENT_URI,
                    "${CalendarContract.Events.CALENDAR_ID}=?", arrayOf(calendarId.toString())
                )
            }
            context.contentResolver.delete(
                CalendarContract.Events.CONTENT_URI,
                "${CalendarContract.Events.CUSTOM_APP_PACKAGE}=?", arrayOf(context.packageName)
            )
        } catch (e: Exception) {
            Log.e(TAG, "Erro ao apagar eventos do app", e)
        }
    }

    private fun queryEventIds(context: Context, calendarId: Long): List<Long> {
        return try {
            context.contentResolver.query(
                CalendarContract.Events.CONTENT_URI,
                arrayOf(CalendarContract.Events._ID),
                "${CalendarContract.Events.CALENDAR_ID}=?", arrayOf(calendarId.toString()), null
            )?.use { c ->
                val list = mutableListOf<Long>()
                while (c.moveToNext()) list.add(c.getLong(0))
                list
            } ?: emptyList()
        } catch (_: Exception) { emptyList() }
    }
}