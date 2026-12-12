package com.framerevive.app

import android.content.Context
import android.net.wifi.WifiManager
import java.net.*
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.Collections

private const val RETRY_MS = 2000L
private const val ANNOUNCE_MS = 30_000L
private const val MAX_SESSION_FAILURES = 3
private const val STATUS_ACTIVE = "Local hostname active; requires mDNS support on your network."
private const val STATUS_WAITING = "Local hostname waiting for a network address."
private const val STATUS_UNAVAILABLE = "Local hostname unavailable. Use the IP link or a router DHCP reservation."
private val GROUP: InetAddress = InetAddress.getByName("224.0.0.251")

/** The interface and address to answer from, or null when the frame has no usable Wi-Fi address. */
internal fun siteLocalV4(): Pair<NetworkInterface, Inet4Address>? {
    for (n in Collections.list(NetworkInterface.getNetworkInterfaces())) {
        if (!n.isUp || n.isLoopback) continue
        val address = Collections.list(n.inetAddresses).filterIsInstance<Inet4Address>()
            .firstOrNull { it.isSiteLocalAddress } ?: continue
        return n to address
    }
    return null
}

/** True when the serving socket must be torn down: never bound, bound to another address, or failing. */
internal fun sessionNeedsRebuild(announced: Inet4Address?, current: Inet4Address, failures: Int): Boolean =
    announced == null || announced != current || failures >= MAX_SESSION_FAILURES

/** Minimal IPv4 mDNS hostname responder. No management key is advertised. */
class FrameLocalName(context: Context, val hostname: String) : AutoCloseable {
    @Volatile var status = "Starting local hostname…"
        private set
    @Volatile private var closed = false
    @Volatile private var socket: MulticastSocket? = null
    private val lock = context.applicationContext.getSystemService(WifiManager::class.java)
        .createMulticastLock("FrameReviveLocalName").apply { setReferenceCounted(false) }

    // The binding is rebuilt whenever it stops matching the network, because a Wi-Fi reconnect drops the
    // multicast group and leaves a socket that looks open but answers nothing. Rebuilding is cheap and
    // keeps the name alive across sleep, roaming and DHCP changes without any platform network callback.
    private val worker = Thread({
        try {
            lock.acquire()
            var session: MulticastSocket? = null
            var announced: Inet4Address? = null
            var failures = 0
            var announcedAt = 0L
            while (!closed) {
                val current = siteLocalV4()
                if (current == null) {
                    session?.close(); session = null; announced = null; failures = 0
                    if (status != STATUS_WAITING) status = STATUS_WAITING
                    Thread.sleep(RETRY_MS); continue
                }
                val (network, address) = current
                if (sessionNeedsRebuild(announced, address, failures)) {
                    session?.close()
                    session = runCatching { listen(network) }.getOrNull()
                    announced = if (session == null) null else address
                    failures = 0
                    announcedAt = 0L // refresh client caches right after every bind
                }
                val serving = session
                if (serving == null) { status = STATUS_UNAVAILABLE; Thread.sleep(RETRY_MS); continue }
                if (status != STATUS_ACTIVE) status = STATUS_ACTIVE
                try {
                    val packet = DatagramPacket(ByteArray(1500), 1500)
                    serving.receive(packet)
                    val answer = MdnsHostname.answer(packet.data.copyOf(packet.length), hostname, address.address,
                        packet.port != 5353) ?: continue
                    val unicast = packet.port != 5353 || answer.second
                    serving.send(DatagramPacket(answer.first, answer.first.size,
                        if (unicast) packet.address else GROUP, if (unicast) packet.port else 5353))
                    failures = 0
                } catch (_: SocketTimeoutException) { }
                catch (_: IllegalArgumentException) { /* Ignore malformed multicast traffic. */ }
                catch (_: Exception) { failures++ } // a stale binding, not a dead responder
                val now = System.currentTimeMillis()
                if (now - announcedAt >= ANNOUNCE_MS) {
                    announcedAt = now
                    val bytes = runCatching { MdnsHostname.announce(hostname, address.address) }.getOrNull()
                    if (bytes != null) runCatching { serving.send(DatagramPacket(bytes, bytes.size, GROUP, 5353)) }
                }
            }
        } catch (_: Exception) {
            if (!closed) status = STATUS_UNAVAILABLE
        } finally {
            socket?.close()
            if (lock.isHeld) lock.release()
        }
    }, "FrameRevive-mDNS").apply { isDaemon = true; start() }

