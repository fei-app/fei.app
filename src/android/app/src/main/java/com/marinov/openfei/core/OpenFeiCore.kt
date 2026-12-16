package com.marinov.openfei.core

import android.util.Log
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.marinov.openfei.login.SessionGuardBridge
import org.json.JSONObject

object OpenFeiCore {

    private const val TAG = "OpenFeiCore"

    val isLibraryAvailable: Boolean by lazy {
        try {
            System.loadLibrary("openfei_core_jni"); true
        } catch (t: Throwable) {
            Log.e(TAG, "Falha ao carregar openfei_core_jni", t); false
        }
    }

    private val gson = Gson()

    private external fun nativeIsOnline(): String
    private external fun nativeLogin(user: String, pass: String): String
    private external fun nativeMoodleLogin(user: String, pass: String): String
    private external fun nativeFetchDisciplinas(): String
    private external fun nativeFetchNotas(): String
    private external fun nativeFetchMedias(): String
    private external fun nativeFetchAulas(): String
    private external fun nativeFetchPerfil(): String
    private external fun nativeFetchProvasFei(): String
    private external fun nativeFetchBoletos(): String
    private external fun nativeDownloadBoleto(tituloId: String, vencimento: String, outDir: String): String
    private external fun nativeFetchEventosMoodle(user: String, pass: String): String
    private external fun nativeFetchChats(user: String, pass: String): String
    private external fun nativeFetchChatMessages(user: String, pass: String, conversationId: String): String
    private external fun nativeFetchChatTeachers(user: String, pass: String): String
    private external fun nativeOpenChatWithUser(user: String, pass: String, recipientId: String): String
    private external fun nativeSendChatMessage(
        user: String, pass: String, conversationId: String, recipientId: String, message: String
    ): String
    private external fun nativeMarkChatRead(user: String, pass: String, conversationId: String): String
    private external fun nativeDeleteChatMessage(
        user: String, pass: String, messageId: String, deleteForAll: String
    ): String
    private external fun nativeDeleteChatConversation(user: String, pass: String, conversationId: String): String
    private external fun nativeDownloadAnexoMoodle(
        user: String, pass: String, url: String, nome: String, outDir: String
    ): String
    private external fun nativeClearSession()
    private external fun nativeClearMoodleSession()

    private inline fun <T> guarded(noinline block: () -> CoreResult<T>): CoreResult<T> {
        if (!isLibraryAvailable) {
            return CoreResult.Error("Biblioteca nativa indisponível", "LIB_UNAVAILABLE")
        }
        return try {
            when (val first = block()) {
                is CoreResult.Error ->
                    if (first.code == "SESSION_EXPIRED") renewAndRetry(block, first) else first
                else -> first
            }
        } catch (t: Throwable) {
            Log.e(TAG, "Falha na chamada nativa", t)
            CoreResult.Error(t.message ?: "Erro nativo", "NATIVE")
        }
    }

    @PublishedApi
    internal fun <T> renewAndRetry(block: () -> CoreResult<T>, original: CoreResult.Error): CoreResult<T> {
        if (SessionGuardBridge.isRenewing()) return original
        Log.w(TAG, "SESSION_EXPIRED detectado — renovando sessão e repetindo a chamada")
        if (!SessionGuardBridge.renewBlocking()) return original
        return try { block() } catch (t: Throwable) {
            Log.e(TAG, "Falha na repetição da chamada nativa", t); original
        }
    }

    private inline fun <reified T> parseObject(json: String): CoreResult<T> {
        return try {
            val obj = JSONObject(json)
            if (!obj.optBoolean("ok", false)) {
                return CoreResult.Error(
                    obj.optString("error", "Erro desconhecido"),
                    obj.optString("errorCode", "UNKNOWN")
                )
            }
            val data = obj.opt("data") ?: return CoreResult.Error("Dados ausentes", "PARSE")
            val type = object : TypeToken<T>() {}.type
            CoreResult.Success(gson.fromJson<T>(data.toString(), type))
        } catch (e: Exception) {
            CoreResult.Error(e.message ?: "Erro ao parsear JSON", "PARSE")
        }
    }

