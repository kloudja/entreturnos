package pt.entreturnos.kmpproof

internal const val ZIP_MAX_ENTRIES = 4096
internal const val ZIP_MAX_PART_BYTES = 8 * 1024 * 1024
internal const val ZIP_MAX_TOTAL_BYTES = 64 * 1024 * 1024

internal class BoundedZipArchive(
    private val raw: ByteArray,
    private val entries: Map<String, ZipEntryRecord>,
) {
    private var totalReadBytes = 0L

    fun contains(name: String): Boolean = name in entries

    fun readEntry(name: String): ByteArray {
        val entry = entries[name] ?: error("XLSX_MISSING_PART")
        require(entry.uncompressedSize in 0..ZIP_MAX_PART_BYTES) { "XLSX_PART_LIMIT" }
        val localOffset = entry.localHeaderOffset
        require(localOffset >= 0 && localOffset + 30 <= raw.size) { "XLSX_CORRUPT_ZIP" }
        require(readU32(raw, localOffset) == 0x04034b50L) { "XLSX_CORRUPT_ZIP" }
        val localNameLen = readU16(raw, localOffset + 26)
        val localExtraLen = readU16(raw, localOffset + 28)
        val dataStart = localOffset + 30 + localNameLen + localExtraLen
        val dataEnd = dataStart + entry.compressedSize
        require(dataStart >= 0 && dataEnd in dataStart..raw.size) { "XLSX_CORRUPT_ZIP" }
        val slice = raw.copyOfRange(dataStart, dataEnd)
        val bytes = when (entry.method) {
            0 -> {
                require(slice.size <= ZIP_MAX_PART_BYTES) { "XLSX_PART_LIMIT" }
                slice
            }
            8 -> inflateRawDeflate(slice, ZIP_MAX_PART_BYTES)
            else -> error("XLSX_UNSUPPORTED_COMPRESSION")
        }
        require(bytes.size <= ZIP_MAX_PART_BYTES) { "XLSX_PART_LIMIT" }
        if (entry.uncompressedSize > 0) {
            require(bytes.size == entry.uncompressedSize) { "XLSX_SIZE_MISMATCH" }
        }
        totalReadBytes += bytes.size
        require(totalReadBytes <= ZIP_MAX_TOTAL_BYTES) { "XLSX_TOTAL_LIMIT" }
        return bytes
    }

    companion object {
        fun open(bytes: ByteArray): BoundedZipArchive {
            require(bytes.size >= 22) { "XLSX_CORRUPT_ZIP" }
            val minEocdOffset = maxOf(0, bytes.size - 22 - 65535)
            var eocdOffset = -1
            for (pos in bytes.size - 22 downTo minEocdOffset) {
                if (readU32(bytes, pos) == 0x06054b50L) {
                    val commentLen = readU16(bytes, pos + 20)
                    if (pos + 22 + commentLen == bytes.size) {
                        eocdOffset = pos
                        break
                    }
                }
            }
            require(eocdOffset >= 0) { "XLSX_CORRUPT_ZIP" }
            val diskNo = readU16(bytes, eocdOffset + 4)
            val cdDisk = readU16(bytes, eocdOffset + 6)
            require(diskNo == 0 && cdDisk == 0) { "XLSX_UNSUPPORTED_MULTIDISK" }
            val entryCount = readU16(bytes, eocdOffset + 10)
            require(entryCount <= ZIP_MAX_ENTRIES) { "XLSX_ENTRY_LIMIT" }
            val cdSize = readU32(bytes, eocdOffset + 12)
            val cdOffset = readU32(bytes, eocdOffset + 16)
            require(cdOffset >= 0 && cdSize >= 0 && cdOffset + cdSize <= eocdOffset.toLong()) { "XLSX_CORRUPT_ZIP" }

            val entries = LinkedHashMap<String, ZipEntryRecord>(entryCount)
            var cursor = cdOffset.toInt()
            val cdEnd = (cdOffset + cdSize).toInt()
            repeat(entryCount) {
                require(cursor + 46 <= cdEnd) { "XLSX_CORRUPT_ZIP" }
                require(readU32(bytes, cursor) == 0x02014b50L) { "XLSX_CORRUPT_ZIP" }
                val flags = readU16(bytes, cursor + 8)
                require((flags and 0x01) == 0) { "XLSX_ENCRYPTED_ZIP" }
                val method = readU16(bytes, cursor + 10)
                val compSize = readU32(bytes, cursor + 20)
                val uncompSize = readU32(bytes, cursor + 24)
                val nameLen = readU16(bytes, cursor + 28)
                val extraLen = readU16(bytes, cursor + 30)
                val commentLen = readU16(bytes, cursor + 32)
                val localOffset = readU32(bytes, cursor + 42)
                require(cursor + 46 + nameLen + extraLen + commentLen <= cdEnd) { "XLSX_CORRUPT_ZIP" }
                require(compSize <= Int.MAX_VALUE && uncompSize <= ZIP_MAX_PART_BYTES && localOffset <= Int.MAX_VALUE) {
                    "XLSX_PART_LIMIT"
                }
                val name = bytes.decodeToString(cursor + 46, cursor + 46 + nameLen, throwOnInvalidSequence = true)
                require(!name.startsWith("/") && !name.contains("..")) { "XLSX_INVALID_ENTRY_NAME" }
                require(name !in entries) { "XLSX_DUPLICATE_ZIP_ENTRY" }
                entries[name] = ZipEntryRecord(
                    name = name,
                    method = method,
                    compressedSize = compSize.toInt(),
                    uncompressedSize = uncompSize.toInt(),
                    localHeaderOffset = localOffset.toInt(),
                )
                cursor += 46 + nameLen + extraLen + commentLen
            }
            return BoundedZipArchive(bytes, entries)
        }
    }
}

