package io.github.wellnoted.batchwise.server.auth

import io.nayuki.qrcodegen.QrCode

/** Renders QR codes for terminals and web pages. */
object QrText {
    /**
     * Two QR rows per text line using half-block characters, with a quiet
     * zone. Dark modules print as blocks, so it scans best in a dark-on-light
     * terminal; pass [invert] for light-on-dark themes.
     */
    fun terminal(text: String, invert: Boolean = false): String {
        val qr = QrCode.encodeText(text, QrCode.Ecc.MEDIUM)
        val border = 2
        fun dark(x: Int, y: Int) = x in 0 until qr.size && y in 0 until qr.size && qr.getModule(x, y) != invert
        val sb = StringBuilder()
        var y = -border
        while (y < qr.size + border) {
            for (x in -border until qr.size + border) {
                val top = dark(x, y)
                val bottom = dark(x, y + 1)
                sb.append(
                    when {
                        top && bottom -> '█'
                        top -> '▀'
                        bottom -> '▄'
                        else -> ' '
                    },
                )
            }
            sb.append('\n')
            y += 2
        }
        return sb.toString()
    }

    /** Plain ASCII, two characters per module, for consoles that can't show Unicode blocks. */
    fun ascii(text: String, invert: Boolean = false): String {
        val qr = QrCode.encodeText(text, QrCode.Ecc.MEDIUM)
        val border = 2
        val sb = StringBuilder()
        for (y in -border until qr.size + border) {
            for (x in -border until qr.size + border) {
                val dark = x in 0 until qr.size && y in 0 until qr.size && qr.getModule(x, y) != invert
                sb.append(if (dark) "##" else "  ")
            }
            sb.append('\n')
        }
        return sb.toString()
    }

    /** A standalone SVG, for showing the QR on a web page or in the app. */
    fun svg(text: String, moduleSize: Int = 8): String {
        val qr = QrCode.encodeText(text, QrCode.Ecc.MEDIUM)
        val border = 4
        val dim = (qr.size + border * 2) * moduleSize
        val path = StringBuilder()
        for (y in 0 until qr.size) for (x in 0 until qr.size) {
            if (qr.getModule(x, y)) path.append("M${(x + border) * moduleSize},${(y + border) * moduleSize}h${moduleSize}v${moduleSize}h-${moduleSize}z")
        }
        return """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 $dim $dim" width="$dim" height="$dim">""" +
            """<rect width="100%" height="100%" fill="#fff"/><path d="$path" fill="#000"/></svg>"""
    }
}