    private inline fun <reified T> parseList(json: String): CoreResult<List<T>> {
        return try {
            val obj = JSONObject(json)
            if (!obj.optBoolean("ok", false)) {
                return CoreResult.Error(
                    obj.optString("error", "Erro desconhecido"),
                    obj.optString("errorCode", "UNKNOWN")
                )
            }
            val data = obj.optJSONArray("data") ?: return CoreResult.Error("Dados ausentes", "PARSE")
            val type = object : TypeToken<List<T>>() {}.type
            CoreResult.Success(gson.fromJson(data.toString(), type))
        } catch (e: Exception) {
            CoreResult.Error(e.message ?: "Erro ao parsear lista", "PARSE")
        }
    }

    fun isOnline(): CoreResult<Boolean> = guarded { parseObject(nativeIsOnline()) }

    fun login(user: String, pass: String): CoreResult<CoreLoginData> =
        guarded { parseObject(nativeLogin(user, pass)) }

    fun moodleLogin(user: String, pass: String): CoreResult<CoreMoodleTokenData> =
        guarded { parseObject(nativeMoodleLogin(user, pass)) }

    fun fetchDisciplinas(): CoreResult<List<CoreDisciplina>> = guarded { parseList(nativeFetchDisciplinas()) }
    fun fetchNotas(): CoreResult<List<CoreNota>> = guarded { parseList(nativeFetchNotas()) }
    fun fetchMedias(): CoreResult<Map<String, String>> = guarded { parseObject(nativeFetchMedias()) }
    fun fetchAulas(): CoreResult<List<CoreAula>> = guarded { parseList(nativeFetchAulas()) }
    fun fetchPerfil(): CoreResult<CorePerfil> = guarded { parseObject(nativeFetchPerfil()) }
    fun fetchProvasFei(): CoreResult<List<CoreProvaCalendario>> = guarded { parseList(nativeFetchProvasFei()) }
    fun fetchBoletos(): CoreResult<List<CoreBoleto>> = guarded { parseList(nativeFetchBoletos()) }

    fun downloadBoleto(tituloId: String, vencimento: String, outDir: String): CoreResult<CoreDownloadBoletoResult> =
        guarded { parseObject(nativeDownloadBoleto(tituloId, vencimento, outDir)) }

    fun fetchEventosMoodle(user: String, pass: String): CoreResult<List<CoreProvaCalendario>> =
        guarded { parseList(nativeFetchEventosMoodle(user, pass)) }

    fun fetchChats(user: String, pass: String): CoreResult<CoreChatData> =
        guarded { parseObject(nativeFetchChats(user, pass)) }

    fun fetchChatMessages(user: String, pass: String, conversationId: Long): CoreResult<CoreChatMessagesData> =
        guarded { parseObject(nativeFetchChatMessages(user, pass, conversationId.toString())) }

    fun fetchChatTeachers(user: String, pass: String): CoreResult<List<CoreChatTeacher>> =
        guarded { parseList(nativeFetchChatTeachers(user, pass)) }

    fun openChatWithUser(user: String, pass: String, recipientId: Long): CoreResult<CoreChatOpenData> =
        guarded { parseObject(nativeOpenChatWithUser(user, pass, recipientId.toString())) }

    fun sendChatMessage(
        user: String, pass: String, conversationId: Long, recipientId: Long, message: String
    ): CoreResult<CoreChatSendResult> = guarded {
        parseObject(nativeSendChatMessage(user, pass, conversationId.toString(), recipientId.toString(), message))
    }

    fun markChatRead(user: String, pass: String, conversationId: Long): CoreResult<Boolean> =
        guarded { parseObject(nativeMarkChatRead(user, pass, conversationId.toString())) }

    fun deleteChatMessage(
        user: String, pass: String, messageId: Long, deleteForAll: Boolean
    ): CoreResult<Boolean> = guarded {
        parseObject(nativeDeleteChatMessage(user, pass, messageId.toString(), if (deleteForAll) "1" else "0"))
    }

    fun deleteChatConversation(user: String, pass: String, conversationId: Long): CoreResult<Boolean> =
        guarded { parseObject(nativeDeleteChatConversation(user, pass, conversationId.toString())) }

    fun downloadAnexoMoodle(
        user: String, pass: String, url: String, nome: String, outDir: String
    ): CoreResult<CoreDownloadAnexoResult> =
        guarded { parseObject(nativeDownloadAnexoMoodle(user, pass, url, nome, outDir)) }

    fun clearSession() {
        if (!isLibraryAvailable) return
        runCatching { nativeClearSession() }
    }

    fun clearMoodleSession() {
        if (!isLibraryAvailable) return
        runCatching { nativeClearMoodleSession() }
    }
}