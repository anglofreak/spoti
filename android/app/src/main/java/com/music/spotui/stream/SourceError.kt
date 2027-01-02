/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */

package com.music.spotui.stream

import androidx.media3.datasource.HttpDataSource
import com.music.spotui.di.PlaybackRecoveryPolicy
import com.music.spotui.plugin.api.PluginContract
import com.music.spotui.plugin.api.v1.PluginError
import com.music.spotui.plugin.host.PluginHostError
import com.music.spotui.plugin.host.ServerFailures

/**
 * What went wrong when one source was asked for a song or played it, for a listener who chose that
 * source: [words] name the kind of error in the app's language ("Rate limited", "Doesn't have this
 * track", "Server error 503"), [own] is what the source said about it, or empty when that says no
 * more.
 */
internal class SourceError private constructor(val words: String, val own: String = "") {
    /** For the source's row in a list: the kind of error, then the source's own words. */
    val line: String get() = if (own.isEmpty()) words else "$words · $own"

    /** For a message about the source [name]. */
    fun notice(name: String): String = "$name: $words"

    companion object {
        /** Longest message of a source shown in a row, and the longest that stands for an unnamed error. */
        private const val MAX_OWN = 140
        private const val MAX_WORDS = 40

        /** The status number a server answered with: "Search failed with HTTP 404", "catalogue answered 503". */
        private val STATUS = Regex("\\b(?:HTTP|status|code|error|server|answered|returned|responded)\\b\\D{0,12}\\b([45]\\d\\d)\\b", RegexOption.IGNORE_CASE)

        private val BUSY = Regex("rate.?limit|too many", RegexOption.IGNORE_CASE)

        /** Messages that only repeat that the source lacks the song, waits for its page or gave up. */
        private val SAYS_NO_MORE =
            Regex("(?:does not|doesn['’]t) have (?:this|the) (?:track|song)|is waiting for its browser check|returned error code", RegexOption.IGNORE_CASE)

        /** What [error] says about the source [providerId]. */
        fun of(error: PluginHostError, providerId: String): SourceError = when (error) {
            is PluginHostError.PinnedUnavailable ->
                error.causeError?.let { of(it, providerId) } ?: ownWords(error.userMessage)
            is PluginHostError.AllProvidersFailed ->
                (error.attempts.firstOrNull { it.providerId == providerId } ?: error.attempts.lastOrNull())
                    ?.let { of(it.error, providerId) } ?: SourceError(Lang.t("Doesn't have this track"))
            is PluginHostError.PluginReported -> reported(error.pluginError, providerId)
            is PluginHostError.Timeout -> SourceError(Lang.t("Timed out"))
            is PluginHostError.RemoteDead, is PluginHostError.BindingFailed -> SourceError(Lang.t("Extension stopped"))
            else -> ownWords(error.userMessage ?: error.message)
        }

        private fun reported(error: PluginError, providerId: String): SourceError {
            val said = listOfNotNull(error.message, error.userMessage).joinToString(" ")
            val status = STATUS.find(said)?.groupValues?.get(1)
            val words = when {
                // Some extensions report a refused request as "not found", so the text counts as well.
                error.code == PluginContract.ErrorCode.ERROR_RATE_LIMITED || status == "429" || BUSY.containsMatchIn(said) ->
                    Lang.t("Rate limited")
                "browser check" in said -> Lang.t("Browser check needed")
                error.code == PluginContract.ErrorCode.ERROR_AUTH_REQUIRED -> Lang.t("Sign in needed")
                error.code == PluginContract.ErrorCode.ERROR_ACCOUNT_SUSPENDED -> Lang.t("Account suspended")
                error.code == PluginContract.ErrorCode.ERROR_QUALITY_UNAVAILABLE -> Lang.t("Not in this quality")
                status != null -> Lang.format("Server error {}", status)
                said.contains("timed out", ignoreCase = true) || said.contains("timeout", ignoreCase = true) -> Lang.t("Timed out")
                error.code == PluginContract.ErrorCode.ERROR_NETWORK || ServerFailures.named(said) ->
                    Lang.t("Could not be reached")
                error.code == PluginContract.ErrorCode.ERROR_NOT_FOUND -> Lang.t("Doesn't have this track")
                else -> return ownWords(error.userMessage?.takeIf { it.isNotBlank() } ?: error.message)
            }
            // The technical message tells more than the one written for listeners.
            val own = withoutName(plain(error.message.ifBlank { error.userMessage.orEmpty() }), providerId)
            return SourceError(words, if (own.equals(words, ignoreCase = true) || SAYS_NO_MORE.containsMatchIn(own)) "" else own)
        }

        /** Why the player could not play the stream of a source: [error], or null when the stream ended too early. */
        fun ofStream(error: Throwable?): SourceError {
            if (error == null) return SourceError(Lang.t("The stream ended early"))
            val status = generateSequence(error) { it.cause }.take(12)
                .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
            return when {
                status == 429 -> SourceError(Lang.t("Rate limited"))
                status != null -> SourceError(Lang.format("Server error {}", status))
                PlaybackRecoveryPolicy.isNetworkThrowable(error) -> SourceError(Lang.t("Could not be reached"))
                else -> SourceError(Lang.t("The file didn't play"))
            }
        }

        /** An error without a kind of its own: the first words of [text] stand for it. */
        private fun ownWords(text: String): SourceError {
            val own = plain(text)
            return when {
                own.isEmpty() -> SourceError(Lang.t("No reason given"))
                own.length <= MAX_WORDS -> SourceError(Lang.t(own))
                else -> SourceError(own.take(MAX_WORDS - 1).trimEnd() + "…", own)
            }
        }

        /** [text] without the source's own name in front of it ("Cyan: Search failed"), which stands above it already. */
        private fun withoutName(text: String, providerId: String): String {
            val name = text.substringBefore(": ", "")
            val short = name.filter { it.isLetterOrDigit() }
            return if (short.length >= 3 && providerId.contains(short, ignoreCase = true)) text.removePrefix("$name: ") else text
        }

        /** [text] without the markup of an error page, without what follows a web address and on one line. */
        private fun plain(text: String): String {
            val line = text.replace(Regex("<[^>]*>?"), " ").replace(Regex("(https?://[^/\\s]+)\\S*"), "$1")
                .replace(Regex("\\s+"), " ").trim().trimEnd(':').trim()
            return if (line.length <= MAX_OWN) line else line.take(MAX_OWN - 1).trimEnd() + "…"
        }
    }
}
