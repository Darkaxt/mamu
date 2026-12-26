package app.morphe.manager.domain.bundles

import android.app.Application
import app.morphe.manager.data.room.AppDatabase
import app.morphe.manager.di.*
import app.morphe.manager.network.dto.ReleaseAsset
import app.morphe.patcher.currentPatcherVersion
import app.morphe.patcher.patch.PatchBundleManifest
import com.sun.net.httpserver.HttpServer
import io.ktor.client.HttpClient
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.android.ext.koin.androidContext
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.net.InetSocketAddress
import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import java.util.jar.Attributes
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn
import kotlin.test.*

/** A source update passes over a release built for a newer patcher than this app ships. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, manifest = Config.NONE)
class NewerPatcherUpdateTest {
    private lateinit var koin: org.koin.core.Koin
    private lateinit var server: HttpServer
    private lateinit var directory: File
    private val assetRequests = AtomicInteger()
    private var remotePatcher = "99.0.0"
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun setup() {
        koin = startKoin { androidContext(app); modules(httpModule, preferencesModule,
            repositoryModule, serviceModule, managerModule, databaseModule) }.koin
        directory = File(app.cacheDir, "newer-patcher-fixture").apply { deleteRecursively(); mkdirs() }
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/manifest.json") { exchange ->
            val bytes = """{
                "download_url":"http://127.0.0.1:${server.address.port}/bundle.mpp",
                "created_at":"2026-12-06T10:00:00Z","description":"fixture","version":"v3"
            }""".toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.createContext("/bundle.mpp") { exchange ->
            assetRequests.incrementAndGet()
            val bytes = bundle("v3", remotePatcher)
            exchange.sendResponseHeaders(200, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        server.start()
    }

    @After fun close() {
        server.stop(0)
        koin.get<HttpClient>().close()
        koin.get<AppDatabase>().close()
        stopKoin()
        directory.deleteRecursively()
    }

    private fun bundle(version: String, patcher: String): ByteArray {
        val manifest = Manifest().apply {
            mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
            mainAttributes.putValue("Name", "Fixture")
            mainAttributes.putValue("Version", version)
            mainAttributes.putValue("Patcher-Version", patcher)
        }
        // Installed bundles must carry a non-empty dex (PatchBundle.requireDex)
        return ByteArrayOutputStream().also { out ->
            JarOutputStream(out, manifest).use { jar ->
                jar.putNextEntry(JarEntry("classes.dex")); jar.write(byteArrayOf(1)); jar.closeEntry()
            }
        }.toByteArray()
    }

    private fun source(installed: Boolean): JsonPatchBundle {
        val source = JsonPatchBundle("Fixture", 31, null,
            Instant.parse("2026-11-01T10:00:00Z").toEpochMilli(), null,
            if (installed) "v2" else null, null, directory,
            "http://127.0.0.1:${server.address.port}/manifest.json", true, true, koin.get())
        if (installed) source.patchesJarFile.writeBytes(bundle("v2", currentPatcherVersion ?: "1.0.0"))
        return source
    }

    @Test fun installed_source_keeps_its_bundle_and_skips_the_release_afterwards() = runBlocking {
        val source = source(installed = true)
        val before = source.patchesJarFile.readBytes()

        assertNull(source.update())
        assertContentEquals(before, source.patchesJarFile.readBytes())
        assertFalse(source.requiresManagerUpdate)
        // The downloader may split one download into several requests
        val downloaded = assetRequests.get()
        assertTrue(downloaded > 0)
        assertTrue(source.needsNewerManager(source.fetchLatestReleaseInfo()))

        // Remembered: neither a plain nor a forced update downloads it again
        assertNull(source.update())
        assertNull(source.update(force = true))
        assertEquals(downloaded, assetRequests.get())
        assertContentEquals(before, source.patchesJarFile.readBytes())
    }

    @Test fun release_the_app_can_run_is_installed() = runBlocking {
        remotePatcher = currentPatcherVersion ?: "1.0.0"
        val source = source(installed = true)

        assertEquals("v3", source.update()?.versionSignature)
        // Jar entries carry their write time, so the manifest is compared rather than the bytes
        assertEquals("v3", PatchBundleManifest.of(source.patchesJarFile)?.version)
        assertFalse(source.needsNewerManager(source.fetchLatestReleaseInfo()))
    }

    /** The protected download itself, as the pull request lookup only reaches the real GitHub. */
    private suspend fun GitHubPullRequestBundle.downloads(info: ReleaseAsset, rejectNewerPatcher: Boolean) {
        val method = javaClass.declaredMethods.single { it.name == "download" && !it.isSynthetic }
        method.isAccessible = true
        suspendCoroutineUninterceptedOrReturn<Any?> { continuation ->
            try {
                method.invoke(this, info, null, rejectNewerPatcher, continuation)
            } catch (e: InvocationTargetException) {
                throw e.targetException
            }
        }
    }

    @Test fun pull_request_refresh_keeps_the_installed_bundle() = runBlocking {
        koin.get<app.morphe.manager.domain.manager.PreferencesManager>().gitHubPat.update("fixture")
        val info = source(installed = true).fetchLatestReleaseInfo()
        val source = GitHubPullRequestBundle("Fixture", 31, null, null, null, "v2", null, directory,
            "https://github.com/fixture/fixture/pull/1", true, true, koin.get())
        val before = source.patchesJarFile.readBytes()

        assertFailsWith<PatchBundleNeedsNewerPatcherException> { source.downloads(info, rejectNewerPatcher = true) }
        assertContentEquals(before, source.patchesJarFile.readBytes())
        // Adding a pull request takes its bundle as it is
        source.downloads(info, rejectNewerPatcher = false)
        assertEquals("v3", PatchBundleManifest.of(source.patchesJarFile)?.version)
    }

    @Test fun source_with_nothing_installed_still_takes_the_release() = runBlocking {
        val source = source(installed = false)

        assertEquals("v3", source.update()?.versionSignature)
        assertEquals("v3", PatchBundleManifest.of(source.patchesJarFile)?.version)
    }
}
