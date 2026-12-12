package com.framerevive.app

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.Inet4Address
import java.net.InetAddress

class MdnsHostnameTest {
    private fun word(b: ByteArray, at: Int) = ((b[at].toInt() and 255) shl 8) or (b[at + 1].toInt() and 255)
    private fun intAt(b: ByteArray, at: Int) = ((b[at].toInt() and 255) shl 24) or ((b[at + 1].toInt() and 255) shl 16) or
        ((b[at + 2].toInt() and 255) shl 8) or (b[at + 3].toInt() and 255)
    private fun query(name: String, type: Int = 1, clazz: Int = 1): ByteArray {
        val bytes=ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeShort(123); out.writeShort(0); out.writeShort(1); repeat(3){out.writeShort(0)}
            name.split('.').forEach { out.writeByte(it.length);out.writeBytes(it) }
            out.writeByte(0);out.writeShort(type);out.writeShort(clazz)
        }
        return bytes.toByteArray()
    }
    private val ip=byteArrayOf(192.toByte(),168.toByte(),1,23)
    @Test fun answersOnlyOwnIpv4Name() {
        val result=MdnsHostname.answer(query("frame-test.local"),"frame-test.local",ip)!!
        assertFalse(result.second);assertArrayEquals(ip,result.first.takeLast(4).toByteArray())
        assertNull(MdnsHostname.answer(query("other.local"),"frame-test.local",ip))
        assertNull(MdnsHostname.answer(query("frame-test.local",28),"frame-test.local",ip))
    }
    @Test fun honorsUnicastAndLegacyQueryId() {
        assertTrue(MdnsHostname.answer(query("frame.local",clazz=0x8001),"frame.local",ip)!!.second)
        val response=MdnsHostname.answer(query("frame.local"),"frame.local",ip,true)!!.first
        assertEquals(123,response[1].toInt());assertEquals(1,response[5].toInt())
    }
    @Test fun ignoresResponsesTruncationAndPointerLoops() {
        val q=query("frame.local"); q[2]=0x84.toByte()
        assertNull(MdnsHostname.answer(q,"frame.local",ip))
        assertNull(MdnsHostname.answer(query("frame.local").copyOf(14),"frame.local",ip))
        val loop=query("frame.local");loop[12]=0xC0.toByte();loop[13]=12
        assertNull(MdnsHostname.answer(loop,"frame.local",ip))
    }
    @Test fun announcesOwnAddressWithCacheFlushAndNoQuestion() {
        val a=MdnsHostname.announce("frame.local",ip)!!
        assertEquals(0,word(a,0));assertEquals(0x8400,word(a,2))
        assertEquals(0,word(a,4));assertEquals(1,word(a,6))
        val tail=a.copyOfRange(a.size-12,a.size) // class, ttl, rdlength, rdata
        assertEquals(0x8001,word(tail,0)) // cache-flush replaces a stale client cache
        assertEquals(120,intAt(tail,2));assertEquals(4,word(tail,6))
        assertArrayEquals(ip,tail.copyOfRange(8,12))
    }
    @Test fun rejectsAnAnnouncementForAnOversizedAddress() {
        assertNull(MdnsHostname.announce("frame.local",byteArrayOf(1,2,3)))
    }
    @Test fun rebuildsWhenTheAddressMovesOrTheSocketKeepsFailing() {
        val a=InetAddress.getByName("192.168.1.58") as Inet4Address
        val b=InetAddress.getByName("192.168.1.59") as Inet4Address
        assertTrue(sessionNeedsRebuild(null,a,0))   // never bound
        assertTrue(sessionNeedsRebuild(a,b,0))      // address moved
        assertFalse(sessionNeedsRebuild(a,a,0))     // steady
        assertFalse(sessionNeedsRebuild(a,a,2))     // a few bad packets are not fatal
        assertTrue(sessionNeedsRebuild(a,a,3))      // a run of them rebuilds
    }
}
