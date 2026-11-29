package com.framerevive.app

import io.nayuki.qrcodegen.QrCode

/** The same on-device QR encoder as the frame's own screen, drawn as an inline SVG for the controls page. Nothing leaves the frame. */
object QrSvg {
    private const val QUIET_ZONE = 4

    /** The code for [text] with a four-module quiet zone on a white square, so a phone can read it on the page's dark background. */
    fun svg(text: String): String {
        val qr = QrCode.encodeText(text, QrCode.Ecc.MEDIUM)
        val side = qr.size + 2 * QUIET_ZONE
        val path = StringBuilder()
        for (y in 0 until qr.size) for (x in 0 until qr.size) if (qr.getModule(x, y)) path.append("M${x + QUIET_ZONE},${y + QUIET_ZONE}h1v1h-1z")
        return "<svg class=\"qr\" xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 $side $side\" shape-rendering=\"crispEdges\" role=\"img\" " +
            "aria-label=\"QR code for the controls address\"><rect width=\"$side\" height=\"$side\" fill=\"#fff\"/><path d=\"$path\" fill=\"#000\"/></svg>"
    }
}
