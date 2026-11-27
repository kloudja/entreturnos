@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package pt.entreturnos.kmpproof

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSString
import platform.Foundation.precomposedStringWithCanonicalMapping
import platform.zlib.MAX_WBITS
import platform.zlib.ZLIB_VERSION
import platform.zlib.Z_NO_FLUSH
import platform.zlib.Z_OK
import platform.zlib.Z_STREAM_END
import platform.zlib.inflate
import platform.zlib.inflateEnd
import platform.zlib.inflateInit2_
import platform.zlib.z_stream

internal actual fun inflateRawDeflate(compressed: ByteArray, maxOutputBytes: Int): ByteArray {
    if (compressed.isEmpty()) return ByteArray(0)
    return memScoped {
        val stream = alloc<z_stream>()
        stream.zalloc = null
        stream.zfree = null
        stream.opaque = null
        val initStatus = inflateInit2_(
            strm = stream.ptr,
            windowBits = -MAX_WBITS,
            version = ZLIB_VERSION,
            stream_size = sizeOf<z_stream>().toInt(),
        )
        require(initStatus == Z_OK) { "XLSX_ZLIB_INIT_FAILED" }
        try {
            val out = mutableListOf<Byte>()
            val chunk = ByteArray(8192)
            compressed.usePinned { inPinned ->
                stream.next_in = inPinned.addressOf(0).reinterpret()
                stream.avail_in = compressed.size.toUInt()
                var status = Z_OK
                while (status != Z_STREAM_END) {
                    chunk.usePinned { outPinned ->
                        stream.next_out = outPinned.addressOf(0).reinterpret()
                        stream.avail_out = chunk.size.toUInt()
                        status = inflate(stream.ptr, Z_NO_FLUSH)
                        require(status == Z_OK || status == Z_STREAM_END) { "XLSX_CORRUPT_DEFLATE" }
                        val produced = chunk.size - stream.avail_out.toInt()
                        require(out.size + produced <= maxOutputBytes) { "XLSX_PART_LIMIT" }
                        for (i in 0 until produced) {
                            out += chunk[i]
                        }
                    }
                    if (status == Z_OK && stream.avail_in == 0u && stream.avail_out == chunk.size.toUInt()) {
                        error("XLSX_CORRUPT_DEFLATE")
                    }
                }
            }
            out.toByteArray()
        } finally {
            inflateEnd(stream.ptr)
        }
    }
}

@Suppress("CAST_NEVER_SUCCEEDS")
internal actual fun normalizeUnicodeNfc(value: String): String =
    (value as NSString).precomposedStringWithCanonicalMapping
