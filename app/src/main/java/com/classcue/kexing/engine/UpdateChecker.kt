package com.classcue.kexing.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

/** Looks up the newest release on GitHub, only when the student taps the button. Nothing is sent along. */
object UpdateChecker {
    /**
     * Redirects to the newest release, such as ".../releases/tag/v0.3.3". The API knows more, but it
     * answers only 60 requests an hour per address, and a whole campus often shares one.
     */
    const val DOWNLOAD_PAGE = "https://github.com/lu0973-cb02d/ClassCue/releases/latest"
    private const val TIMEOUT_MS = 10_000

    sealed interface Result {
        data class Newer(val version: String) : Result
        data object UpToDate : Result
        data class Failed(val reason: String) : Result
    }

    suspend fun check(current: String): Result = withContext(Dispatchers.IO) {
        try {
            val latest = versionIn(redirectOf(DOWNLOAD_PAGE))
            when {
                latest == null -> Result.Failed("GitHub 没有给出版本号，请稍后再试")
                isNewer(latest, current) -> Result.Newer(latest)
                else -> Result.UpToDate
            }
        } catch (_: UnknownHostException) {
            Result.Failed("没有网络")
        } catch (_: SocketTimeoutException) {
            Result.Failed("连接 GitHub 超时")
        } catch (_: IOException) {
            Result.Failed("连不上 GitHub")
        }
    }

    /** Where [url] leads, without going there; null when it is not a redirect. */
    private fun redirectOf(url: String): String? {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "HEAD"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("User-Agent", "ClassCue")
            // Reading the status first makes connection errors surface as exceptions.
            return if (connection.responseCode in 300..399) connection.getHeaderField("Location") else null
        } finally {
            connection.disconnect()
        }
    }

    /** "0.3.3" from ".../releases/tag/v0.3.3"; null when there is no release to point to. */
    internal fun versionIn(location: String?): String? =
        location?.substringAfter("/releases/tag/", "")?.removePrefix("v")?.takeIf { it.firstOrNull()?.isDigit() == true }

    internal fun isNewer(latest: String, current: String): Boolean {
        val a = numbers(latest)
        val b = numbers(current)
        for (i in 0 until maxOf(a.size, b.size)) {
            val difference = a.getOrElse(i) { 0 } - b.getOrElse(i) { 0 }
            if (difference != 0) return difference > 0
        }
        return false
    }

    /** The leading numbers: a suffix such as "-debug" does not make a version newer or older. */
    private fun numbers(version: String): List<Int> =
        version.removePrefix("v").substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
}
