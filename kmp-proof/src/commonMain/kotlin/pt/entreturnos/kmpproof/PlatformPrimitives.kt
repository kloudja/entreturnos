package pt.entreturnos.kmpproof

internal expect fun inflateRawDeflate(compressed: ByteArray, maxOutputBytes: Int): ByteArray

internal expect fun normalizeUnicodeNfc(value: String): String

data class PickedScheduleFile(
    val fileName: String,
    val bytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PickedScheduleFile) return false
        return fileName == other.fileName && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = 31 * fileName.hashCode() + bytes.contentHashCode()
}

interface ProofLocalStore {
    fun load(): String?
    fun save(payload: String)
    fun clear()
}

class InMemoryProofStore(initial: String? = null) : ProofLocalStore {
    private var value: String? = initial
    override fun load(): String? = value
    override fun save(payload: String) {
        value = payload
    }

    override fun clear() {
        value = null
    }
}
