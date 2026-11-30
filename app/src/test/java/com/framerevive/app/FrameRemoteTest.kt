package com.framerevive.app

import org.junit.Assert.*
import org.junit.Test
import java.net.Socket
import java.net.URLEncoder
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException

class FrameRemoteTest {
    @Test fun binaryUploadIsAuthenticatedAndPreservesBytes() {
        val data = byteArrayOf(0, 1, 38, 61, -1, 0, 13, 10)
        val uploaded = AtomicReference<ByteArray>()
        FrameRemote("upload-key", { "page" }, ManagementTlsFixture.listener(),
            upload = { input, length -> uploaded.set(input.readNBytes(length)); "verified" }).use { server ->
            // The callback reads exactly the declared bytes, never until HTTP connection EOF.
            fun send(key: String, length: Int = data.size): String = ManagementTlsFixture.connect(server.port).use { socket ->
                socket.soTimeout = 3000
                val header = "POST /?key=$key&action=uploadApk HTTP/1.1\r\nHost: 127.0.0.1:${server.port}\r\nContent-Type: application/vnd.android.package-archive\r\nContent-Length: $length\r\n\r\n"
                socket.getOutputStream().apply { write(header.toByteArray()); if(length == data.size) write(data); flush() }
                socket.shutdownOutput()
                socket.getInputStream().bufferedReader().readText()
            }
            assertTrue(send("wrong").startsWith("HTTP/1.1 403")); assertNull(uploaded.get())
            assertTrue(send("upload-key", 50_000_000).startsWith("HTTP/1.1 400")); assertNull(uploaded.get())
            assertTrue(send("upload-key").contains("verified")); assertArrayEquals(data, uploaded.get())
        }
    }
    private fun request(server: FrameRemote, path: String, body: String? = null, origin: String? = null): Pair<Int,String> {
        return ManagementTlsFixture.connect(server.port).use { socket ->
            socket.soTimeout=3000
            val bytes=body?.toByteArray(Charsets.UTF_8) ?: ByteArray(0)
            val header=buildString {
                append(if(body==null) "GET" else "POST");append(" $path HTTP/1.1\r\nHost: 127.0.0.1:${server.port}\r\n")
                if(origin!=null)append("Origin: $origin\r\n")
                append("Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n")
            }
            socket.getOutputStream().apply { write(header.toByteArray());write(bytes);flush() }
            val response=socket.getInputStream().bufferedReader().readText()
            response.lineSequence().first().split(' ')[1].toInt() to response.substringAfter("\r\n\r\n")
        }
    }
    @Test fun theCurrentPictureNeedsTheKeyAndSaysWhenThereIsNone() {
        var current: ByteArray? = "JPEGBYTES".toByteArray()
        FrameRemote("img-key",{"page"},ManagementTlsFixture.listener(),image={ current }).use { s ->
            assertEquals(403,request(s,"/?image=current").first)
            assertEquals(403,request(s,"/?key=wrong&image=current").first)
            val ok=request(s,"/?key=img-key&image=current&shown=1")
            assertEquals(200,ok.first); assertEquals("JPEGBYTES",ok.second)
            assertEquals("the page itself is unchanged","page",request(s,"/?key=img-key").second)
            current=null
            assertEquals(404,request(s,"/?key=img-key&image=current").first)
        }
    }
    @Test fun theCurrentPictureIsServedAsAnImageNotAPage() {
        FrameRemote("img-key",{"page"},ManagementTlsFixture.listener(),image={ byteArrayOf(1,2,3) }).use { s ->
            val raw=ManagementTlsFixture.connect(s.port).use { socket ->
                socket.soTimeout=3000
                socket.getOutputStream().apply { write("GET /?key=img-key&image=current HTTP/1.1\r\nHost: 127.0.0.1:${s.port}\r\nConnection: close\r\n\r\n".toByteArray()); flush() }
                socket.getInputStream().readBytes()
            }
            val text=String(raw,Charsets.ISO_8859_1)
            assertTrue(text.contains("Content-Type: image/jpeg")); assertTrue(text.contains("X-Content-Type-Options: nosniff"))
        }
    }
    private val okApi: (String, String, Map<String, String>) -> Pair<Int, String> = { _, _, _ -> 200 to "{}" }
    @Test fun privateKeyRequiredAndCrossOriginWritesRejected() {
        val calls=java.util.concurrent.atomic.AtomicInteger()
        FrameRemote("private-fixture-key",{"setup"},ManagementTlsFixture.listener(),api={_,_,_->calls.incrementAndGet();200 to "{}"}).use { s ->
            assertEquals(403,request(s,"/").first)
            assertEquals(200,request(s,"/?key=private-fixture-key").first)
            assertEquals(403,request(s,"/api/action/next?key=private-fixture-key","action=save","http://evil.example").first)
            assertEquals(0,calls.get())
        }
    }
    @Test fun httpsOriginIsAcceptedAndHttpOriginRejected() {
        FrameRemote("key",{"page"},ManagementTlsFixture.listener(),api=okApi).use { s ->
            assertEquals(200, request(s,"/api/action/next?key=key","x=1","https://127.0.0.1:${s.port}").first)
            assertEquals(403, request(s,"/api/action/next?key=key","x=1","http://127.0.0.1:${s.port}").first)
        }
    }
    @Test fun aPostThatIsNeitherTheApiNorAnApkUploadIsNotFound() {
        FrameRemote("key",{"page"},ManagementTlsFixture.listener(),api=okApi).use { s ->
            assertEquals(404, request(s,"/?key=key","action=save").first)
        }
    }
    @Test fun plaintextAndWrongServerIdentityAreRejected() {
        FrameRemote("key",{"private-page"},ManagementTlsFixture.listener()).use { s ->
            Socket("127.0.0.1",s.port).use { socket ->
                socket.soTimeout=2000
                socket.getOutputStream().write("GET /?key=key HTTP/1.1\r\n\r\n".toByteArray())
                val response=runCatching { socket.getInputStream().readBytes().toString(Charsets.UTF_8) }.getOrDefault("")
                assertFalse(response.contains("private-page")); assertFalse(response.contains("HTTP/1.1 200"))
            }
            assertThrows(SSLException::class.java) { ManagementTlsFixture.connect(s.port,"other.local").close() }
            assertEquals(200,request(s,"/?key=key").first)
        }
    }
    @Test fun slowHeadersCannotBlockAnotherOwnerAndHaveAbsoluteDeadline() {
        FrameRemote("key",{"page"},ManagementTlsFixture.listener(),headerTimeoutMs=1000).use { s ->
            ManagementTlsFixture.connect(s.port).use { slow ->
                slow.getOutputStream().write("GET /?key=key HTTP/1.1\r\nX-Slow: ".toByteArray())
                val stopped=java.util.concurrent.atomic.AtomicBoolean(false)
                val writer=Thread { while(!stopped.get()) { if(runCatching { slow.getOutputStream().write(65); slow.getOutputStream().flush() }.isFailure) break; Thread.sleep(40) } }.apply { start() }
                try {
                    assertEquals(200,request(s,"/?key=key").first)
                    val result=runCatching { slow.getInputStream().read() }.getOrDefault(-1)
                    assertEquals(-1,result)
                } finally { stopped.set(true); writer.join(1000) }
            }
        }
    }
    @Test fun slowBodiesExpireWithoutApplyingAndServerRecovers() {
        val applied=java.util.concurrent.atomic.AtomicBoolean(false)
        FrameRemote("key",{"page"},ManagementTlsFixture.listener(),bodyTimeoutMs=350,api={_,_,_->applied.set(true);200 to "{}"}).use { s ->
            ManagementTlsFixture.connect(s.port).use { slow ->
                slow.getOutputStream().write("POST /api/action/next?key=key HTTP/1.1\r\nHost: localhost\r\nContent-Length: 1000\r\n\r\na".toByteArray())
                val writer=Thread { repeat(20) { if(runCatching { slow.getOutputStream().write(65) }.isFailure) return@Thread; Thread.sleep(40) } }.apply { start() }
                assertEquals(-1,runCatching { slow.getInputStream().read() }.getOrDefault(-1)); writer.join(1500)
                assertFalse(applied.get()); assertEquals(200,request(s,"/?key=key").first)
            }
        }
    }
    @Test fun incompleteHandshakesExpireAndShutdownClosesClients() {
        val s=FrameRemote("key",{"page"},ManagementTlsFixture.listener(),headerTimeoutMs=400)
        try {
            Socket("127.0.0.1",s.port).use { raw ->
                raw.soTimeout=2000
                // TLS may send a short fatal alert before EOF on the expired handshake.
                val alert=raw.getInputStream().readNBytes(1024)
                assertTrue(alert.size < 1024); assertFalse(alert.toString(Charsets.UTF_8).contains("HTTP/1.1"))
            }
            val clients=(1..4).map { Socket("127.0.0.1",s.port).apply { soTimeout=2000 } }
            try { Thread.sleep(650); assertEquals(200,request(s,"/?key=key").first) } finally { clients.forEach { it.close() } }
            ManagementTlsFixture.connect(s.port).use { client ->
                s.close(); assertEquals(-1,runCatching { client.getInputStream().read() }.getOrDefault(-1))
            }
        } finally { s.close() }
    }

