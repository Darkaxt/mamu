package app.morphe.manager.domain.repository

import android.app.Application
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import app.morphe.manager.data.redux.*
import app.morphe.manager.data.room.AppDatabase
import app.morphe.manager.di.*
import app.morphe.manager.domain.bundles.BundleUpdateResult
import app.morphe.manager.domain.bundles.JsonPatchBundle
import app.morphe.manager.domain.bundles.PatchBundleUpdater
import app.morphe.manager.domain.manager.AutoUpdates
import app.morphe.manager.domain.manager.PreferencesManager
import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Before
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkInfo
import java.io.File
import java.net.InetSocketAddress
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

/** Real repository, JSON metadata and HTTP transport against a loopback fixture only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, manifest = Config.NONE)
class SourceUpdateFailureIntegrationTest {
    private lateinit var koin: org.koin.core.Koin
    private lateinit var server: HttpServer
    private lateinit var directory: File
    private lateinit var repository: PatchBundleRepository
    private val metadataRequests = AtomicInteger()
    private val assetRequests = AtomicInteger()
    private var missingManifest = false
    private var holdManifest: CountDownLatch? = null
    private var incompleteBundle = false
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun setup() {
        koin = startKoin { androidContext(app); modules(httpModule, preferencesModule,
            repositoryModule, serviceModule, managerModule, databaseModule) }.koin
        repository = koin.get()
        directory = File(app.cacheDir, "source-update-fixture").apply { mkdirs() }
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/manifest.json") { exchange ->
            metadataRequests.incrementAndGet()
            holdManifest?.await()
            val body = if (missingManifest) "missing" else """{
                "download_url":"http://127.0.0.1:${server.address.port}/bundle.mpp",
                "created_at":"2026-11-15T15:14:23Z","description":"fixture","version":"v2"
            }"""
            val bytes = body.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(if (missingManifest) 404 else 200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.createContext("/bundle.mpp") { exchange ->
            assetRequests.incrementAndGet()
            if (incompleteBundle) {
                val bytes = java.io.ByteArrayOutputStream().also { out ->
                    java.util.zip.ZipOutputStream(out).use { it.putNextEntry(java.util.zip.ZipEntry("no-dex")); it.closeEntry() }
                }.toByteArray()
                exchange.sendResponseHeaders(200, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            } else {
                exchange.sendResponseHeaders(404, -1)
                exchange.close()
            }
        }
        server.start()
        val cm = app.getSystemService(ConnectivityManager::class.java)
        shadowOf(cm).setActiveNetworkInfo(ShadowNetworkInfo.newInstance(
            NetworkInfo.DetailedState.CONNECTED, ConnectivityManager.TYPE_WIFI, 0, true, true))
        // Deliberately metered: this keeps metadata-only checks out of catalogue discovery.
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork!!, NetworkCapabilities())
    }

    @Suppress("UNCHECKED_CAST")
    private fun store(): Store<PatchBundleRepository.BundleState> =
        PatchBundleRepository::class.java.getDeclaredField("store").run {
            isAccessible = true; get(repository) as Store<PatchBundleRepository.BundleState>
        }

    private suspend fun source(installed: Boolean = false): JsonPatchBundle {
        val source = JsonPatchBundle("Fixture", 22, null,
            Instant.parse("2026-11-15T15:14:23Z").toEpochMilli(), null,
            if (installed) "v2" else "v1", null, directory,
            "http://127.0.0.1:${server.address.port}/manifest.json", true, true, koin.get())
        if (installed) source.patchesJarFile.writeText("unchanged cached bundle bytes")
        store().dispatchAndAwait(object : Action<PatchBundleRepository.BundleState> {
            override suspend fun ActionContext.execute(current: PatchBundleRepository.BundleState) =
                PatchBundleRepository.BundleState.Ready(sources = persistentMapOf(22 to source))
        })
        @Suppress("UNCHECKED_CAST")
        val pending = PatchBundleUpdater::class.java.getDeclaredField("_pendingUpdates").run {
            isAccessible = true; get(updater()) as MutableStateFlow<Map<Int, String>>
        }
        pending.value = mapOf(22 to "v2")
        return source
    }

    private suspend fun update(source: JsonPatchBundle, allowDownload: Boolean) {
        repository.update(source, allowUnsafeNetwork = allowDownload)
        awaitUpdates()
    }

    private fun updater(): PatchBundleUpdater = PatchBundleRepository::class.java.getDeclaredField("updater").run {
        isAccessible = true; get(repository) as PatchBundleUpdater
    }

    private fun updateJob(): Job? = PatchBundleUpdater::class.java.getDeclaredField("job").run {
        isAccessible = true; get(updater()) as Job?
    }

    private suspend fun awaitUpdates() {
        // A store barrier proves the update request has started before joining its owned job.
        store().dispatchAndAwait(object : Action<PatchBundleRepository.BundleState> {
            override suspend fun ActionContext.execute(current: PatchBundleRepository.BundleState) = current
        })
        // A finished update may have started the one queued behind it
        while (true) (updateJob() ?: return).join()
    }

    /** The updates queued behind a running one used to bring the directory of a removed source back. */
    @Test fun a_removed_source_is_not_downloaded_by_the_update_queued_behind() = runBlocking {
        val release = CountDownLatch(1)
        holdManifest = release
        val source = source()
        try {
            repository.update(source, force = true, allowUnsafeNetwork = true)
            withTimeout(30_000) { while (metadataRequests.get() == 0) delay(10) }
            repository.update(source, force = true, allowUnsafeNetwork = true)
            store().dispatchAndAwait(object : Action<PatchBundleRepository.BundleState> {
                override suspend fun ActionContext.execute(current: PatchBundleRepository.BundleState) = current
            })
            repository.remove(source)
            awaitUpdates()
        } finally {
            release.countDown()
        }
        assertEquals(1, metadataRequests.get())
        assertTrue(updater().activeUids.value.isEmpty())
    }

    @After fun close() {
        val scope = PatchBundleRepository::class.java.getDeclaredField("scope").run {
            isAccessible = true; get(repository) as CoroutineScope
        }
        runBlocking { scope.coroutineContext[Job]?.cancelAndJoin() }
        server.stop(0)
        koin.get<HttpClient>().close()
        koin.get<AppDatabase>().close()
        stopKoin()
        directory.deleteRecursively()
    }

    @Test fun failed_asset_delivery_is_error_and_keeps_the_pending_version() = runBlocking {
        val source = source()
        update(source, allowDownload = true)
        assertEquals(BundleUpdateResult.Error, repository.bundleUpdateProgress.value?.result)
        assertEquals(mapOf(22 to "v2"), repository.pendingUpdates.value)
        assertNotNull(repository.metadataFetchErrors.value[22])
        assertTrue(assetRequests.get() > 0)
    }

    @Test fun metadata_only_failure_keeps_pending_and_cache() = runBlocking {
        missingManifest = true
        koin.get<PreferencesManager>().autoUpdates.update(AutoUpdates.WIFI_ONLY)
        val source = source(installed = true)
        val before = source.patchesJarFile.readBytes()
        update(source, allowDownload = false)
        assertEquals(BundleUpdateResult.Error, repository.bundleUpdateProgress.value?.result)
        assertEquals(mapOf(22 to "v2"), repository.pendingUpdates.value)
        assertContentEquals(before, source.patchesJarFile.readBytes())
        assertEquals(0, assetRequests.get())
    }

    @Test fun refused_download_withdraws_the_offer() = runBlocking {
        incompleteBundle = true
        update(source(), allowDownload = true)
        assertIs<app.morphe.manager.patcher.patch.PatchBundleIncompleteException>(repository.metadataFetchErrors.value[22])
        assertTrue(repository.pendingUpdates.value.isEmpty())
    }

    @Test fun metadata_only_check_keeps_a_refused_release_refused() = runBlocking {
        koin.get<PreferencesManager>().autoUpdates.update(AutoUpdates.WIFI_ONLY)
        val source = source()
        File(directory, "refused-release").writeText(
            listOf("v2|${source.fetchLatestReleaseInfo().createdAt}|", "incomplete", "no dex").joinToString("\n"))
        update(source, allowDownload = false)
        assertIs<app.morphe.manager.patcher.patch.PatchBundleIncompleteException>(repository.metadataFetchErrors.value[22])
        assertTrue(repository.pendingUpdates.value.isEmpty())
        assertEquals(0, assetRequests.get())
    }

    @Test fun failure_names_the_source_and_stays_until_dismissed() = runBlocking {
        update(source(), allowDownload = true)
        val shown = repository.bundleUpdateProgress.value
        assertEquals(BundleUpdateResult.Error, shown?.result)
        assertEquals(listOf("Fixture"), shown?.failedNames)
        // Longer than any timed result stays up
        delay(4_500)
        assertEquals(shown, repository.bundleUpdateProgress.value)
    }

    @Test fun a_source_that_keeps_failing_is_reported_once() = runBlocking {
        missingManifest = true
        koin.get<PreferencesManager>().autoUpdates.update(AutoUpdates.WIFI_ONLY)
        val source = source(installed = true)
        update(source, allowDownload = false)
        assertEquals(BundleUpdateResult.Error, repository.bundleUpdateProgress.value?.result)
        update(source, allowDownload = false)
        assertNotEquals(BundleUpdateResult.Error, repository.bundleUpdateProgress.value?.result)
        // Source management still marks it
        assertNotNull(repository.metadataFetchErrors.value[22])
        assertEquals(2, metadataRequests.get())
    }

    @Test fun current_check_clears_pending_keeps_cached_bytes() = runBlocking {
        val source = source(installed = true)
        val before = source.patchesJarFile.readBytes()
        update(source, allowDownload = true)
        assertEquals(BundleUpdateResult.NoUpdates, repository.bundleUpdateProgress.value?.result)
        assertTrue(repository.pendingUpdates.value.isEmpty())
        assertContentEquals(before, source.patchesJarFile.readBytes())
        assertEquals(0, assetRequests.get())
    }

    @Test fun disabling_launch_checks_skips_source_and_catalogue_requests() = runBlocking {
        source()
        koin.get<PreferencesManager>().autoUpdates.update(AutoUpdates.OFF)
        repository.updateCheck()
        assertEquals(0, metadataRequests.get())
        assertEquals(0, assetRequests.get())
        assertEquals(mapOf(22 to "v2"), repository.pendingUpdates.value)
    }
}
