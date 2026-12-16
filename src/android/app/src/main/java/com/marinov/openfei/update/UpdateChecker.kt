package com.marinov.openfei.update

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.marinov.openfei.BuildConfig
import com.marinov.openfei.util.UserAgentConfig
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.stream.Collectors

/**
 * ★ MIGRAÇÃO GITHUB: verificação de novas versões via API de Releases do GitHub.
 *
 * Repositório: https://github.com/fei-app/fei.app
 * Endpoint:    GET https://api.github.com/repos/fei-app/fei.app/releases
 *
 * Diferenças em relação ao GitLab (infra antiga):
 *  - GitLab: APK ficava em "assets" → "links" ("url"/"name");
 *    GitHub: "assets" é um array direto ("browser_download_url"/"name").
 *  - Notas da release: "description" (GitLab) → "body" (GitHub).
 *  - GitHub ordena por data de criação, NÃO por versão, e pode incluir
 *    prereleases → filtramos draft/prerelease e escolhemos a MAIOR tag
 *    com isVersionGreater() (compatível com tags como "11.20261208").
 *  - A API do GitHub exige User-Agent; sem token o limite é de
 *    60 requisições/hora por IP — muito acima da cadência do app.
 *
 * A API pública (checkForUpdate / isVersionGreater / UpdateListener) não
 * mudou — MainActivity e SettingsActivity funcionam sem alterações.
 */
object UpdateChecker {

    private const val TAG = "UpdateChecker"
    private const val PREFS_NAME = "UpdatePrefs"
    private const val KEY_LAST_VERSION = "last_version"
    private const val API_RELEASES_URL =
        "https://api.github.com/repos/fei-app/android-releases/releases?per_page=30"

    interface UpdateListener {
        fun onUpdateAvailable(url: String, version: String, releaseNotes: String)
        fun onUpToDate()
        fun onError(message: String)
    }

    fun checkForUpdate(context: Context, isManualCheck: Boolean, listener: UpdateListener) {
        Thread {
            var conn: HttpURLConnection? = null
            runCatching {
                val url = URL(API_RELEASES_URL)
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    setRequestProperty("Accept", "application/vnd.github+json")
                    setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
                    // ★ UA centralizado (UserAgentConfig) — obrigatório na API do GitHub.
                    setRequestProperty("User-Agent", UserAgentConfig.USER_AGENT)
                    connectTimeout = 10000
                    // ★ BUG 59: readTimeout evita thread pendurada para sempre.
                    readTimeout = 10000
                }

                when (conn.responseCode) {
                    HttpURLConnection.HTTP_OK -> {
                        val json = readResponseStream(conn)
                        val releases = JSONArray(json)

                        val latestRelease = pickLatestStableRelease(releases)
                        if (latestRelease == null) {
                            listener.onError("Nenhuma release encontrada no repositório.")
                            return@runCatching
                        }

                        val latestVersion = latestRelease.optString("tag_name", "")
                        // ★ GitHub: notas vêm em "body" (Markdown, com \r\n).
                        val releaseNotes = latestRelease
                            .optString("body", "")
                            .replace("\r\n", "\n")
                            .takeIf { it.isNotBlank() && it != "null" }
                            ?: "Sem notas de lançamento."

                        val currentVersion = BuildConfig.VERSION_NAME
                        val prefs =
                            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                        val lastNotifiedVersion = prefs.getString(KEY_LAST_VERSION, "") ?: ""

                        if (isVersionGreater(latestVersion, currentVersion)) {
                            if (isManualCheck || latestVersion != lastNotifiedVersion) {
                                val apkUrl = findApkAssetUrl(latestRelease)
                                if (apkUrl.isNullOrEmpty()) {
                                    listener.onError(
                                        "Arquivo APK não foi encontrado nos assets da release da versão $latestVersion."
                                    )
                                    return@runCatching
                                }
                                if (!isManualCheck) {
                                    prefs.edit { putString(KEY_LAST_VERSION, latestVersion) }
                                }
                                listener.onUpdateAvailable(apkUrl, latestVersion, releaseNotes)
                            } else {
                                listener.onUpToDate()
                            }
                        } else {
                            listener.onUpToDate()
                        }
                    }
                    // Repositório sem releases (ou privado/inexistente) → mesma UX de antes.
                    HttpURLConnection.HTTP_NOT_FOUND ->
                        listener.onError("Nenhuma release encontrada no repositório.")
                    // ★ GitHub: rate limit sem token (60 req/h por IP) / secondary limit.
                    403, 429 ->
                        listener.onError(
                            "Limite de requisições da API do GitHub atingido. Tente novamente mais tarde."
                        )
                    else -> listener.onError("HTTP error: ${conn.responseCode}")
                }
            }.onFailure { e ->
                Log.e(TAG, "Erro na verificação", e)
                listener.onError(e.message ?: "Erro desconhecido")
            }
            // ★ BUG 59: libera socket sempre.
            runCatching { conn?.disconnect() }
        }.start()
    }

    /**
     * ★ GitHub devolve as releases ordenadas por data de criação (não por
     * versão) e pode incluir prereleases. Filtramos draft/prerelease e
     * escolhemos a MAIOR tag pela mesma comparação numérica já usada no app.
     */
    private fun pickLatestStableRelease(releases: JSONArray): JSONObject? {
        var best: JSONObject? = null
        var bestVersion = ""
        for (i in 0 until releases.length()) {
            val release = releases.optJSONObject(i) ?: continue
            if (release.optBoolean("draft", false)) continue
            if (release.optBoolean("prerelease", false)) continue
            val tag = release.optString("tag_name", "")
            if (tag.isBlank() || tag == "null") continue
            if (best == null || isVersionGreater(tag, bestVersion)) {
                best = release
                bestVersion = tag
            }
        }
        return best
    }

    /**
     * ★ GitHub: "assets" é um array DIRETO (no GitLab era assets.links).
     * O APK é o asset cujo nome/URL termina em ".apk"; o link de download é
     * "browser_download_url" (repositório público — não exige token).
     */
    private fun findApkAssetUrl(release: JSONObject): String? {
        val assets = release.optJSONArray("assets") ?: return null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            // Só considera assets já fully uploaded (evita link quebrado).
            if (asset.optString("state", "uploaded") != "uploaded") continue
            val name = asset.optString("name", "")
            val downloadUrl = asset.optString("browser_download_url", "")
            if (downloadUrl.isBlank() || downloadUrl == "null") continue
            if (name.endsWith(".apk", ignoreCase = true) ||
                downloadUrl.endsWith(".apk", ignoreCase = true)
            ) {
                return downloadUrl
            }
        }
        return null
    }

    private fun readResponseStream(conn: HttpURLConnection): String {
        return conn.inputStream.use { inputStream ->
            BufferedReader(InputStreamReader(inputStream)).use { reader ->
                reader.lines().collect(Collectors.joining("\n"))
            }
        }
    }

    private fun normalizeVersion(version: String): String {
        return version.replace(Regex("^[^0-9]+"), "")
    }

    fun isVersionGreater(newVersion: String, currentVersion: String): Boolean {
        val normalizedNew = normalizeVersion(newVersion)
        val normalizedCurrent = normalizeVersion(currentVersion)
        val newParts = normalizedNew.split(".").map { it.toIntOrNull() ?: 0 }
        val currentParts = normalizedCurrent.split(".").map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(newParts.size, currentParts.size)) {
            val newPart = newParts.getOrElse(i) { 0 }
            val currentPart = currentParts.getOrElse(i) { 0 }
            when {
                newPart > currentPart -> return true
                newPart < currentPart -> return false
            }
        }
        return false
    }
}