    private fun rawRequest(server: FrameRemote, method: String, path: String, body: String = "", origin: String? = null, extra: List<String> = emptyList()): String =
        ManagementTlsFixture.connect(server.port).use { socket ->
            socket.soTimeout = 3000
            val bytes = body.toByteArray(Charsets.UTF_8)
            val header = buildString {
                append("$method $path HTTP/1.1\r\nHost: 127.0.0.1:${server.port}\r\n")
                if (origin != null) append("Origin: $origin\r\n")
                extra.forEach { append("$it\r\n") }
                append("Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n")
            }
            socket.getOutputStream().apply { write(header.toByteArray()); write(bytes); flush() }
            String(socket.getInputStream().readBytes(), Charsets.UTF_8)
        }

    @Test fun theJsonInterfaceNeedsTheKeyAnswersInJsonAndIsNotThePage() {
        val calls = java.util.concurrent.CopyOnWriteArrayList<String>()
        FrameRemote("api-key", { "page" }, ManagementTlsFixture.listener(),
            api = { method, route, fields -> calls += "$method $route ${fields.toSortedMap()}"; 200 to "{\"ok\":true,\"message\":\"hi\"}" }).use { s ->
            assertTrue(rawRequest(s, "GET", "/api/state").startsWith("HTTP/1.1 403")); assertTrue(rawRequest(s, "GET", "/api/state?key=wrong").startsWith("HTTP/1.1 403"))
            assertTrue("nothing ran without the key", calls.isEmpty())
            val state = rawRequest(s, "GET", "/api/state?key=api-key")
            assertTrue(state.startsWith("HTTP/1.1 200")); assertTrue(state.contains("Content-Type: application/json")); assertTrue(state.contains("X-Content-Type-Options: nosniff"))
            assertTrue(state.endsWith("{\"ok\":true,\"message\":\"hi\"}")); assertFalse(state.contains("page"))
            assertTrue(rawRequest(s, "POST", "/api/action/next?key=api-key").contains("\"ok\":true"))
            assertTrue(rawRequest(s, "POST", "/api/settings/ambient?key=api-key", "ambient=on").contains("\"ok\":true"))
            assertEquals(listOf("GET state {}", "POST action/next {}", "POST settings/ambient {ambient=on}"), calls.toList())
            assertEquals("the page is still served for the plain address", "page", rawRequest(s, "GET", "/?key=api-key").substringAfter("\r\n\r\n"))
        }
    }