internal data class ZipEntryRecord(
    val name: String,
    val method: Int,
    val compressedSize: Int,
    val uncompressedSize: Int,
    val localHeaderOffset: Int,
)

private fun readU16(bytes: ByteArray, offset: Int): Int =
    (bytes[offset].toInt() and 0xff) or ((bytes[offset + 1].toInt() and 0xff) shl 8)

private fun readU32(bytes: ByteArray, offset: Int): Long =
    (bytes[offset].toLong() and 0xffL) or
        ((bytes[offset + 1].toLong() and 0xffL) shl 8) or
        ((bytes[offset + 2].toLong() and 0xffL) shl 16) or
        ((bytes[offset + 3].toLong() and 0xffL) shl 24)

private val CRC32_TABLE = IntArray(256) { n ->
    var c = n
    repeat(8) {
        c = if ((c and 1) != 0) (0xedb88320.toInt() xor (c ushr 1)) else (c ushr 1)
    }
    c
}

private fun crc32(bytes: ByteArray): Int {
    var crc = -1
    for (b in bytes) {
        crc = CRC32_TABLE[(crc xor b.toInt()) and 0xff] xor (crc ushr 8)
    }
    return crc.inv()
}

/** Deterministic pure-Kotlin STORED ZIP writer for cross-platform synthetic test fixtures. */
internal fun writeStoredZip(entries: List<Pair<String, ByteArray>>): ByteArray {
    val body = mutableListOf<Byte>()
    val central = mutableListOf<Byte>()

    fun MutableList<Byte>.putU16(v: Int) {
        add((v and 0xff).toByte())
        add(((v ushr 8) and 0xff).toByte())
    }

    fun MutableList<Byte>.putU32(v: Int) {
        add((v and 0xff).toByte())
        add(((v ushr 8) and 0xff).toByte())
        add(((v ushr 16) and 0xff).toByte())
        add(((v ushr 24) and 0xff).toByte())
    }

    fun MutableList<Byte>.putBytes(arr: ByteArray) {
        for (b in arr) add(b)
    }

    for ((name, data) in entries) {
        val nameBytes = name.encodeToByteArray()
        val crc = crc32(data)
        val localOffset = body.size

        body.putU32(0x04034b50)
        body.putU16(20) // version needed
        body.putU16(0x0800) // UTF-8 flag
        body.putU16(0) // STORED
        body.putU16(0) // mod time
        body.putU16(0) // mod date
        body.putU32(crc)
        body.putU32(data.size)
        body.putU32(data.size)
        body.putU16(nameBytes.size)
        body.putU16(0) // extra len
        body.putBytes(nameBytes)
        body.putBytes(data)

        central.putU32(0x02014b50)
        central.putU16(20) // version made by
        central.putU16(20) // version needed
        central.putU16(0x0800) // UTF-8 flag
        central.putU16(0) // STORED
        central.putU16(0)
        central.putU16(0)
        central.putU32(crc)
        central.putU32(data.size)
        central.putU32(data.size)
        central.putU16(nameBytes.size)
        central.putU16(0)
        central.putU16(0)
        central.putU16(0)
        central.putU16(0)
        central.putU32(0)
        central.putU32(localOffset)
        central.putBytes(nameBytes)
    }

    val cdOffset = body.size
    val cdSize = central.size
    val out = ArrayList<Byte>(body.size + central.size + 22)
    out.addAll(body)
    out.addAll(central)
    out.putU32(0x06054b50)
    out.putU16(0)
    out.putU16(0)
    out.putU16(entries.size)
    out.putU16(entries.size)
    out.putU32(cdSize)
    out.putU32(cdOffset)
    out.putU16(0)
    return out.toByteArray()
}
