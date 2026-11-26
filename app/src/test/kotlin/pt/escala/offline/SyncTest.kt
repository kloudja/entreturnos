package pt.escala.offline

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.After
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.*
import java.net.*
import java.security.cert.Certificate
import java.time.YearMonth
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.*
import javax.net.ssl.HttpsURLConnection

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 34])
class SyncTest {
    private val context get() = ApplicationProvider.getApplicationContext<Application>()
    private val url = "https://example.sharepoint.com/shared?x=1"
    private val settings = Settings("Pessoa Exemplo", "Pessoa Exemplo", YearMonth.of(2032, 5))
    private fun bytes(i: Int = 1) = context.assets.open("demo-$i.xlsx").use { it.readBytes() }
    private fun seed() { (1..2).forEach { File(context.filesDir, "official-$it-synthetic.xlsx").writeBytes(bytes(it)) } }
    private fun input(i: Int) = JSONObject().put("name", "Pessoa Exemplo").put("sha256", "synthetic").put("downloadedAt", 123L)
        .put("combined", true).put("breaks", JSONObject().put("A", 0).put("B", 0)).put("times", JSONObject()).put("shareUrl", "$url&source=$i")
    private fun repo(fetch: OfficialDownloader) = LocalRepository(context, fetch, ::input)
    private fun meta(i: Int) = JSONObject(File(context.filesDir, "sync-$i.json").readText())
    private fun target() = File(context.cacheDir, "response.xlsx")
    // The DataStore delegate is shared by Robolectric sandboxes on the desktop.
    @After fun restoreRates() = runBlocking { Preferences(context).rates(1600, 1600) }

    @Test fun cleanInstallConfiguresOneSourceAndDownloadsItsFirstWorkbookWithoutASeed() = runBlocking {
        val link = "$url&source=1"
        val repository = LocalRepository(context, OfficialDownloader { address, file, validators ->
            assertEquals(link, address)
            assertNull(validators)
            file.writeBytes(bytes())
            Download(false, Validators(address, "v1"))
        })
        assertFalse(repository.hasOnlineSources())
        repository.configureSources(listOf(ScheduleSourceInput(link, settings.name1), ScheduleSourceInput()))
        assertEquals(settings.name1, PersonalInputs(context).defaults().name1)
        val before = repository.load(settings).sources.single()
        assertEquals("source-1", before.id)
        assertEquals(0L, before.cachedAt)
        assertNull(before.fetchError)
        repository.refresh(settings)

        val reopened = LocalRepository(context, OfficialDownloader { _, _, _ -> throw IOException() })
        assertEquals(listOf(link, ""), reopened.sourceLinks())
        val downloaded = reopened.load(settings).sources.single()
        assertNotNull(downloaded.confirmedAt)
        assertTrue(downloaded.result.shifts.isNotEmpty())
        assertTrue(downloaded.result.shifts.all { it.workedMinutes == null })
        reopened.refresh(settings)
        val offline = reopened.load(settings).sources.single()
        assertEquals("network", offline.fetchError)
        assertEquals(downloaded.result.shifts, offline.result.shifts)
    }

    @Test fun changingOneLinkDoesNotShowItsPreviousWorkbookOrDisplaceTheOtherSource() = runBlocking {
        val original = (1..2).map { ScheduleSourceInput("$url&source=$it", "Pessoa Exemplo") }
        val repository = LocalRepository(context, OfficialDownloader { address, file, _ ->
            file.writeBytes(bytes(if (address.endsWith("1")) 1 else 2))
            Download(false, Validators(address))
        })
        repository.configureSources(original)
        repository.refresh(settings)
        val previous = repository.load(settings)
        val invalid = original.toMutableList().apply { this[0] = this[0].copy(url = "https://example.sharepoint.com.invalid/file") }
        assertFalse(validScheduleSources(invalid))
        assertEquals(original.map { it.url }, repository.sourceLinks())
        val changed = listOf(original[0].copy(url = "$url&source=replacement"), original[1])
        repository.configureSources(changed)
        val snapshot = repository.load(settings)
        assertTrue(snapshot.sources[0].result.shifts.isEmpty())
        assertNull(snapshot.sources[0].confirmedAt)
        assertEquals(previous.sources[1], snapshot.sources[1])
    }