    @Test fun aCrossOriginApiWriteIsRejectedAndWithoutAnApiTheRouteIsAJson404() {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        FrameRemote("api-key", { "page" }, ManagementTlsFixture.listener(), api = { _, _, _ -> calls.incrementAndGet(); 200 to "{}" }).use { s ->
            assertTrue(rawRequest(s, "POST", "/api/action/next?key=api-key", origin = "http://evil.example").startsWith("HTTP/1.1 403")); assertEquals(0, calls.get())
        }
        FrameRemote("api-key", { "page" }, ManagementTlsFixture.listener()).use { s ->
            val reply = rawRequest(s, "GET", "/api/state?key=api-key")
            assertTrue(reply.startsWith("HTTP/1.1 404")); assertTrue(reply.contains("application/json")); assertFalse(reply.contains("page"))
        }
    }

    @Test fun aMissingKeyAndAWrongKeyAreToldApart() {
        FrameRemote("the-key", { "page" }, ManagementTlsFixture.listener()).use { s ->
            val none = request(s, "/")
            val wrong = request(s, "/?key=nope")
            val empty = request(s, "/?key=")
            assertEquals(403, none.first); assertEquals(403, wrong.first); assertEquals(403, empty.first)
            assertTrue(none.second, none.second.contains("no key")); assertFalse(none.second.contains("the-key"))
            assertTrue(wrong.second, wrong.second.contains("does not match")); assertFalse(wrong.second.contains("the-key")); assertTrue(empty.second.contains("does not match"))
            assertEquals(200, request(s, "/?key=the-key").first)
        }
    }

