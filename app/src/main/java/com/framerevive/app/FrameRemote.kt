package com.framerevive.app

import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.io.FilterInputStream
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLServerSocket

/** LAN-only management. A random per-install secret is required on every request. */
class FrameRemote(private val token: String, private val page: () -> String,
                  private val apply: (Map<String, String>) -> String, private val server: SSLServerSocket,
                  private val upload: ((java.io.InputStream, Int) -> String)? = null,
                  private val image: () -> ByteArray? = { null },
                  private val saved: (String) -> ByteArray? = { null },
                  /** The frame's own certificate (public), for a phone to install and trust: GET ?cert=1 with the key. */
                  private val certificate: () -> ByteArray? = { null },
                  /** Told, with a description that holds no secret, about each request turned away for its key, so the owner can see what a phone sent. */
                  private val onRejected: (String) -> Unit = {},
                  /** The page's icon files by name (icon-192.png, icon-512.png), served without the key: a browser asks for them without one, and they are only a logo. */
                  private val icon: (String) -> ByteArray? = { null },
                  /** The JSON interface (see [FrameApi]): method, the path after "/api/" and the form fields, to a status and a JSON body. */
                  private val api: ((String, String, Map<String, String>) -> Pair<Int, String>)? = null,
                  private val headerTimeoutMs: Long = 5000, private val bodyTimeoutMs: Long = 120_000) : AutoCloseable {
    private val worker = Executors.newSingleThreadExecutor()
    private val requests = ThreadPoolExecutor(4, 4, 0, TimeUnit.MILLISECONDS, SynchronousQueue())
    private val deadlines = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()
    private val callbacks = Any()
    val port: Int get() = server.localPort
    @Volatile private var closed = false
    init {
        worker.execute {
            while (!closed) {
                try {
                    val socket = server.accept()
                    sockets.add(socket)
                    if (closed) { sockets.remove(socket); socket.close(); continue }
                    val headerDeadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(headerTimeoutMs)
                    val timeout = try { deadlines.schedule({ socket.close() }, headerTimeoutMs, TimeUnit.MILLISECONDS) }
                    catch (_: java.util.concurrent.RejectedExecutionException) { sockets.remove(socket); socket.close(); continue }
                    try { requests.execute {
                        try { socket.use { serve(it, headerDeadline) { timeout.cancel(false) } } }
                        catch (_: Exception) { /* Never log request credentials. */ }
                        finally { timeout.cancel(false); sockets.remove(socket) }
                    } } catch (_: java.util.concurrent.RejectedExecutionException) {
                        timeout.cancel(false); sockets.remove(socket); socket.close()
                    }
                }
                catch (_: java.net.SocketTimeoutException) { }
                catch (_: Exception) { /* No request, token, or Google credentials are logged. */ }
            }
        }
    }
    private fun serve(socket: Socket, headerDeadline: Long, finishHeaders: () -> Unit) {
        var deadline = headerDeadline
        fun checkTime() {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) throw java.net.SocketTimeoutException("Request deadline")
            socket.soTimeout = minOf(4000L, TimeUnit.NANOSECONDS.toMillis(remaining) + 1).toInt()
        }
        checkTime()
        if (socket is SSLSocket) socket.startHandshake()
        val input = object : FilterInputStream(socket.getInputStream()) {
            override fun read(): Int { checkTime(); return super.read() }
            override fun read(b: ByteArray, off: Int, len: Int): Int { checkTime(); return `in`.read(b, off, len) }
        }
        var headerBytes = 0
        fun line(): String {
            val out = StringBuilder()
            while (out.length < 8192) {
                val c = input.read()
                check(++headerBytes <= 32_768) { "Headers too large" }
                if (c < 0 || c == 10) return out.toString().trimEnd('\r')
                out.append(c.toChar())
            }
            error("Header too large")
        }
        val request = line().split(' ')
        if (request.size < 2) return
        val headers = HashMap<String, String>()
        var headersComplete = false
        for (i in 0..40) {
            val h = line(); if (h.isEmpty()) { headersComplete = true; break }
            headers[h.substringBefore(':').lowercase()] = h.substringAfter(':').trim()
        }
        check(headersComplete) { "Too many headers" }
        val target = request[1]
        // What to record about a turned-away request: no values, only enough to see what the browser sent.
        fun describe(why: String): String {
            val names = target.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.joinToString(",") { it.substringBefore('=') }
            val shown = target.substringBefore('?') + if (target.contains('?')) "?[$names]" else ""
            return "${request[0]} $shown, $why, sec-fetch-site ${headers["sec-fetch-site"] ?: "none sent"}, user agent ${(headers["user-agent"] ?: "none").take(120)}"
        }
        val key = target.substringAfter("?", "").split('&').firstOrNull { it.startsWith("key=") }?.substringAfter('=')
        // A browser, and a phone adding the page to its home screen, ask for the icon without the key. Serve the logo, or nothing when there is none, and do not
        // count it as a rejected request.
        val iconFile = when (target.substringBefore('?')) { "/favicon.ico", "/apple-touch-icon.png", "/icon-192.png" -> "icon-192.png"; "/icon-512.png" -> "icon-512.png"; else -> null }
        if (request[0] == "GET" && iconFile != null) {
            val bytes = icon(iconFile)
            val header = if (bytes == null) "HTTP/1.1 204 No Content\r\nCache-Control: max-age=86400\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                else "HTTP/1.1 200 Response\r\nContent-Type: image/png\r\nContent-Length: ${bytes.size}\r\nCache-Control: public, max-age=86400\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n"
            socket.getOutputStream().apply { write(header.toByteArray()); if (bytes != null) write(bytes); flush() }
            socket.shutdownOutput()
            return
        }
        if (key != token) {
            // Only what helps to diagnose: the method, the path, the names (never the values) of the query parameters, and whether a key came at all.
            onRejected(describe("key ${if (key == null) "missing" else "wrong (length ${key.length})"}"))
            // Say which: an address that lost its key (a scanner or browser dropped it) and a key that no longer matches need different fixes.
            reply(socket, 403, if (key == null) "This address has no key. Open the full controls link, the one that ends in ?key=..." else "That key does not match this frame. Use its current controls link.")
            return
        }
        if (headers["sec-fetch-site"] == "cross-site") {
            // Opening the link from another app (a QR scanner, a message) reaches the frame as a cross-site page load. That one kind is let through: a GET that
            // loads a page, which shows it only to someone who already holds the key. A script's request, an image, a frame or a form post from another site stays refused.
            val pageLoad = request[0] == "GET" && headers["sec-fetch-mode"] == "navigate" && headers["sec-fetch-dest"] == "document"
            if (!pageLoad) {
                onRejected(describe("cross-site ${headers["sec-fetch-mode"] ?: "no mode"}/${headers["sec-fetch-dest"] ?: "no dest"}"))
                reply(socket, 403, "Open your saved management link directly.")
                return
            }
        }
        val origin = headers["origin"]
        if (origin != null && origin != "https://${headers["host"]}") { reply(socket, 403, "Invalid request origin."); return }
        val path = target.substringBefore('?')
        if (path.startsWith("/api/")) {
            if (api == null || (request[0] != "GET" && request[0] != "POST")) { replyJson(socket, if (api == null) 404 else 405, "{\"ok\":false,\"message\":\"Not available.\"}"); return }
            val length = headers["content-length"]?.toIntOrNull() ?: 0
            if (length !in 0..100_000) { replyJson(socket, 400, "{\"ok\":false,\"message\":\"The request is too large.\"}"); return }
            deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(bodyTimeoutMs)
            val apiTimer = deadlines.schedule({ socket.close() }, bodyTimeoutMs, TimeUnit.MILLISECONDS)
            finishHeaders()
            try {
                val fields = if (length == 0) emptyMap() else {
                    val bytes = ByteArray(length)
                    var read = 0
                    while (read < length) { val n = input.read(bytes, read, length - read); if (n < 0) error("Incomplete form"); read += n }
                    parseForm(bytes)
                }
                val (status, json) = synchronized(callbacks) { checkTime(); api.invoke(request[0], path.removePrefix("/api/"), fields) }
                replyJson(socket, status, json)
            } finally { apiTimer.cancel(false) }
            return
        }
        if (request[0] == "GET" && target.substringAfter('?', "").split('&').contains("cert=1")) {
            val bytes = certificate()
            if (bytes == null) reply(socket, 404, "The certificate is not available.") else replyDownload(socket, bytes, "application/x-x509-ca-cert", "framerevive-controls.crt")
            return
        }
        if (request[0] == "GET" && target.substringAfter('?', "").split('&').contains("image=current")) {
            val bytes = image()
            if (bytes == null) reply(socket, 404, "No photo is on screen yet.") else replyJpeg(socket, bytes)
            return
        }
        val savedId = target.substringAfter('?', "").split('&').firstOrNull { it.startsWith("saved=") }?.substringAfter('=')
        if (request[0] == "GET" && savedId != null) {
            val bytes = saved(savedId)
            if (bytes == null) reply(socket, 404, "That saved collage is gone.") else replyJpeg(socket, bytes, download = target.substringAfter('?', "").split('&').contains("download=1"), name = "collage-$savedId.jpg")
            return
        }
        if (request[0] == "GET") { reply(socket, 200, synchronized(callbacks) { page() }); return }
        if (request[0] != "POST") { reply(socket, 405, "Method not supported."); return }
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        // A hard close also bounds TLS writes, callbacks and upload reads, independent of trickling bytes.
        deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(bodyTimeoutMs)
        val bodyTimer = deadlines.schedule({ socket.close() }, bodyTimeoutMs, TimeUnit.MILLISECONDS)
        finishHeaders()
        try {
        if (target.substringAfter('?', "").split('&').contains("action=uploadApk")) {
            if (upload == null) { reply(socket, 404, "APK upload is unavailable."); return }
            if (headers["content-type"] != "application/vnd.android.package-archive" || length !in 1..FrameUpdater.MAX_BYTES) {
                reply(socket, 400, "Choose an APK no larger than 40 MiB."); return
            }
            try { reply(socket, 200, "<p>${escape(synchronized(callbacks) { upload.invoke(input, length) })}</p>") }
            catch (_: Exception) { reply(socket, 400, "<p>APK upload or validation failed. See update status on the controls page.</p>") }
            return
        }
        if (length !in 1..800_000) { reply(socket, 400, "Form is too large. Choose a small cookies.txt export."); return }
        val bytes = ByteArray(length)
        var read = 0
        while (read < length) { val n = input.read(bytes, read, length - read); if (n < 0) error("Incomplete form"); read += n }
        val fields = parseForm(bytes)
        val result = synchronized(callbacks) { checkTime(); apply(fields) }
        reply(socket, 200, "<!doctype html><meta name='viewport' content='width=device-width'><p>${escape(result)}</p><p><a href='?key=$token'>Back to frame settings</a></p>")
        } finally { bodyTimer.cancel(false) }
    }
    private fun parseForm(bytes: ByteArray): Map<String, String> = String(bytes, Charsets.UTF_8).split('&').filter { it.isNotEmpty() }.associate { entry ->
        URLDecoder.decode(entry.substringBefore('='), "UTF-8") to URLDecoder.decode(entry.substringAfter('=', ""), "UTF-8")
    }
    private fun replyJson(socket: Socket, code: Int, json: String) {
        val bytes = json.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 $code Response\r\nContent-Type: application/json; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\nContent-Security-Policy: default-src 'none'; frame-ancestors 'none'\r\nConnection: close\r\n\r\n"
        socket.getOutputStream().apply { write(header.toByteArray()); write(bytes); flush() }
        socket.shutdownOutput()
    }
    private fun replyDownload(socket: Socket, bytes: ByteArray, type: String, name: String) {
        val header = "HTTP/1.1 200 Response\r\nContent-Type: $type\r\nContent-Disposition: attachment; filename=\"$name\"\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n"
        socket.getOutputStream().apply { write(header.toByteArray()); write(bytes); flush() }
        socket.shutdownOutput()
    }
    private fun replyJpeg(socket: Socket, bytes: ByteArray, download: Boolean = false, name: String = "") {
        val header = "HTTP/1.1 200 Response\r\nContent-Type: image/jpeg\r\n${if (download && name.all { it.isLetterOrDigit() || it in "-._" }) "Content-Disposition: attachment; filename=\"$name\"\r\n" else ""}Content-Length: ${bytes.size}\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n"
        socket.getOutputStream().apply { write(header.toByteArray()); write(bytes); flush() }
        socket.shutdownOutput()
    }
    private fun reply(socket: Socket, code: Int, html: String) {
        val bytes = html.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 $code Response\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nX-Frame-Options: DENY\r\nContent-Security-Policy: default-src 'none'; script-src 'unsafe-inline'; connect-src 'self'; img-src 'self' blob:; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'\r\nConnection: close\r\n\r\n"
        socket.getOutputStream().apply { write(header.toByteArray()); write(bytes); flush() }
        // Send a clean response EOF even when an early rejection leaves form bytes unread.
        socket.shutdownOutput()
    }
    override fun close() {
        closed = true; server.close(); sockets.forEach { runCatching { it.close() } }
        worker.shutdownNow(); requests.shutdownNow(); deadlines.shutdownNow()
    }
    companion object {
        fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")
    }
}