    private fun listen(network: NetworkInterface): MulticastSocket {
        val s = MulticastSocket(null).apply {
            reuseAddress = true; bind(InetSocketAddress(5353)); soTimeout = 1000
            timeToLive = 255; networkInterface = network
            joinGroup(InetSocketAddress(GROUP, 5353), network)
        }
        socket = s
        return s
    }

    override fun close() { closed = true; socket?.close(); worker.interrupt() }
}

/** Bounded parser kept separate so hostile/invalid LAN packets can be unit tested. */
object MdnsHostname {
    fun answer(query: ByteArray, hostname: String, address: ByteArray, legacy: Boolean = false): Pair<ByteArray, Boolean>? {
        if (query.size < 12 || address.size != 4) return null
        fun word(at: Int): Int { require(at >= 0 && at + 1 < query.size); return ((query[at].toInt() and 255) shl 8) or (query[at+1].toInt() and 255) }
        if (word(2) and 0xF800 != 0 || word(4) !in 1..20) return null
        var cursor = 12
        var match = false; var unicast = false
        try {
            repeat(word(4)) {
                val labels = ArrayList<String>(); var at = cursor; var end = -1; var hops = 0
                while (true) {
                    require(at in query.indices && ++hops < 128)
                    val length = query[at].toInt() and 255
                    if (length == 0) { if (end < 0) end = at + 1; break }
                    if (length and 0xC0 == 0xC0) {
                        require(at + 1 < query.size)
                        if (end < 0) end = at + 2
                        at = ((length and 63) shl 8) or (query[at+1].toInt() and 255)
                    } else {
                        require(length in 1..63 && at + 1 + length <= query.size)
                        labels.add(String(query, at + 1, length, Charsets.US_ASCII)); at += length + 1
                    }
                }
                cursor = end
                val type = word(cursor); val clazz = word(cursor+2); cursor += 4
                if (labels.joinToString(".").equals(hostname, true) && type in listOf(1, 255) && clazz and 0x7FFF == 1) {
                    match = true; unicast = unicast || clazz and 0x8000 != 0
                }
            }
        } catch (_: IllegalArgumentException) { return null }
        if (!match) return null
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeShort(if (legacy) word(0) else 0); out.writeShort(0x8400)
            out.writeShort(if (legacy) word(4) else 0); out.writeShort(1); out.writeShort(0); out.writeShort(0)
            if (legacy) out.write(query, 12, cursor - 12)
            record(out, hostname, address, if (legacy) 1 else 0x8001, if (legacy) 10 else 120)
        }
        return bytes.toByteArray() to unicast
    }

    /** Unsolicited answer with no question section, sent so client caches refresh without waiting to be asked. */
    fun announce(hostname: String, address: ByteArray): ByteArray? {
        if (address.size != 4) return null
        val bytes = ByteArrayOutputStream()
        try {
            DataOutputStream(bytes).use { out ->
                out.writeShort(0); out.writeShort(0x8400) // response, authoritative
                out.writeShort(0); out.writeShort(1); out.writeShort(0); out.writeShort(0)
                record(out, hostname, address, 0x8001, 120)
            }
        } catch (_: IllegalArgumentException) { return null }
        return bytes.toByteArray()
    }

    private fun record(out: DataOutputStream, hostname: String, address: ByteArray, clazz: Int, ttl: Int) {
        for (label in hostname.split('.')) { val b = label.toByteArray(Charsets.US_ASCII); require(b.size in 1..63); out.writeByte(b.size); out.write(b) }
        out.writeByte(0); out.writeShort(1); out.writeShort(clazz); out.writeInt(ttl); out.writeShort(4); out.write(address)
    }
}