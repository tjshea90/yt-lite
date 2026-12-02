package app.tubehaus.ui

import kotlin.concurrent.Volatile

// Interface text. English is the key.
// tubehaus-go: English only. Upstream's 13 translation tables (about 900 KB of source and megabytes of dex) are gone, so tr() is
// the identity. LANGS stays: the captions and the transcript name languages with it.

object L {
    @Volatile var lang = "en"
}

/** YouTube's "Sign in to confirm you're not a bot": it asks that of VPN and data-center addresses */
const val BOT_CHECK = "YouTube wants this network to sign in, which it often does for VPNs and data centers. Try again without a VPN, or on another network."

val LANGS = listOf(
    "en" to "English", "ko" to "한국어", "es" to "Español", "ja" to "日本語", "de" to "Deutsch",
    "zh" to "简体中文", "pt" to "Português", "fr" to "Français", "ru" to "Русский", "hi" to "हिन्दी", "id" to "Bahasa Indonesia", "tr" to "Türkçe", "bn" to "বাংলা", "uk" to "Українська",
)

fun tr(s: String): String = s
