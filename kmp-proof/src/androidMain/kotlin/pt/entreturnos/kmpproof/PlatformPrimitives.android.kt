package pt.entreturnos.kmpproof

import java.io.ByteArrayOutputStream
import java.text.Normalizer
import java.util.zip.Inflater

internal actual fun inflateRawDeflate(compressed: ByteArray, maxOutputBytes: Int): ByteArray {
    val inflater = Inflater(true)
    try {
        inflater.setInput(compressed)
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (!inflater.finished()) {
            val count = inflater.inflate(buffer)
            if (count == 0) {
                if (inflater.needsInput() || inflater.needsDictionary()) break
            } else {
                require(out.size() + count <= maxOutputBytes) { "XLSX_PART_LIMIT" }
                out.write(buffer, 0, count)
            }
        }
        require(inflater.finished()) { "XLSX_CORRUPT_DEFLATE" }
        return out.toByteArray()
    } finally {
        inflater.end()
    }
}

internal actual fun normalizeUnicodeNfc(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFC)
