package com.framerevive.app

import io.nayuki.qrcodegen.QrCode
import org.junit.Assert.*
import org.junit.Test

class QrSvgTest {
    @Test fun everyDarkModuleOfTheCodeIsDrawnInsideAFourModuleQuietZoneAndNothingElse() {
        val text = "https://framerevive-07f78c36.local:8765/?key=0123456789abcdef"
        val qr = QrCode.encodeText(text, QrCode.Ecc.MEDIUM)
        val svg = QrSvg.svg(text)
        val dark = (0 until qr.size).sumOf { y -> (0 until qr.size).count { x -> qr.getModule(x, y) } }
        assertEquals(dark, Regex("M\\d+,\\d+h1v1h-1z").findAll(svg).count())
        assertTrue(svg.contains("viewBox=\"0 0 ${qr.size + 8} ${qr.size + 8}\""))
        assertTrue("the top-left finder pattern starts after the quiet zone", svg.contains("M4,4h1v1h-1z"))
        assertFalse("nothing is drawn in the quiet zone", Regex("M[0-3],\\d+h").containsMatchIn(svg) || Regex("M\\d+,[0-3]h").containsMatchIn(svg))
        assertFalse(svg.contains(text))
    }
}
