package com.infitax.browser.rust

object RustCore {
    private var loaded = false

    init {
        try {
            System.loadLibrary("infitax_core")
            loaded = true
        } catch (ignored: UnsatisfiedLinkError) {
            loaded = false
        }
    }

    fun isAvailable(): Boolean = loaded

    external fun shouldBlockUrl(url: String, pageHost: String): Boolean
    external fun stripTrackingParams(url: String): String
    external fun resolveInputUrl(input: String, engine: String, httpsOnly: Boolean): String
    external fun scoreMatch(query: String, title: String, url: String): Int
    external fun getStatsJson(): String
    external fun summarizePage(title: String, text: String, maxSentences: Int): String
    external fun answerFromPage(title: String, text: String, question: String, mode: String): String
}
