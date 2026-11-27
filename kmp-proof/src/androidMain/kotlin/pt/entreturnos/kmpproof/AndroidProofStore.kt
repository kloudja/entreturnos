package pt.entreturnos.kmpproof

import java.io.File

class AndroidFileProofStore(directory: File) : ProofLocalStore {
    private val target = File(directory, "kmp_proof_confirmed_v1.dat")
    private val temp = File(directory, "kmp_proof_confirmed_v1.tmp")

    override fun load(): String? = if (target.isFile) target.readText(Charsets.UTF_8) else null

    override fun save(payload: String) {
        target.parentFile?.mkdirs()
        temp.writeText(payload, Charsets.UTF_8)
        if (!temp.renameTo(target)) {
            target.writeText(payload, Charsets.UTF_8)
            temp.delete()
        }
    }

    override fun clear() {
        target.delete()
        temp.delete()
    }
}
