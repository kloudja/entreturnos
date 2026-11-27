package pt.entreturnos.kmpproof

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProofControllerTest {
    @Test
    fun previewCancelWritesNothingThenConfirmPersistsAcrossColdRestart() {
        val store = InMemoryProofStore()
        val firstSession = ProofController(store = store, platformLabel = "Test")

        assertEquals(ProofTab.IMPORT, firstSession.state.value.tab)
        assertNull(firstSession.state.value.confirmed)
        assertNull(store.load())

        val sample = PickedScheduleFile(
            fileName = SyntheticKmpFixture.FILE_NAME,
            bytes = SyntheticKmpFixture.buildWorkbookBytes(),
        )

        // Stage candidate -> preview active, nothing persisted yet
        firstSession.stageFile(sample)
        assertNotNull(firstSession.state.value.candidate)
        assertNull(store.load())

        // Cancel preview -> candidate cleared, still nothing persisted
        firstSession.cancelPreview()
        assertNull(firstSession.state.value.candidate)
        assertNull(firstSession.state.value.confirmed)
        assertNull(store.load())

        // Stage again and confirm -> persisted & switched to Schedule tab
        firstSession.stageFile(sample)
        val previewDigest = firstSession.state.value.candidate!!.record.digest
        firstSession.confirmPreview()
        assertEquals(ProofTab.SCHEDULE, firstSession.state.value.tab)
        assertFalse(firstSession.state.value.restoredFromDisk)
        assertNotNull(store.load())
        assertEquals(6, firstSession.state.value.confirmed?.shifts?.size)
        assertEquals(3, firstSession.state.value.confirmed?.warnings?.size)

        // Corrupt file staged after confirmation must preserve confirmed data
        firstSession.stageFile(PickedScheduleFile("corrupt.xlsx", "invalid".encodeToByteArray()))
        assertNotNull(firstSession.state.value.errorMessage)
        assertEquals(6, firstSession.state.value.confirmed?.shifts?.size)

        // Cold restart -> new ProofController restores from local persistence
        val restartedSession = ProofController(store = store, platformLabel = "Test")
        assertEquals(ProofTab.SCHEDULE, restartedSession.state.value.tab)
        assertTrue(restartedSession.state.value.restoredFromDisk)
        val restored = restartedSession.state.value.confirmed
        assertNotNull(restored)
        assertEquals(SyntheticKmpFixture.FILE_NAME, restored.fileName)
        assertEquals(previewDigest, restored.digest)
        assertEquals(6, restored.shifts.size)
        assertEquals(1530L, restored.totalElapsedMinutes)
        assertEquals(1515L, restored.totalWorkedMinutes)
        assertEquals(3, restored.warnings.size)
    }
}
