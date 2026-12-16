package com.marinov.openfei.cache

import android.content.Context
import androidx.core.content.edit
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.marinov.openfei.core.CoreChatConversation
import com.marinov.openfei.core.CoreChatMessagesData
import com.marinov.openfei.core.CoreChatTeacher
import com.marinov.openfei.login.CredentialsStore
import java.io.File

/**
 * Cache persistente do chat (cache-first como as demais telas).
 * Escopado por conta: se o usuário salvo mudar, tudo é invalidado.
 * Todas as funções devem ser chamadas em Dispatchers.IO.
 */
object ChatCache {

    private const val PREFS = "chat_cache_prefs"
    private const val KEY_OWNER = "owner"
    private const val KEY_USER_ID = "user_id"
    private const val KEY_CONVERSATIONS = "conversations"
    private const val KEY_TEACHERS = "teachers"
    private const val MSG_PREFIX = "chat_msgs_"
    private const val SYNC_PREFS = "moodle_chat_sync"

    private val gson = Gson()

    data class CachedChats(val userId: Long, val conversations: List<CoreChatConversation>)

    private fun prefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun owner(ctx: Context): String {
        val user = runCatching { CredentialsStore.user(ctx) }.getOrDefault("")
        return if (user.isBlank()) "" else Integer.toHexString(user.trim().lowercase().hashCode())
    }

    private fun ensureOwner(ctx: Context) {
        val p = prefs(ctx)
        if (p.getString(KEY_OWNER, null) != owner(ctx)) clear(ctx)
    }

    fun saveChats(ctx: Context, userId: Long, conversations: List<CoreChatConversation>) {
        ensureOwner(ctx)
        prefs(ctx).edit {
            putString(KEY_OWNER, owner(ctx))
            putLong(KEY_USER_ID, userId)
            putString(KEY_CONVERSATIONS, gson.toJson(conversations))
        }
    }

    fun loadChats(ctx: Context): CachedChats? {
        ensureOwner(ctx)
        val p = prefs(ctx)
        val json = p.getString(KEY_CONVERSATIONS, null) ?: return null
        return try {
            val type = object : TypeToken<List<CoreChatConversation>>() {}.type
            val list: List<CoreChatConversation> = gson.fromJson(json, type) ?: return null
            CachedChats(p.getLong(KEY_USER_ID, 0L), list)
        } catch (_: Exception) { null }
    }

    fun saveMessages(ctx: Context, conversationId: Long, data: CoreChatMessagesData) {
        if (conversationId <= 0L) return
        ensureOwner(ctx)
        runCatching {
            File(ctx.applicationContext.filesDir, "$MSG_PREFIX$conversationId.json")
                .writeText(gson.toJson(data))
        }
    }

    fun loadMessages(ctx: Context, conversationId: Long): CoreChatMessagesData? {
        ensureOwner(ctx)
        val f = File(ctx.applicationContext.filesDir, "$MSG_PREFIX$conversationId.json")
        if (!f.exists()) return null
        return try {
            gson.fromJson(f.readText(), CoreChatMessagesData::class.java)
        } catch (_: Exception) { null }
    }

    fun saveTeachers(ctx: Context, teachers: List<CoreChatTeacher>) {
        ensureOwner(ctx)
        prefs(ctx).edit {
            putString(KEY_OWNER, owner(ctx))
            putString(KEY_TEACHERS, gson.toJson(teachers))
        }
    }

    fun loadTeachers(ctx: Context): List<CoreChatTeacher>? {
        ensureOwner(ctx)
        val json = prefs(ctx).getString(KEY_TEACHERS, null) ?: return null
        return try {
            val type = object : TypeToken<List<CoreChatTeacher>>() {}.type
            gson.fromJson(json, type)
        } catch (_: Exception) { null }
    }

    /** Usado no "Limpar dados"/logout e na troca de conta. */
    fun clear(ctx: Context) {
        val app = ctx.applicationContext
        prefs(app).edit { clear() }
        runCatching {
            app.filesDir.listFiles()?.filter { it.name.startsWith(MSG_PREFIX) }?.forEach { it.delete() }
        }
        runCatching { app.getSharedPreferences(SYNC_PREFS, Context.MODE_PRIVATE).edit { clear() } }
    }
}