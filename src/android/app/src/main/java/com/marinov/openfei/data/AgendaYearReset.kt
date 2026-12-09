package com.marinov.openfei.data

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.marinov.openfei.background.CalendarSyncManager
import com.marinov.openfei.cache.CacheHelper
import com.marinov.openfei.cache.SyncBaseline
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Calendar

/**
 * ★ RESET ANUAL DA AGENDA.
 *
 * Detecta a virada de ano (comparando o ano corrente com o último ano
 * persistido) e, UMA única vez por virada:
 *   1. limpa o cache da agenda (provas FEI + eventos Moodle);
 *   2. limpa TODAS as flags de eventos ignorados (incluindo chaves órfãs);
 *   3. reseta os baselines de provas/Moodle (próximo sync semeia em silêncio);
 *   4. remove os eventos do app na agenda do sistema.
 *
 * Notas, aulas, boletos e perfil NÃO são tocados.
 *
 * Pontos de chamada:
 *   - MyApplication.onCreate (async, fire-and-forget);
 *   - PeriodicSyncWorker.doWork (antes de qualquer sync);
 *   - CalendarioProvas.carregarDados (antes de ler o cache);
 *   - CalendarSyncManager.syncIfNeeded / syncCached.
 *
 * O guard em memória (checkedYear) torna as chamadas repetidas gratuitas;
 * se o ano virar com o processo vivo, a próxima chamada detecta de novo.
 */
object AgendaYearReset {

    private const val TAG = "AgendaYearReset"
    private const val PREFS = "agenda_year_prefs"
    private const val KEY_YEAR = "last_agenda_year"

    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var checkedYear = 0

    fun currentYear(): Int = Calendar.getInstance().get(Calendar.YEAR)

    /** Versão fire-and-forget para Application/Workers. */
    fun checkAndResetAsync(context: Context) {
        val app = context.applicationContext
        if (checkedYear == currentYear()) return
        scope.launch {
            runCatching { checkAndReset(app) }
                .onFailure { Log.e(TAG, "Falha no reset anual da agenda", it) }
        }
    }

    /**
     * Devolve true se um reset foi executado nesta chamada.
     * Seguro para chamar de qualquer coroutine (serializado por Mutex).
     */
    suspend fun checkAndReset(context: Context): Boolean {
        val app = context.applicationContext
        val now = currentYear()
        if (checkedYear == now) return false

        return mutex.withLock {
            withContext(Dispatchers.IO) {
                val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val last = prefs.getInt(KEY_YEAR, 0)

                if (last == now) {
                    checkedYear = now
                    return@withContext false
                }

                // last == 0 → primeira instalação: só registra o ano, nada a resetar.
                if (last != 0) {
                    Log.i(TAG, "Virada de ano detectada ($last → $now): resetando agenda")

                    // 1) Cache da agenda (somente provas FEI + eventos Moodle).
                    CacheHelper.init(app)
                    CacheHelper.clearAgendaCache()

                    // 2) Flags de ignorados (inclui chaves órfãs de eventos apagados).
                    IgnoredEvents.clearAll(app)

                    // 3) Baselines: próximo sync semeia em silêncio, sem notificação falsa.
                    SyncBaseline.reset(app, SyncBaseline.PROVAS_FEI)
                    SyncBaseline.reset(app, SyncBaseline.EVENTOS_MOODLE)

                    // 4) Agenda do sistema (removeAll só exige permissão de calendário;
                    //    se estiver revogada, o próximo rebuild também apaga tudo antes
                    //    de reinserir, então não sobram eventos velhos).
                    runCatching { CalendarSyncManager.removeAll(app) }
                        .onFailure { Log.e(TAG, "Falha ao remover agenda do sistema", it) }

                    Log.i(TAG, "Reset anual concluído: cache, ignorados, baselines e agenda do sistema")
                }

                prefs.edit { putInt(KEY_YEAR, now) }
                checkedYear = now
                last != 0
            }
        }
    }
}