    @Test fun theCertificateIsAPublicDownloadForAPhoneButNeedsTheKey() {
        val der = byteArrayOf(0x30, 0x03, 0x02, 0x01, 0x05)
        FrameRemote("cert-key", { "page" }, ManagementTlsFixture.listener(), certificate = { der }).use { s ->
            assertTrue(rawRequest(s, "GET", "/?cert=1").startsWith("HTTP/1.1 403")); assertTrue(rawRequest(s, "GET", "/?key=wrong&cert=1").startsWith("HTTP/1.1 403"))
            val ok = ManagementTlsFixture.connect(s.port).use { socket ->
                socket.soTimeout = 3000
                socket.getOutputStream().apply { write("GET /?key=cert-key&cert=1 HTTP/1.1\r\nHost: 127.0.0.1:${s.port}\r\nConnection: close\r\n\r\n".toByteArray()); flush() }
                socket.getInputStream().readBytes()
            }
            val text = String(ok, Charsets.ISO_8859_1)
            assertTrue(text.startsWith("HTTP/1.1 200")); assertTrue(text.contains("Content-Type: application/x-x509-ca-cert")); assertTrue(text.contains("filename=\"framerevive-controls.crt\""))
            assertArrayEquals(der, ok.copyOfRange(ok.size - der.size, ok.size))
        }
        FrameRemote("cert-key", { "page" }, ManagementTlsFixture.listener()).use { s -> assertTrue(rawRequest(s, "GET", "/?key=cert-key&cert=1").startsWith("HTTP/1.1 404")) }
    }

    @Test fun aRejectedRequestIsDescribedWithoutTheKeyOrAnyParameterValue() {
        val seen = java.util.concurrent.CopyOnWriteArrayList<String>()
        FrameRemote("the-secret-key", { "page" }, ManagementTlsFixture.listener(), onRejected = { seen += it }).use { s ->
            request(s, "/"); request(s, "/?key=nope&tab=albums"); request(s, "/api/state?key=")
            request(s, "/?key=the-secret-key")
            assertEquals(3, seen.size)
            assertTrue(seen[0], seen[0].startsWith("GET /, key missing"))
            assertTrue(seen[1], seen[1].contains("GET /?[key,tab], key wrong (length 4)")); assertFalse(seen[1].contains("nope")); assertFalse(seen[1].contains("albums"))
            assertTrue(seen[2], seen[2].contains("key wrong (length 0)"))
            assertFalse("the real key is never described", seen.any { it.contains("the-secret-key") })
        }
    }