    private class Response(url: URL, val status: Int = 200, val body: ByteArray = byteArrayOf(),
        val headers: Map<String, String> = emptyMap(), val read: (() -> InputStream)? = null) : HttpsURLConnection(url) {
        @Volatile var disconnected = false
        val released = CountDownLatch(1)
        override fun connect() {}
        override fun disconnect() { disconnected = true; released.countDown() }
        override fun usingProxy() = false
        override fun getCipherSuite() = "test"
        override fun getLocalCertificates(): Array<Certificate>? = null
        override fun getServerCertificates(): Array<Certificate> = emptyArray()
        override fun getResponseCode() = status
        override fun getHeaderField(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, true) }?.value
        override fun getHeaderFields(): Map<String, List<String>> = headers.mapValues { listOf(it.value) }
        override fun getInputStream(): InputStream = read?.invoke() ?: body.inputStream()
    }

    @Test fun getOnlyAnonymousCookiesRedirectsAndFreshSessions() = runBlocking {
        val requests = mutableListOf<Response>()
        val client = HttpsOfficialDownloader(open = { address ->
            val response = if (address.path == "/shared") Response(address, 302, headers = mapOf("Location" to "/file", "Set-Cookie" to "access=anonymous; Path=/; Secure"))
                else Response(address, body = bytes(), headers = mapOf("ETag" to "v1"))
            requests += response; response
        })
        repeat(2) { client.fetch(url, target(), null) }
        assertEquals(4, requests.size)
        assertTrue(requests.all { it.requestMethod == "GET" && !it.doOutput && !it.instanceFollowRedirects && it.disconnected })
        assertTrue(requests[0].url.query.contains("download=1"))
        assertNull(requests[0].getRequestProperty("Cookie"))
        assertTrue(requests[1].getRequestProperty("Cookie").contains("access=anonymous"))
        assertNull(requests[2].getRequestProperty("Cookie"))
    }
    @Test fun httpHtmlSizeAndUnsafeRedirectsFailWithoutSuccess() = runBlocking {
        for (status in listOf(401, 403, 404, 500)) {
            try { HttpsOfficialDownloader(open = { Response(it, status) }).fetch(url, target(), null); fail() }
            catch (e: FetchFailure) { assertEquals("http$status", e.reason) }
        }
        val cases = listOf(
            "invalid" to HttpsOfficialDownloader(open = { Response(it, headers = mapOf("Content-Type" to "text/html")) }),
            "size" to HttpsOfficialDownloader(open = { Response(it, body = ByteArray(10)) }, maxBytes = 9),
            "size" to HttpsOfficialDownloader(open = { Response(it, headers = mapOf("Content-Length" to "100")) }, maxBytes = 9),
            "invalid" to HttpsOfficialDownloader(open = { Response(it, body = byteArrayOf(1), headers = mapOf("Content-Length" to "100")) }),
            "address" to HttpsOfficialDownloader(open = { Response(it, 302, headers = mapOf("Location" to "http://example.sharepoint.com/file")) }),
            "redirects" to HttpsOfficialDownloader(open = { Response(it, 302, headers = mapOf("Location" to "/loop")) }))
        for ((reason, client) in cases) {
            try { client.fetch(url, target(), null); fail(reason) } catch (e: FetchFailure) { assertEquals(reason, e.reason) }
        }
        try { HttpsOfficialDownloader().fetch("http://example.sharepoint.com/file", target(), null); fail() }
        catch (e: FetchFailure) { assertEquals("address", e.reason) }
    }
    @Test fun conditionalRequestsOnlyAtKnownFinalUrlAndReal304() = runBlocking {
        val seen = mutableListOf<Response>()
        val final = "https://example.sharepoint.com/file"
        val client = HttpsOfficialDownloader(open = { address ->
            Response(address, if (address.path == "/shared") 302 else 304, headers = if (address.path == "/shared") mapOf("Location" to "/file") else emptyMap()).also { seen += it }
        })
        assertTrue(client.fetch(url, target(), Validators(final, "v1", "yesterday")).unchanged)
        assertNull(seen.first().getRequestProperty("If-None-Match"))
        assertEquals("v1", seen.last().getRequestProperty("If-None-Match"))
        assertEquals("yesterday", seen.last().getRequestProperty("If-Modified-Since"))
        try { client.fetch(url, target(), null); fail() } catch (e: FetchFailure) { assertEquals("invalid304", e.reason) }
    }
    @Test fun timeoutAndCancellationDisconnectBlockedRead() = runBlocking {
        try { HttpsOfficialDownloader(open = { Response(it, read = { throw SocketTimeoutException() }) }).fetch(url, target(), null); fail() }
        catch (_: SocketTimeoutException) { }
        val entered = CountDownLatch(1)
        lateinit var response: Response
        val client = HttpsOfficialDownloader(open = { address ->
            Response(address, read = { object : InputStream() {
                override fun read(): Int { entered.countDown(); response.released.await(5, TimeUnit.SECONDS); throw IOException() }
            } }).also { response = it }
        })
        val job = launch(Dispatchers.Default) { client.fetch(url, target(), null) }
        assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
        withTimeout(2000) { job.cancelAndJoin() }
        assertTrue(response.disconnected)
    }
    @Test fun independentSourcesAndOfflinePreserveBytesTimestampsAndPreferences() = runBlocking {
        seed()
        val before = repo(OfficialDownloader { _, _, _ -> throw IOException() }).load(settings)
        val prefs = Preferences(context); prefs.names(settings.name1, settings.name2); prefs.rates(2050, 1750)
        val repository = repo(OfficialDownloader { address, file, _ ->
            if (address.endsWith("1")) throw FetchFailure("http403")
            file.writeBytes(bytes(2)); Download(false, Validators("https://example.sharepoint.com/file", "v1"))
        })
        repository.refresh(settings)
        val first = repository.load(settings)
        assertEquals(meta(1).toString(), "http403", first.sources[0].fetchError)
        assertNull(first.sources[0].confirmedAt)
        assertNotNull(first.sources[1].confirmedAt)
        assertEquals(before.sources[0].cachedAt, first.sources[0].cachedAt)
        assertEquals(before.shifts, first.shifts)
        val pointers = (1..2).map { meta(it).optString("file") }
        repo(OfficialDownloader { _, _, _ -> throw IOException() }).refresh(settings)
        val offline = repository.load(settings)
        assertEquals(first.sources.map { it.confirmedAt }, offline.sources.map { it.confirmedAt })
        assertEquals(first.sources.map { it.downloadedAt }, offline.sources.map { it.downloadedAt })
        assertEquals(pointers, (1..2).map { meta(it).optString("file") })
        assertEquals(first.shifts, offline.shifts)
        assertTrue(offline.sources.all { it.attemptedAt != null && it.fetchError == "network" })
        assertEquals(2050L, Preferences(context).flow.first().rate1Cents)
        assertEquals(1750L, Preferences(context).flow.first().rate2Cents)
        assertEquals(1, personalNotices(offline, settings.month, "source-1").size)
        assertTrue(personalNotices(offline, YearMonth.of(2000, 1)).isEmpty())
    }
    @Test fun invalidXlsxAnd304WithoutReadableCacheNeverPromote() = runBlocking {
        seed()
        val initial = repo(OfficialDownloader { _, _, _ -> throw IOException() }).load(settings)
        val malformed = ByteArrayOutputStream().also { output -> ZipOutputStream(output).use { zip ->
            for (name in listOf("[Content_Types].xml", "xl/workbook.xml")) { zip.putNextEntry(ZipEntry(name)); zip.write("<broken".toByteArray()); zip.closeEntry() }
        } }.toByteArray()
        for (body in listOf("<html>login</html>".toByteArray(), byteArrayOf(80, 75, 1, 2), malformed)) {
            val repository = repo(OfficialDownloader { _, file, _ -> file.writeBytes(body); Download(false, Validators(url)) })
            repository.refresh(settings)
            assertEquals(initial.shifts, repository.load(settings).shifts)
            assertTrue((1..2).all { !meta(it).has("file") && !meta(it).has("success") })
            assertTrue(context.cacheDir.listFiles().orEmpty().none { it.name.startsWith("incoming-") })
        }
        val unexpected = repo(OfficialDownloader { _, _, _ -> Download(true, Validators(url)) })
        unexpected.refresh(settings)
        assertTrue((1..2).map { meta(it) }.toString(), unexpected.load(settings).sources.all { it.fetchError == "invalid304" && it.confirmedAt == null })
    }
    @Test fun atomicStateFailureInOneSourceDoesNotStopOtherSource() = runBlocking {
        seed()
        // A directory at the pointer path makes atomic publication fail without touching the workbook.
        File(context.filesDir, "sync-1.json").mkdir()
        val repository = repo(OfficialDownloader { address, file, _ -> file.writeBytes(bytes(if (address.endsWith("1")) 1 else 2)); Download(false, Validators(url)) })
        repository.refresh(settings)
        val snapshot = repository.load(settings)
        assertEquals("storage", snapshot.sources[0].fetchError)
        assertNotNull(snapshot.sources[1].confirmedAt)
        assertTrue(snapshot.sources.all { it.result.shifts.isNotEmpty() })
        assertTrue(context.filesDir.listFiles().orEmpty().none { it.name.endsWith(".pending") })
    }
    @Test fun committedCopySurvivesRepositoryRestartAnd304KeepsOriginalCopyDate() = runBlocking {
        seed()
        val repository = repo(OfficialDownloader { address, file, _ -> file.writeBytes(bytes(if (address.endsWith("1")) 1 else 2)); Download(false, Validators(url, "v1")) })
        repository.refresh(settings)
        val first = repository.load(settings)
        val checks = mutableListOf<Validators?>()
        val restored = repo(OfficialDownloader { _, _, validators -> synchronized(checks) { checks += validators }; Download(true, validators ?: Validators(url)) })
        restored.refresh(settings)
        val second = restored.load(settings)
        assertEquals(2, checks.size)
        assertTrue(checks.all { it?.etag == "v1" })
        assertEquals(first.shifts, second.shifts)
        assertEquals(first.sources.map { it.cachedAt }, second.sources.map { it.cachedAt })
        assertEquals(first.sources.map { it.downloadedAt }, second.sources.map { it.downloadedAt })
        assertTrue(second.sources.zip(first.sources).all { (a, b) -> a.fetchError == null && a.confirmedAt!! >= b.confirmedAt!! })
        File(context.filesDir, meta(1).getString("file")).writeText("corrupt")
        restored.refresh(settings)
        assertEquals("invalid304", restored.load(settings).sources.first().fetchError)
        assertTrue(restored.load(settings).sources[1].result.shifts.isNotEmpty())
        // A full download repairs a corrupt file even when its content-addressed name already exists.
        repository.refresh(settings)
        assertEquals(first.shifts, repository.load(settings).shifts)
        assertTrue(repository.load(settings).sources.all { it.fetchError == null })
    }
    @Test fun newReadableWorkbookWithoutPersonReplacesOldShiftsWithPersonalWarning() = runBlocking {
        seed()
        fun anonymized(body: ByteArray): ByteArray {
            val output = ByteArrayOutputStream()
            ZipOutputStream(output).use { zip -> ZipInputStream(body.inputStream()).use { input ->
                while (true) {
                    val entry = input.nextEntry ?: break
                    zip.putNextEntry(ZipEntry(entry.name))
                    val content = input.readBytes()
                    zip.write(if (entry.name.endsWith(".xml")) content.toString(Charsets.UTF_8).replace("Pessoa Exemplo", "Outra Pessoa").toByteArray() else content)
                    zip.closeEntry()
                }
            } }
            return output.toByteArray()
        }
        val repository = repo(OfficialDownloader { address, file, _ -> file.writeBytes(anonymized(bytes(if (address.endsWith("1")) 1 else 2))); Download(false, Validators(url)) })
        repository.refresh(settings)
        val snapshot = repository.load(settings)
        assertTrue(snapshot.shifts.isEmpty())
        assertTrue((1..2).map { meta(it) }.toString(), snapshot.sources.all { it.confirmedAt != null && it.fetchError == null })
        assertTrue(personalNotices(snapshot, settings.month).any { it.message.contains("nome") })
    }
    @Test fun cancelledAttemptAndPendingFileCannotReplaceCache() = runBlocking {
        seed()
        val started = CompletableDeferred<Unit>()
        val repository = repo(OfficialDownloader { _, file, _ -> file.writeText("partial"); started.complete(Unit); awaitCancellation() })
        val before = repository.load(settings)
        val job = launch { repository.refresh(settings) }
        started.await(); job.cancelAndJoin()
        val after = repository.load(settings)
        assertEquals(before.shifts, after.shifts)
        assertTrue((1..2).map { meta(it) }.toString(), after.sources.filter { it.attemptedAt != null }.all { it.fetchError == "cancelled" && it.confirmedAt == null })
        assertTrue(context.cacheDir.listFiles().orEmpty().none { it.name.startsWith("incoming-") })
    }
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun openingFetchesOnceManualActionDeduplicatesAndPreferenceChangesDoNotFetch() = runBlocking {
        seed()
        val main = java.util.concurrent.Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val failReading = java.util.concurrent.atomic.AtomicBoolean()
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        val repository = LocalRepository(context, OfficialDownloader { address, file, _ ->
            if (calls.incrementAndGet() == 2) started.complete(Unit)
            finish.await()
            file.writeBytes(bytes(if (address.endsWith("1")) 1 else 2)); Download(false, Validators(url))
        }) { id ->
            if (failReading.get()) throw IOException("Test source unavailable")
            input(id)
        }
        val store = androidx.lifecycle.ViewModelStore()
        try {
            val prefs = Preferences(context)
            prefs.demo(DemoScenario.STANDARD)
            prefs.names(settings.name1, settings.name2); prefs.month(settings.month)
            val provider = androidx.lifecycle.ViewModelProvider(store, object : androidx.lifecycle.ViewModelProvider.Factory {
                override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T {
                    @Suppress("UNCHECKED_CAST")
                    return ScheduleViewModel(context, repository, prefs) as T
                }
            })
            val vm = withContext(main) { provider[ScheduleViewModel::class.java] }
            withTimeout(10000) { started.await() }
            withContext(main) { repeat(10) { vm.refresh() } }
            assertSame(vm, provider[ScheduleViewModel::class.java])
            assertEquals(2, calls.get())

            val cached = vm.state.value.snapshot
            assertNotNull(cached)
            vm.month(settings.month.plusMonths(1)).join()
            val changedMonth = withTimeout(10000) { vm.state.first { it.settings.month == settings.month.plusMonths(1) } }
            assertFalse(changedMonth.loading)
            assertEquals(cached?.shifts, changedMonth.snapshot?.shifts)
            vm.rates(1800, 1900).join()
            val changedRates = withTimeout(10000) { vm.state.first { it.settings.rate1Cents == 1800L } }
            assertFalse(changedRates.loading)
            assertEquals(cached?.shifts, changedRates.snapshot?.shifts)

            finish.complete(Unit)
            val reloaded = withTimeout(10000) { vm.state.first { current ->
                !current.loading && !current.refreshing && current.snapshot?.sources?.all { it.confirmedAt != null } == true
            } }
            assertNotSame(cached, reloaded.snapshot)
            assertEquals(1800L, reloaded.settings.rate1Cents)
            assertEquals(settings.month.plusMonths(1), reloaded.settings.month)
            assertEquals(2, calls.get())
            withContext(main) { vm.refresh() }
            withTimeout(10000) { while (calls.get() < 4) delay(10) }
            withTimeout(10000) { vm.state.first { !it.refreshing } }
            assertEquals(4, calls.get())

            failReading.set(true)
            withContext(main) { vm.refresh() }
            val offline = withTimeout(10000) { vm.state.first { it.error != null && !it.refreshing } }
            assertEquals(reloaded.snapshot?.shifts, offline.snapshot?.shifts)
            assertFalse(offline.loading)
            assertNotNull(offline.lastReadAt)
            assertFalse(calendarInput(offline, settings.month.atDay(7), null).available)

            failReading.set(false)
            vm.names("Pessoa sem correspondência", settings.name2).join()
            val refiltered = withTimeout(10000) { vm.state.first { !it.loading && it.settings.name1 == "Pessoa sem correspondência" } }
            assertNotSame(reloaded.snapshot, refiltered.snapshot)
            assertTrue(refiltered.snapshot!!.shifts.all { it.sourceId == "source-2" })
            assertTrue(refiltered.snapshot.shifts.isNotEmpty())
        } finally {
            withContext(main) { store.clear() }
            Dispatchers.resetMain()
            main.close()
            Preferences(context).names(settings.name1, settings.name2)
        }
    }
}
