package top.niunaijun.blackboxa.view.main

import android.content.Context
import java.net.HttpURLConnection
import java.net.URL
import top.niunaijun.blackboxa.BuildConfig

/** Host settings only. No security-crypto dependency is present: MODE_PRIVATE SP,
 * excluded from both cloud backup and device transfer. Never include values in a
 * report, exception message, preference summary, saved view state or toString(). */
internal object NasDiagnostics {
    private const val PREFS = "diagnostics-nas"
    class Credentials(val clientId: String, val clientSecret: String, val workspaceKey: String) {
        fun configured() = listOf(clientId, clientSecret, workspaceKey).all { it.isNotEmpty() }
        fun valid() = listOf(clientId, clientSecret, workspaceKey).all { validValue(it) }
    }
    enum class Result {
        success, missing_credentials, invalid_credentials, credentials_unavailable,
        authentication, redirect, client_error, server_error, unexpected_status,
        timeout, tls, network, cancelled, unexpected
    }

    fun validValue(value: String) = value.length <= 4096 && value.all { it.code in 33..126 }
    fun credentials(ctx: Context): Credentials {
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Credentials(prefs.getString("client_id", "") ?: "",
            prefs.getString("client_secret", "") ?: "", prefs.getString("workspace_key", "") ?: "")
    }
    fun configured(ctx: Context) = runCatching { credentials(ctx).configured() }.getOrDefault(false)
    fun save(ctx: Context, credentials: Credentials): Boolean {
        if (!credentials.valid()) return false
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("client_id", credentials.clientId)
            .putString("client_secret", credentials.clientSecret)
            .putString("workspace_key", credentials.workspaceKey).commit()
    }

    fun upload(ctx: Context, bytes: ByteArray, fileName: String, cancelled: () -> Boolean): Result {
        val credentials = try { credentials(ctx) } catch (_: Exception) { return Result.credentials_unavailable }
        return upload(bytes, fileName, credentials, cancelled)
    }

    // No workspace API mapping exists in the repository/README. The 1.9.12 brief
    // supplies this default: PUT /shared/tasks/diag/diag-<time>.txt (raw UTF-8 body).
    // Never follow redirects: all three credentials are for this fixed HTTPS host.
    internal fun upload(bytes: ByteArray, fileName: String, credentials: Credentials,
        cancelled: () -> Boolean = { false },
        open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection }): Result {
        if (cancelled()) return Result.cancelled
        if (!credentials.configured()) return Result.missing_credentials
        if (!credentials.valid()) return Result.invalid_credentials
        if (!fileName.matches(Regex("diag-[0-9]+-[a-f0-9-]+\\.txt"))) return Result.unexpected
        var connection: HttpURLConnection? = null
        return try {
            val url = URL("https://workspace.nobaddays.eu.cc/shared/tasks/diag/$fileName")
            connection = open(url)
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 10000
            connection.readTimeout = 15000
            connection.requestMethod = "PUT"
            connection.doOutput = true
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", "MuseSpace/${BuildConfig.VERSION_NAME}")
            connection.setRequestProperty("CF-Access-Client-Id", credentials.clientId)
            connection.setRequestProperty("CF-Access-Client-Secret", credentials.clientSecret)
            connection.setRequestProperty("Authorization", "Bearer ${credentials.workspaceKey}")
            connection.setRequestProperty("Content-Type", "text/plain; charset=utf-8")
            connection.setFixedLengthStreamingMode(bytes.size)
            if (cancelled()) return Result.cancelled
            connection.outputStream.use { it.write(bytes) }
            if (cancelled()) return Result.cancelled
            // Do not read or log response bodies/headers (an auth page may echo data).
            when (connection.responseCode) {
                in 200..299 -> Result.success
                401, 403 -> Result.authentication
                in 300..399 -> Result.redirect
                in 400..499 -> Result.client_error
                in 500..599 -> Result.server_error
                else -> Result.unexpected_status
            }
        } catch (_: java.net.SocketTimeoutException) { Result.timeout }
        catch (_: javax.net.ssl.SSLException) { Result.tls }
        catch (_: java.io.IOException) { Result.network }
        catch (_: Exception) { Result.unexpected }
        finally { runCatching { connection?.disconnect() } }
    }
}
