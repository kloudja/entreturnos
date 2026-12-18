package pt.escala.offline

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.net.CookieManager
import java.net.CookiePolicy
import java.net.URI
import java.net.URL
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

class FetchFailure(val reason: String) : Exception(reason)
data class Validators(val url: String, val etag: String? = null, val modified: String? = null)
data class Download(val unchanged: Boolean, val validators: Validators)
fun interface OfficialDownloader {
    suspend fun fetch(url: String, destination: File, validators: Validators?): Download
}

internal fun isSharePointLink(value: String): Boolean {
    if (value.length > 8192) return false
    val uri = runCatching { URI(value) }.getOrNull() ?: return false
    val host = uri.host.orEmpty().lowercase()
    return uri.scheme.equals("https", ignoreCase = true) && uri.userInfo == null && (uri.port == -1 || uri.port == 443) &&
        (host == "1drv.ms" || host.endsWith(".sharepoint.com")) && uri.rawPath.orEmpty().trim('/').isNotEmpty()
}

/** Only GET. Fresh anonymous server cookies per attempt; no global/browser cookie store. */
class HttpsOfficialDownloader(
    private val open: (URL) -> HttpsURLConnection = { it.openConnection() as HttpsURLConnection },
    private val socketTimeout: Int = 20_000,
    private val totalTimeout: Long = 60_000,
    private val maxBytes: Long = 32L * 1024 * 1024
) : OfficialDownloader {
    override suspend fun fetch(url: String, destination: File, validators: Validators?): Download = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { continuation ->
            val active = AtomicReference<HttpsURLConnection?>()
            continuation.invokeOnCancellation { active.get()?.disconnect() }
            try {
                if (!isSharePointLink(url)) throw FetchFailure("address")
                val initial = URI(url)
                val query = initial.rawQuery.orEmpty().split('&').filter { it.isNotEmpty() && !it.substringBefore('=').equals("download", true) }
                var current = URI(initial.toString().substringBefore('?').substringBefore('#') + "?" + (query + "download=1").joinToString("&"))
                val cookies = CookieManager(null, CookiePolicy.ACCEPT_ORIGINAL_SERVER)
                val started = System.nanoTime()
                fun remaining(): Int {
                    if (!continuation.isActive) throw kotlinx.coroutines.CancellationException()
                    val left = totalTimeout - (System.nanoTime() - started) / 1_000_000
                    if (left <= 0) throw java.net.SocketTimeoutException()
                    return minOf(socketTimeout.toLong(), left).toInt().coerceAtLeast(1)
                }
                var answer: Download? = null
                for (hop in 0..8) {
                    if (!current.scheme.equals("https", ignoreCase = true) || current.userInfo != null || current.host == null) throw FetchFailure("address")
                    val connection = open(current.toURL())
                    active.set(connection)
                    try {
                        connection.instanceFollowRedirects = false
                        connection.requestMethod = "GET"
                        connection.connectTimeout = remaining(); connection.readTimeout = remaining()
                        connection.setRequestProperty("User-Agent", "EntreTurnos/0.3")
                        connection.setRequestProperty("Accept-Encoding", "identity")
                        cookies.get(current, emptyMap()).filterValues { it.isNotEmpty() }.forEach { (key, values) -> connection.setRequestProperty(key, values.joinToString("; ")) }
                        if (validators?.url == current.toString()) {
                            validators.etag?.let { connection.setRequestProperty("If-None-Match", it) }
                            validators.modified?.let { connection.setRequestProperty("If-Modified-Since", it) }
                        }
                        val code = connection.responseCode
                        cookies.put(current, connection.headerFields.filterKeys { it != null })
                        if (code in listOf(301, 302, 303, 307, 308)) {
                            if (hop == 8) throw FetchFailure("redirects")
                            current = current.resolve(connection.getHeaderField("Location") ?: throw FetchFailure("redirects"))
                            continue
                        }
                        val nextValidators = Validators(current.toString(), connection.getHeaderField("ETag"), connection.getHeaderField("Last-Modified"))
                        if (code == 304) {
                            if (validators?.url != current.toString() || (validators.etag == null && validators.modified == null)) throw FetchFailure("invalid304")
                            answer = Download(true, Validators(current.toString(), nextValidators.etag ?: validators.etag, nextValidators.modified ?: validators.modified))
                            break
                        }
                        if (code != 200) throw FetchFailure("http$code")
                        if (connection.contentType.orEmpty().contains("text/html", true)) {
                            val bytes = ByteArray(512 * 1024)
                            var count = 0
                            connection.inputStream.use { input ->
                                while (count < bytes.size) {
                                    connection.readTimeout = remaining()
                                    val read = input.read(bytes, count, bytes.size - count)
                                    if (read < 0) break
                                    count += read
                                }
                            }
                            remaining()
                            if (count == 0) throw FetchFailure("invalid")
                            val html = bytes.decodeToString(endIndex = count)
                            fun contains(fragment: String) = html.contains(fragment, ignoreCase = true)
                            throw FetchFailure(when {
                                contains("This link has been removed") || contains("access to this document has been removed") -> "linkRemoved"
                                contains("login.microsoftonline") || contains("Sign in to your account") ||
                                    (contains("Sign in") && contains("<form")) || contains("Federated") ||
                                    contains("type=\"password\"") -> "signin"
                                else -> "html"
                            })
                        }
                        val length = connection.getHeaderFieldLong("Content-Length", -1)
                        if (length > maxBytes) throw FetchFailure("size")
                        var count = 0L
                        connection.inputStream.use { input -> destination.outputStream().use { output ->
                            val buffer = ByteArray(8192)
                            while (true) {
                                connection.readTimeout = remaining()
                                val read = input.read(buffer)
                                if (read < 0) break
                                count += read
                                if (count > maxBytes) throw FetchFailure("size")
                                output.write(buffer, 0, read)
                            }
                            output.fd.sync()
                        } }
                        if (length >= 0 && count != length) throw FetchFailure("invalid")
                        remaining()
                        answer = Download(false, nextValidators)
                        break
                    } finally { connection.disconnect(); active.compareAndSet(connection, null) }
                }
                continuation.resume(answer ?: throw FetchFailure("redirects"))
            } catch (e: Exception) { continuation.resumeWithException(e) }
        }
    }
}

fun fetchMessage(reason: String?, hasCopy: Boolean): String? = when (reason) {
    null -> null
    "http401", "http403" -> "O acesso a esta escala foi recusado."
    "http404" -> "A escala já não está disponível neste endereço."
    "linkRemoved" -> "O SharePoint indica que este link foi removido ou deixou de estar partilhado. Peça um novo link «Qualquer pessoa com a ligação pode ver» e substitua-o nas definições do local."
    "signin", "html" -> "O link abre uma página do SharePoint em vez do ficheiro (pode exigir início de sessão). No browser pode funcionar porque tem sessão iniciada. Use um link «Qualquer pessoa com a ligação»."
    "timeout" -> "A ligação demorou demasiado. Pode tentar novamente."
    "invalid", "invalid304", "size" -> "O ficheiro recebido não pôde ser lido."
    "cancelled", "interrupted" -> "A obtenção foi interrompida."
    "storage" -> "Não foi possível guardar a escala no telemóvel."
    else -> "Não foi possível obter esta escala. Verifique a ligação e tente novamente."
}?.let { if (hasCopy) "$it Pode continuar a consultar a cópia guardada." else it }
