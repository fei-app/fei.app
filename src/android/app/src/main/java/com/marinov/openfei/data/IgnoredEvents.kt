package com.marinov.openfei.data

import android.content.Context
import androidx.core.content.edit

/**
 * ★ Eventos/tarefas ignorados pelo usuário.
 * Persistidos como um conjunto de chaves estáveis. Um evento ignorado:
 *  - some da lista geral do calendário (filtros de tipo/Todos);
 *  - some da agenda do sistema (rebuild ignora);
 *  - aparece apenas no filtro "Ignorados".
 *
 * ★ VIRADA DE ANO: clearAll() apaga TODAS as chaves (inclusive órfãs de
 * eventos que o professor apagou), chamado pelo AgendaYearReset.
 */
object IgnoredEvents {

    private const val PREFS = "ignored_events_prefs"
    private const val KEY_SET = "ignored_keys"

    /** Chave estável (mesma usada para UID da agenda). */
    fun key(prova: ProvaCalendario): String = listOf(
        prova.tipoProva,
        prova.disciplina,
        prova.nomeDisciplina,
        prova.dataProva,
        prova.hora,
        prova.sala.orEmpty(),
        prova.coordenador
    ).joinToString("|")

    fun keys(context: Context): Set<String> =
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_SET, emptySet())
            .orEmpty()

    fun isIgnoredKey(context: Context, key: String): Boolean =
        key.isNotEmpty() && keys(context).contains(key)

    fun isIgnored(context: Context, prova: ProvaCalendario): Boolean =
        isIgnoredKey(context, key(prova))

    fun ignoreKey(context: Context, key: String) {
        if (key.isEmpty()) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit { putStringSet(KEY_SET, keys(context) + key) }
    }

    fun unignoreKey(context: Context, key: String) {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        p.edit { putStringSet(KEY_SET, keys(context) - key) }
    }

    fun clearAll(context: Context) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit { remove(KEY_SET) }
    }
}