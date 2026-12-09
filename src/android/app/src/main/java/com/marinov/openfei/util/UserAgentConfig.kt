package com.marinov.openfei.util

/**
 * ★ Fonte ÚNICA do User-Agent do app (variável única).
 *
 * Consumidores:
 *  - WebViewConfig  → WebView do portal FEI / Moodle;
 *  - UpdateChecker  → requisições à API de releases do GitLab.
 *
 * Obs.: o núcleo nativo (rust/src/http.rs) mantém a própria constante
 * USER_AGENT — Rust não lê Kotlin. Para unificar também lá, basta um
 * setter FFI (openfei_set_user_agent) invocado no DataInitializer.
 */
object UserAgentConfig {
    const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 17) " +
                "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/158.0.8127.125 Mobile Safari/537.36"
}