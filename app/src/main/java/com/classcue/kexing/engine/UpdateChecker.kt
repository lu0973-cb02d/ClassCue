package com.classcue.kexing.engine

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

/** Asks GitHub for the newest release, only when the student taps the button. Nothing is sent along. */
object UpdateChecker {
    const val DOWNLOAD_PAGE = "https://github.com/lu0973-cb02d/ClassCue/releases/latest"
    private const val LATEST_RELEASE = "https://api.github.com/repos/lu0973-cb02d/ClassCue/releases/latest"
    private const val TIMEOUT_MS = 10_000

    sealed interface Result {
        data class Newer(val version: String) : Result
        data object UpToDate : Result
        data class Failed(val reason: String) : Result
    }

    suspend fun check(current: String): Result = withContext(Dispatchers.IO) {
        try {
            val latest = versionOf(fetch())
            if (isNewer(latest, current)) Result.Newer(latest) else Result.UpToDate
        } catch (_: UnknownHostException) {
            Result.Failed("没有网络")
        } catch (_: SocketTimeoutException) {
            Result.Failed("连接 GitHub 超时")
        } catch (error: IOException) {
            Result.Failed(error.message?.takeIf { it.startsWith("GitHub") } ?: "连不上 GitHub")
        } catch (_: Exception) {
            Result.Failed("GitHub 返回的内容看不懂")
        }
    }

    private fun fetch(): String {
        val connection = URL(LATEST_RELEASE).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "ClassCue")
            val code = connection.responseCode
            // Unauthenticated requests are limited per address, and a campus shares one.
            if (code == 403 || code == 429) throw IOException("GitHub 暂时限制了查询")
            if (code !in 200..299) throw IOException("GitHub 返回 $code")
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    /** "0.3.3" from the JSON of a release tagged "v0.3.3". */
    internal fun versionOf(release: String): String = JSONObject(release).getString("tag_name").trim().removePrefix("v")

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