    @Test fun aBrowsersIconRequestIsAnsweredWithoutTheKeyAndIsNotCountedAsRejected() {
        val seen = java.util.concurrent.CopyOnWriteArrayList<String>()
        FrameRemote("icon-key", { "page" }, ManagementTlsFixture.listener(), onRejected = { seen += it }).use { s ->
            assertEquals("without an icon the answer is empty", 204, request(s, "/favicon.ico").first)
            assertTrue("nothing was recorded", seen.isEmpty())
            assertEquals("everything else still needs the key", 403, request(s, "/other").first); assertEquals(1, seen.size)
        }
        val small = byteArrayOf(1, 2, 3); val big = byteArrayOf(4, 5, 6, 7)
        FrameRemote("icon-key", { "page" }, ManagementTlsFixture.listener(), icon = { name -> if (name == "icon-512.png") big else small }).use { s ->
            fun raw(path: String) = ManagementTlsFixture.connect(s.port).use { socket ->
                socket.soTimeout = 3000
                socket.getOutputStream().apply { write("GET $path HTTP/1.1\r\nHost: 127.0.0.1:${s.port}\r\nConnection: close\r\n\r\n".toByteArray()); flush() }
                socket.getInputStream().readBytes()
            }
            for (path in listOf("/favicon.ico", "/icon-192.png", "/apple-touch-icon.png")) {
                val reply = raw(path); assertTrue(path, String(reply, Charsets.ISO_8859_1).startsWith("HTTP/1.1 200")); assertTrue(String(reply, Charsets.ISO_8859_1).contains("Content-Type: image/png"))
                assertArrayEquals(path, small, reply.copyOfRange(reply.size - small.size, reply.size))
            }
            val large = raw("/icon-512.png"); assertArrayEquals(big, large.copyOfRange(large.size - big.size, large.size))
            assertTrue("only the logo is open: other paths need the key", String(raw("/icon-1024.png"), Charsets.ISO_8859_1).startsWith("HTTP/1.1 403"))
        }
    }

    @Test fun aPageLoadFromAnotherAppIsLetInButOtherCrossSiteRequestsAreNot() {
        val seen = java.util.concurrent.CopyOnWriteArrayList<String>()
        FrameRemote("scan-key", { "page" }, ManagementTlsFixture.listener(), image = { byteArrayOf(1) }, onRejected = { seen += it }).use { s ->
            fun get(path: String, vararg h: String) = rawRequest(s, "GET", path, extra = listOf("Sec-Fetch-Site: cross-site") + h)
            val scan = get("/?key=scan-key", "Sec-Fetch-Mode: navigate", "Sec-Fetch-Dest: document", "Sec-Fetch-User: ?1")
            assertTrue("a QR scanner's page load shows the page", scan.startsWith("HTTP/1.1 200")); assertTrue(scan.endsWith("page"))
            assertTrue("a script's request is refused", get("/api/state?key=scan-key", "Sec-Fetch-Mode: cors", "Sec-Fetch-Dest: empty").startsWith("HTTP/1.1 403"))
            assertTrue("an image from another site is refused", get("/?key=scan-key&image=current", "Sec-Fetch-Mode: no-cors", "Sec-Fetch-Dest: image").startsWith("HTTP/1.1 403"))
            assertTrue("a frame is refused", get("/?key=scan-key", "Sec-Fetch-Mode: navigate", "Sec-Fetch-Dest: iframe").startsWith("HTTP/1.1 403"))
            assertTrue("a form post from another site is refused", rawRequest(s, "POST", "/?key=scan-key", "action=next",
                extra = listOf("Sec-Fetch-Site: cross-site", "Sec-Fetch-Mode: navigate", "Sec-Fetch-Dest: document")).startsWith("HTTP/1.1 403"))
            assertTrue("the key is still needed", get("/", "Sec-Fetch-Mode: navigate", "Sec-Fetch-Dest: document").startsWith("HTTP/1.1 403"))
            assertTrue("a refusal says why", seen.any { it.contains("cross-site cors/empty") } && seen.any { it.contains("cross-site navigate/iframe") })
        }
    }
    @Test fun theLogDownloadsAsATextFileOnlyWithTheKey() {
        FrameRemote("log-key", { "page" }, ManagementTlsFixture.listener(), log = { "summary\n{\"seq\":1}\n" }).use { s ->
            val ok = rawRequest(s, "GET", "/?key=log-key&log=1")
            assertTrue(ok, ok.startsWith("HTTP/1.1 200")); assertTrue(ok, Regex("Content-Disposition: attachment; filename=\"framerevive-log-\\d{8}-\\d{6}\\.txt\"").containsMatchIn(ok)); assertTrue(ok.endsWith("{\"seq\":1}\n"))
            assertTrue(rawRequest(s, "GET", "/?log=1").startsWith("HTTP/1.1 403"))
        }
    }
}
