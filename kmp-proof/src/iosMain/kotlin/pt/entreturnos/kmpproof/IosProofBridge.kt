@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlin.experimental.ExperimentalNativeApi::class)

package pt.entreturnos.kmpproof

import androidx.compose.ui.window.ComposeUIViewController
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSLog
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.NSUserDomainMask
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile
import platform.UIKit.UIViewController
import platform.posix.memcpy
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.setUnhandledExceptionHook

class IosFileProofStore(
    fileName: String = "kmp_proof_confirmed_v1.dat",
) : ProofLocalStore {
    private val filePath: String

    init {
        val dirs = NSSearchPathForDirectoriesInDomains(
            NSApplicationSupportDirectory,
            NSUserDomainMask,
            true,
        )
        val baseDir = (dirs.firstOrNull() as? String) ?: NSTemporaryDirectoryFallback()
        NSFileManager.defaultManager.createDirectoryAtPath(
            path = baseDir,
            withIntermediateDirectories = true,
            attributes = null,
            error = null,
        )
        filePath = "$baseDir/$fileName"
    }

    override fun load(): String? {
        if (!NSFileManager.defaultManager.fileExistsAtPath(filePath)) return null
        return NSString.stringWithContentsOfFile(filePath, encoding = NSUTF8StringEncoding, error = null)
    }

    @Suppress("CAST_NEVER_SUCCEEDS")
    override fun save(payload: String) {
        (payload as NSString).writeToFile(
            path = filePath,
            atomically = true,
            encoding = NSUTF8StringEncoding,
            error = null,
        )
    }

    override fun clear() {
        if (NSFileManager.defaultManager.fileExistsAtPath(filePath)) {
            NSFileManager.defaultManager.removeItemAtPath(filePath, error = null)
        }
    }
}

private fun NSTemporaryDirectoryFallback(): String =
    platform.Foundation.NSTemporaryDirectory()

class IosProofHostSession(
    private val onRequestPickFile: () -> Unit,
    private val onRequestLoadSynthetic: () -> Unit,
    resetStorageOnLaunch: Boolean = false,
) {
    init {
        setUnhandledExceptionHook { throwable ->
            NSLog("EntreTurnosProof UNHANDLED KOTLIN EXCEPTION: %@", throwable.stackTraceToString())
            throw throwable
        }
    }

    private val store = IosFileProofStore().also { if (resetStorageOnLaunch) it.clear() }
    val controller = ProofController(store = store, platformLabel = "iOS")

    fun createViewController(): UIViewController = ComposeUIViewController {
        EntreTurnosProofApp(
            controller = controller,
            onPickFile = onRequestPickFile,
            onLoadSynthetic = onRequestLoadSynthetic,
        )
    }

    fun deliverPickedFile(fileName: String, data: NSData) {
        val bytes = nsDataToByteArray(data)
        controller.stageFile(PickedScheduleFile(fileName = fileName, bytes = bytes))
    }

    fun reportPickerError(message: String) {
        controller.reportPickerError(message)
    }
}

private fun nsDataToByteArray(data: NSData): ByteArray {
    val size = data.length.toInt()
    if (size == 0) return ByteArray(0)
    val bytes = ByteArray(size)
    val src = data.bytes ?: return ByteArray(0)
    bytes.usePinned { pinned ->
        memcpy(pinned.addressOf(0), src, data.length)
    }
    return bytes
}
