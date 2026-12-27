/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 *
 * Original hard forked code:
 * https://github.com/Jman-Github/Universal-ReVanced-Manager/blob/597b3173a004f5a9aae54326046dd7fd4c5b7777/app/src/main/java/app/revanced/manager/domain/bundles/RemotePatchBundle.kt
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to Morphe contributions.
 */

package app.morphe.manager.domain.bundles

import app.morphe.manager.domain.manager.PreferencesManager
import app.morphe.manager.network.api.ReleaseAPI
import app.morphe.manager.network.dto.ReleaseAsset
import app.morphe.manager.network.service.AssetDownloader
import app.morphe.manager.network.service.HttpService
import app.morphe.manager.network.utils.getOrThrow
import app.morphe.manager.patcher.patch.PatchBundleIncompleteException
import app.morphe.manager.util.*
import app.morphe.patcher.currentPatcherVersion
import app.morphe.patcher.patch.compareVersions
import io.ktor.client.plugins.HttpTimeoutConfig
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.request.url
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.contentLength
import io.ktor.http.contentType
import io.ktor.utils.io.jvm.javaio.toInputStream
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.*
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipInputStream
import org.json.JSONObject

data class PatchBundleDownloadResult(
    val versionSignature: String,
    val assetCreatedAtMillis: Long?
)

internal fun installedPatchPublicationDay(record: String?, installedVersion: String?): String? = runCatching {
    if (record == null || installedVersion == null) return null
    val data = JSONObject(record)
    if (data.getString("version") != installedVersion) return null
    java.time.LocalDate.parse(data.getString("day")).toString()
}.getOrNull()

internal fun installedPatchPublicationTime(record: String?, installedVersion: String?): Long? {
    val day = installedPatchPublicationDay(record, installedVersion) ?: return null
    val date = java.time.LocalDate.parse(day)
    val exact = runCatching { JSONObject(record!!).getLong("publishedAt") }.getOrNull()
    return exact?.takeIf { java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneOffset.UTC).toLocalDate() == date }
        ?: date.atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
}

typealias PatchBundleDownloadProgress = (bytesRead: Long, bytesTotal: Long?) -> Unit

/** A source's changelog as its dialog shows it, see [RemotePatchBundle.fetchChangelog]. */
data class BundleChangelog(
    /** Newest first. */
    val entries: List<ChangelogEntry>,
    /** The release page of the newest of [entries]. */
    val latestPageUrl: String?
)

private val doubleBracketLinkRegex = Regex("""\[\[([^]]+)]\(([^)]+)\)]""")

private fun String.sanitizePatchChangelogMarkdown(): String =
    doubleBracketLinkRegex.replace(this) { match ->
        val label = match.groupValues[1]
        val link = match.groupValues[2]
        "[\\[$label\\]]($link)"
    }

/** What a remote bundle reaches its source with, handed to it by whoever builds the bundle. */
class RemoteBundleServices(
    val http: HttpService,
    val api: ReleaseAPI,
    val assetDownloader: AssetDownloader,
    val prefs: PreferencesManager
)

sealed class RemotePatchBundle(
    name: String,
    uid: Int,
    displayName: String?,
    createdAt: Long?,
    updatedAt: Long?,
    private val installedVersionSignatureInternal: String?,
    error: Throwable?,
    directory: File,
    val endpoint: String,
    val autoUpdate: Boolean,
    enabled: Boolean,
    protected val services: RemoteBundleServices,
) : PatchBundleSource(name, uid, displayName, createdAt, updatedAt, error, directory, enabled) {
    /** Explicit remote evidence, distinct from legacy createdAt which may be an import clock. */
    val installedPublicationDay: String? get() = runCatching {
        if (this is GitHubPullRequestBundle) return null // CI artifact creation is not a published release.
        if (!hasInstalled()) return null
        installedPatchPublicationDay(directory.resolve("publication.json").readText(Charsets.UTF_8), installedVersionSignatureInternal)
    }.getOrNull()

    val installedPublicationTime: Long? get() = runCatching {
        if (this is GitHubPullRequestBundle || !hasInstalled()) return null
        installedPatchPublicationTime(directory.resolve("publication.json").readText(Charsets.UTF_8), installedVersionSignatureInternal)
    }.getOrNull()

    private fun rememberInstalledPublication(info: ReleaseAsset) {
        val target = directory.resolve("publication.json")
        val staging = directory.resolve("publication.json.part")
        try {
            val day = info.createdAt.toLocalDate().toString()
            staging.writeText(JSONObject().put("version", info.version).put("day", day)
                .put("publishedAt", info.createdAt.toInstant(java.time.ZoneOffset.UTC).toEpochMilli()).toString(), Charsets.UTF_8)
            staging.moveOver(target)
        } catch (error: Exception) {
            android.util.Log.w("Morphe PatchPublication", "Patch publication date unavailable for source $uid", error)
        } finally { staging.delete() }
    }
    protected val http = services.http
    protected val api = services.api
    private val refusedReleaseFile = directory.resolve("refused-release")
    private val tooNewReleasesFile = directory.resolve("too-new-releases")

    override val patchSourceEntry: String get() = patchSourceEntryForEndpoint(endpoint)

    protected abstract suspend fun getLatestInfo(): ReleaseAsset

    /**
     * The release [update] falls back on when the latest one needs a newer patcher than this app
     * ships: the stable release of a source on its prerelease channel. Null when there is none.
     */
    protected open suspend fun getFallbackInfo(): ReleaseAsset? = null
    abstract fun copy(
        error: Throwable? = this.error,
        name: String = this.name,
        displayName: String? = this.displayName,
        createdAt: Long? = this.createdAt,
        updatedAt: Long? = this.updatedAt,
        autoUpdate: Boolean = this.autoUpdate,
        enabled: Boolean = this.enabled
    ): RemotePatchBundle

    override fun copy(
        error: Throwable?,
        name: String,
        displayName: String?,
        createdAt: Long?,
        updatedAt: Long?,
        enabled: Boolean
    ): RemotePatchBundle = copy(error, name, displayName, createdAt, updatedAt, this.autoUpdate, enabled)

    protected open suspend fun download(
        info: ReleaseAsset,
        onProgress: PatchBundleDownloadProgress? = null,
        rejectNewerPatcher: Boolean = false
    ) =
        withContext(Dispatchers.IO) {
            installPatchBundle(
                "Downloading patch bundle",
                publishedKey = info.publicKey,
                rejectNewerPatcher = rejectNewerPatcher
            ) { staging ->
                services.assetDownloader.downloadToFile(
                    downloadUrl = info.downloadUrl,
                    saveLocation = staging,
                    onProgress = onProgress
                )
            }
            rememberInstalledPublication(info)

            PatchBundleDownloadResult(
                versionSignature = info.version,
                assetCreatedAtMillis = info.createdAtMillis
            )
        }

    /**
     * [getLatestInfo] with the manifest page URL remembered, so [browsePageUrl] can use it without
     * a network request of its own.
     */
    private suspend fun latestInfo(): ReleaseAsset = getLatestInfo().also { asset ->
        asset.pageUrl?.let { pageUrls[uid] = it }
    }

    /**
     * Downloads the latest version regardless if there is a new update available.
     */
    suspend fun downloadLatest(onProgress: PatchBundleDownloadProgress? = null): PatchBundleDownloadResult =
        download(latestInfo(), onProgress)

    /**
     * Moves the source to the newest release this app can run. A release built for a newer
     * patcher than this app ships is skipped and remembered, so it is not downloaded again until
     * the app itself is updated: the [getFallbackInfo] release is taken in its place, or the
     * installed one stays. Only a source with nothing installed takes such a release, as it has
     * nothing better to offer.
     *
     * With [force] the release is downloaded even when it is the installed one, which repairs a
     * bundle that failed to load, but a release that needs a newer patcher is still passed over.
     *
     * @return The installed release, or null when the source stays as it is.
     */
    suspend fun update(
        onProgress: PatchBundleDownloadProgress? = null,
        force: Boolean = false
    ): PatchBundleDownloadResult? =
        withContext(Dispatchers.IO) {
            val latest = latestInfo()
            var fallbackFetched = false
            var candidate: ReleaseAsset? = latest
            while (candidate != null) {
                val info = candidate
                if (!force && isInstalledRelease(info)) {
                    if (!requiresManagerUpdate) {
                        // Backfill legacy installs from the same verified remote release, without a download.
                        rememberInstalledPublication(info)
                        return@withContext null
                    }
                } else if (!needsNewerManager(info)) {
                    try {
                        return@withContext downloadUnlessRefused(info, onProgress, rejectNewerPatcher = true)
                    } catch (_: PatchBundleNeedsNewerPatcherException) {
                        rememberTooNew(info)
                    }
                }
                candidate = if (fallbackFetched) null else {
                    fallbackFetched = true
                    fallbackInfoOrNull()?.takeUnless { it.version == info.version }
                }
            }

            if (hasInstalled()) null else downloadUnlessRefused(latest, onProgress)
        }

    private fun isInstalledRelease(info: ReleaseAsset): Boolean {
        val remoteCreatedAt = info.createdAtMillis
        return hasInstalled()
                && info.version == installedVersionSignatureInternal
                && (remoteCreatedAt == null || remoteCreatedAt == createdAt)
    }

    private suspend fun fallbackInfoOrNull(): ReleaseAsset? = try {
        getFallbackInfo()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        android.util.Log.w("Morphe PatchBundle", "Fallback release of source $uid unavailable", e)
        null
    }

    /** Key of [info] in [tooNewReleasesFile], which an app with another patcher reads afresh. */
    private fun tooNewKey(info: ReleaseAsset) =
        listOf(info.version, info.createdAt, currentPatcherVersion.orEmpty()).joinToString("|")

    /**
     * True when [info] is a release [update] found to need a newer patcher than this app ships.
     * Such a release is no update to offer, as [update] keeps the source where it is.
     */
    fun needsNewerManager(info: ReleaseAsset): Boolean = runCatching {
        tooNewReleasesFile.takeIf { it.exists() }?.readLines()?.contains(tooNewKey(info)) == true
    }.getOrDefault(false)

    private fun rememberTooNew(info: ReleaseAsset) {
        runCatching {
            // Only the latest of each channel matters, and none from an app with another patcher
            val suffix = "|" + currentPatcherVersion.orEmpty()
            val kept = tooNewReleasesFile.takeIf { it.exists() }?.readLines().orEmpty()
                .filter { it.endsWith(suffix) }
                .takeLast(MAX_TOO_NEW_RELEASES - 1)
            tooNewReleasesFile.writeText((kept + tooNewKey(info)).joinToString("\n"))
        }.onFailure {
            android.util.Log.w("Morphe PatchBundle", "Could not remember a too new release of source $uid", it)
        }
    }

    /**
     * [download], unless an earlier download refused the same release, for its signer or for
     * being incomplete, while the source trusted the same key as now, which would only download
     * it to refuse it again.
     */
    private suspend fun downloadUnlessRefused(
        info: ReleaseAsset,
        onProgress: PatchBundleDownloadProgress?,
        rejectNewerPatcher: Boolean = false
    ): PatchBundleDownloadResult {
        val release = refusalKey(info)
        knownRefusal(info)?.let { throw it }

        return try {
            download(info, onProgress, rejectNewerPatcher).also { refusedReleaseFile.delete() }
        } catch (e: PatchBundleSignerChangedException) {
            refuse(release, REFUSED_FOR_SIGNER, e.signer.orEmpty())
            throw e
        } catch (e: PatchBundleIncompleteException) {
            refuse(release, REFUSED_AS_INCOMPLETE, e.message.orEmpty())
            throw e
        }
    }

    private fun refusalKey(info: ReleaseAsset) =
        listOf(info.version, info.createdAt, readSigningKey().orEmpty()).joinToString("|")

    /**
     * The error [update] fails with for [info] without downloading it, as an earlier download
     * refused it, or null when it was not refused. Such a release is no update to offer.
     */
    fun knownRefusal(info: ReleaseAsset): Exception? {
        val refused = refusedReleaseFile.takeIf { it.exists() }?.readLines() ?: return null
        return if (refused.firstOrNull() == refusalKey(info)) refusalOf(refused) else null
    }

    private fun refuse(release: String, reason: String, detail: String) =
        refusedReleaseFile.writeText(listOf(release, reason, detail).joinToString("\n"))

    /** The error a release was refused with, as [refuse] wrote it, null for a reason not known here. */
    private fun refusalOf(lines: List<String>): Exception? {
        val detail = lines.getOrNull(2).orEmpty()
        return when (lines.getOrNull(1)) {
            REFUSED_FOR_SIGNER -> PatchBundleSignerChangedException(detail.ifEmpty { null })
            REFUSED_AS_INCOMPLETE -> PatchBundleIncompleteException(detail)
            else -> null
        }
    }

    suspend fun fetchLatestReleaseInfo(): ReleaseAsset {
        val key = "$uid|$endpoint"
        releaseInfoCache[key]?.let { return it }

        return latestInfo().also { releaseInfoCache[key] = it }
    }

    /**
     * Page URL declared by the manifest of the most recently fetched release, if any.
     */
    private val manifestPageUrl: String? get() = pageUrls[uid]

    /**
     * Where the "open in browser" action takes the user: the source itself, not a single release.
     *
     * Hosts other than a [CodeHost] have no known repository layout, so those fall back to the
     * page URL the manifest declares and finally to the endpoint, keeping self-hosted sources on
     * their own server instead of an unrelated repository.
     */
    open val browsePageUrl: String
        get() = repositoryUrl ?: manifestPageUrl ?: endpoint

    /** The repository of a source on a [CodeHost], which its release pages are found under. */
    open val repositoryUrl: String?
        get() = inferPageUrlFromEndpoint(endpoint)

    /**
     * Where the "report an issue" action takes the user: the repository's issues page.
     *
     * Follows the same order as [browsePageUrl] and appends the host's [CodeHost.issuesPath].
     * Other hosts have no known issues layout, so those land on the browse page instead of a
     * guessed path.
     */
    open val issuesPageUrl: String
        get() = inferIssuesUrlFromEndpoint(endpoint)
            ?: manifestPageUrl?.let(::inferIssuesUrlFromEndpoint)
            ?: browsePageUrl

    /**
     * The link this source reads as where it is typed: its repository when that expands to the same
     * bundle, as a link typed in short does, and its endpoint otherwise, such as for another branch.
     */
    val typedLink: String
        get() = inferPageUrlFromEndpoint(endpoint)
            ?.takeIf { runCatching { SourceUrl.normalizeBundleUrl(it) }.getOrNull() == endpoint }
            ?: endpoint

    /** Add-source link for this source, see [addSourceLinkForEndpoint]. */
    open val addSourceLink: String?
        get() = addSourceLinkForEndpoint(endpoint, name)

    /**
     * Shared cache logic for [fetchChangelogEntries] and its overrides.
     */
    protected suspend fun fetchAndCacheEntries(
        cacheKey: String,
        fetch: suspend () -> List<ChangelogEntry>
    ): List<ChangelogEntry> = entriesCache[cacheKey] ?: fetch().also { entriesCache[cacheKey] = it }

    /**
     * Fetches entries from CHANGELOG.md next to the bundle endpoint.
     * Results cached for [CHANGELOG_CACHE_TTL]; invalidate via [clearChangelogCache].
     */
    open suspend fun fetchChangelogEntries(): List<ChangelogEntry> {
        val changelogUrl = api.changelogUrlFromBundleEndpoint(endpoint) ?: return emptyList()
        return fetchAndCacheEntries("$uid|$changelogUrl") {
            api.fetchChangelogFromUrl(changelogUrl)
        }
    }

    /**
     * [fetchChangelogEntries] as the source's channel reads it. The stable changelog also keeps
     * the dev builds merged into each release, which the release itself already sums up.
     */
    suspend fun fetchChannelChangelogEntries(): List<ChangelogEntry> {
        val entries = fetchChangelogEntries()
        return if (usesPrerelease) entries else entries.filterNot { it.isPrerelease }
    }

    /**
     * Releases on the source's channel that an app patched with [version] has yet to get, see
     * [ChangelogParser.entriesSince]. The stable history a dev changelog stops short of is read
     * only when needed, and the dev entries alone stand in for it when it cannot be.
     */
    suspend fun fetchChangelogSince(version: String?): List<ChangelogEntry> {
        val entries = fetchChannelChangelogEntries()
        val stableHistory = if (usesPrerelease && ChangelogParser.stopsAbove(entries, version)) {
            try {
                fetchFullChangelogEntries()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
        } else emptyList()
        return ChangelogParser.entriesSince(entries, version, stableHistory)
    }

    /**
     * Full stable history from `main`, ignoring `stopAfterFirstStable`. Older history
     * consists of stable releases by definition, so we always fetch from `main`.
     * Cached separately from [fetchChangelogEntries] with the `|full` suffix.
     */
    open suspend fun fetchFullChangelogEntries(): List<ChangelogEntry> = emptyList()

    /**
     * What the changelog of this source shows, narrowed to [subject] with [generalChangesHeading]
     * over the bullets that name no app.
     *
     * Prerelease channel: entries from the last stable release onwards.
     * Stable: entries newer than the installed version, plus the installed version itself, with
     * no prerelease builds, as each release already sums up the builds that led to it.
     * A [sinceVersion] replaces both baselines with the caller's own, see [fetchChangelogSince].
     * Falls back to the latest release's own notes if CHANGELOG.md is unavailable.
     */
    suspend fun fetchChangelog(
        sinceVersion: String?,
        subject: ChangelogSubject?,
        generalChangesHeading: String
    ): BundleChangelog = withContext(Dispatchers.Default) {
        val shownEntries = if (sinceVersion != null) {
            // A caller's baseline asks what changed since it, not including it
            fetchChangelogSince(sinceVersion)
        } else {
            val allEntries = fetchChannelChangelogEntries()
            if (usesPrerelease) {
                // Prerelease: from the last stable release onwards
                val lastStable = allEntries.firstOrNull { !it.isPrerelease }
                if (lastStable != null)
                    ChangelogParser.entriesNewerThan(allEntries, lastStable.version) + lastStable
                else allEntries.take(30)
            } else {
                // Stable: from the installed version onwards
                val installed = installedVersionSignature
                ChangelogParser.entriesNewerThan(allEntries, installed) +
                        listOfNotNull(installed?.let { ChangelogParser.findVersion(allEntries, it) })
            }
        }
        val entries = ChangelogParser.entriesFor(shownEntries, subject, generalChangesHeading)
        if (entries.isNotEmpty() || subject != null) {
            BundleChangelog(
                entries = entries,
                latestPageUrl = entries.firstOrNull()?.version?.let { version ->
                    repositoryUrl?.let { releasePageUrl(it, version) }
                }
            )
        } else {
            val asset = fetchLatestReleaseInfo()
            BundleChangelog(
                entries = listOf(
                    ChangelogEntry(
                        version = asset.version,
                        date = null,
                        content = asset.description.sanitizePatchChangelogMarkdown()
                    )
                ),
                latestPageUrl = asset.pageUrl
            )
        }
    }

    /**
     * The releases before those [fetchChangelog] gave as [shown], narrowed as it narrows them.
     * History is the stable timeline, led on the prerelease channel by the dev builds of the
     * cycle under way, which only its own changelog lists. The stable one keeps every merged dev
     * build too, and those are left out.
     */
    suspend fun fetchOlderChangelog(
        shown: List<ChangelogEntry>,
        subject: ChangelogSubject?,
        generalChangesHeading: String
    ): List<ChangelogEntry> = withContext(Dispatchers.Default) {
        val shownVersions = shown.mapTo(HashSet()) { it.version.normalizeVersion() }
        val oldestShown = shown.lastOrNull()?.version
        val history = fetchChannelChangelogEntries().filter { it.isPrerelease } +
                fetchFullChangelogEntries().filterNot { it.isPrerelease }
        val older = history.filter {
            // Skip versions already shown above
            it.version.normalizeVersion() !in shownVersions
                    // A dev changelog lagging behind the stable one must not put newer
                    // releases under the earlier ones
                    && (oldestShown == null || !isNewerVersion(oldestShown, it.version))
        }
        ChangelogParser.entriesFor(older, subject, generalChangesHeading)
    }

    /** Drops every cached read for this source, so the next one goes to the network. */
    fun clearChangelogCache() {
        pageUrls.remove(uid)
        releaseInfoCache.remove("$uid|$endpoint")
        entriesCache.removeKeys { it.startsWith("$uid|") }
    }

    companion object {
        private const val REFUSED_FOR_SIGNER = "signer"
        private const val REFUSED_AS_INCOMPLETE = "incomplete"

        internal const val CHANGELOG_CACHE_TTL = 10 * 60 * 1000L
        private const val MAX_TOO_NEW_RELEASES = 4
        private val releaseInfoCache = TimedCache<String, ReleaseAsset>(CHANGELOG_CACHE_TTL)
        private val entriesCache = TimedCache<String, List<ChangelogEntry>>(CHANGELOG_CACHE_TTL)

        // Manifest page URLs by source uid, kept here because bundle instances are recreated on every reload
        private val pageUrls = ConcurrentHashMap<Int, String>()

        /**
         * Infer the repository page URL from various endpoint formats.
         * Returns null for hosts other than a [CodeHost], whose repository layout is unknown.
         */
        fun inferPageUrlFromEndpoint(endpoint: String): String? =
            SourceUrl.parse(endpoint)?.repositoryUrl

        /**
         * Add-source link for [endpoint], or null when it would add a different source. The link
         * carries only owner/repo, which expands to the root bundle file, so only that layout on
         * the stable or dev branch qualifies.
         */
        fun addSourceLinkForEndpoint(endpoint: String, name: String?): String? {
            val source = SourceUrl.parse(endpoint) ?: return null
            val branch = source.branch?.takeIf { it == BRANCH_STABLE || it == BRANCH_DEV } ?: return null
            val rootBundle = source.rawFileUrl(branch, DEFAULT_BUNDLE_FILE) ?: return null
            if ("https://${source.host}/${source.segments.joinToString("/")}" != rootBundle) return null

            return buildString {
                append("$MORPHE_WEBSITE_URL$ADD_SOURCE_PATH?${source.repositoryKey}")
                name?.takeIf { it.isNotBlank() }?.let {
                    append("&name=").append(URLEncoder.encode(it, "UTF-8").replace("+", "%20"))
                }
            }
        }

        /**
         * [PatchBundleSource.patchSourceEntry] of a remote source: the repository on a [CodeHost]
         * whatever the branch, file or pull request, otherwise the host and path. The
         * query and user info are left out, as they can hold a token.
         */
        fun patchSourceEntryForEndpoint(endpoint: String): String {
            val source = SourceUrl.parse(endpoint) ?: return "url=unknown"
            val entry = source.repositoryKey
                ?: ("url=" + (listOf(source.host) + source.segments).joinToString("/"))
            // Commas separate entries, and the API takes printable ASCII only
            return entry.replace(",", "%2C").filter { it in '!'..'~' }
                .take(MAX_PATCH_SOURCE_ENTRY_LENGTH)
        }

        /**
         * Issues page of the repository [url] points at, be it the repository page, a release or a
         * raw file. Returns null for hosts other than a [CodeHost], whose issues layout is unknown.
         */
        fun inferIssuesUrlFromEndpoint(url: String): String? = SourceUrl.parse(url)?.issuesUrl
    }

    val installedVersionSignature: String? get() = installedVersionSignatureInternal
}

class JsonPatchBundle(
    name: String,
    uid: Int,
    displayName: String?,
    createdAt: Long?,
    updatedAt: Long?,
    installedVersionSignature: String?,
    error: Throwable?,
    directory: File,
    endpoint: String,
    autoUpdate: Boolean,
    enabled: Boolean,
    services: RemoteBundleServices,
    val usePrerelease: Boolean = false,
) : RemotePatchBundle(name, uid, displayName, createdAt, updatedAt, installedVersionSignature, error, directory, endpoint, autoUpdate, enabled, services) {

    /**
     * The branch the endpoint URL currently points to.
     * Returns null if the URL uses refs/heads/... or is not a recognized format.
     */
    val endpointBranch: String? get() = SourceUrl.parse(endpoint)?.branch

    /**
     * Returns the raw file [url] points at on [targetBranch], or [url] unchanged when it names no
     * branch of a [CodeHost] repository, such as a `refs/heads/...` link, or no file.
     */
    private fun switchBranchInUrl(url: String, targetBranch: String): String =
        SourceUrl.parse(url)?.takeIf { it.branch != null }?.rawFileUrl(targetBranch) ?: url

    /**
     * The endpoint on [branch], see [switchBranchInUrl]. Only an endpoint on `BRANCH_STABLE` or
     * `BRANCH_DEV` follows the channel, one on any other branch was picked on purpose and stays.
     */
    private fun endpointOn(branch: String) =
        if (supportsPrerelease) switchBranchInUrl(endpoint, branch) else endpoint

    /** The endpoint for the current [usePrerelease] state, see [endpointOn]. */
    private val activeEndpoint get() = endpointOn(if (usePrerelease) BRANCH_DEV else BRANCH_STABLE)

    /** Returns true if this bundle supports prerelease toggling, see [Companion.supportsPrerelease]. */
    val supportsPrerelease: Boolean get() = supportsPrerelease(endpoint)

    /**
     * Fetches the latest release metadata for this bundle.
     *
     * When [usePrerelease] is enabled and [supportsPrerelease] is true, both the `BRANCH_DEV` and
     * `BRANCH_STABLE` JSON endpoints are fetched in parallel and the one with the
     * higher version is returned. This prevents missing a stable release when a third-party
     * source hasn't updated its `BRANCH_DEV` JSON after shipping a new stable build.
     *
     * When [usePrerelease] is disabled (or the endpoint does not support branch switching),
     * only the [activeEndpoint] is fetched.
     *
     * @throws IllegalStateException if both channels are unreachable.
     */
    override suspend fun getLatestInfo() = withContext(Dispatchers.IO) {
        val asset = if (usePrerelease && supportsPrerelease) {
            // Fetch both BRANCH_DEV and BRANCH_STABLE in parallel; return whichever has the newer version.
            // Needed because third-party devs sometimes don't update the BRANCH_DEV JSON when a new
            // stable release is tagged, so the dev channel would otherwise stay on an older
            // pre-release and the stable update would go unnoticed
            coroutineScope {
                val devDeferred = async {
                    runCatching { fetchManifest(endpointOn(BRANCH_DEV)) }.getOrNull()
                }
                val stableDeferred = async {
                    runCatching { fetchManifest(endpointOn(BRANCH_STABLE)) }.getOrNull()
                }
                val devAsset = devDeferred.await()
                val stableAsset = stableDeferred.await()
                when {
                    devAsset == null && stableAsset == null -> error("No release found for $name")
                    devAsset == null -> stableAsset!!
                    stableAsset == null -> devAsset
                    compareVersions(devAsset.version, stableAsset.version) >= 0 -> devAsset
                    else -> stableAsset
                }
            }
        } else {
            fetchManifest(activeEndpoint)
        }

        // If pageUrl is not set, try to infer it from the endpoint and add version tag
        if (asset.pageUrl == null) {
            val repoUrl = inferPageUrlFromEndpoint(endpoint)
            val inferredPageUrl = if (repoUrl != null && asset.version.isNotBlank()) {
                releasePageUrl(repoUrl, asset.version)
            } else {
                // Fallback to repository URL if version is missing
                repoUrl
            }
            asset.copy(pageUrl = inferredPageUrl)
        } else {
            asset
        }
    }

    private suspend fun fetchManifest(url: String) = api.rawFileRequest<ReleaseAsset>(url).getOrThrow()

    override suspend fun getFallbackInfo(): ReleaseAsset? =
        if (usePrerelease && supportsPrerelease) {
            withContext(Dispatchers.IO) { fetchManifest(endpointOn(BRANCH_STABLE)) }
        } else null

    override suspend fun fetchChangelogEntries(): List<ChangelogEntry> {
        val changelogUrl = api.changelogUrlFromBundleEndpoint(activeEndpoint) ?: return emptyList()
        return fetchAndCacheEntries("$uid|$changelogUrl") {
            api.fetchChangelogFromUrl(changelogUrl, stopAfterFirstStable = usePrerelease)
        }
    }

    override suspend fun fetchFullChangelogEntries(): List<ChangelogEntry> {
        val changelogUrl = api.changelogUrlFromBundleEndpoint(endpointOn(BRANCH_STABLE)) ?: return emptyList()
        return fetchAndCacheEntries("$uid|$changelogUrl|full") {
            api.fetchChangelogFromUrl(changelogUrl, stopAfterFirstStable = false)
        }
    }

    override fun copy(
        error: Throwable?,
        name: String,
        displayName: String?,
        createdAt: Long?,
        updatedAt: Long?,
        autoUpdate: Boolean,
        enabled: Boolean
    ) = JsonPatchBundle(
        name, uid, displayName, createdAt, updatedAt,
        installedVersionSignature, error, directory, endpoint, autoUpdate, enabled, services, usePrerelease,
    )

    fun copy(usePrerelease: Boolean) = JsonPatchBundle(
        name, uid, displayName, createdAt, updatedAt,
        installedVersionSignature, error, directory, endpoint, autoUpdate, enabled, services, usePrerelease,
    )

    companion object {
        /**
         * Whether a source reading [endpoint] can switch to prerelease. Only an endpoint that
         * explicitly points to the `BRANCH_STABLE` or `BRANCH_DEV` branch can.
         */
        fun supportsPrerelease(endpoint: String): Boolean =
            SourceUrl.parse(endpoint)?.branch.let { it == BRANCH_STABLE || it == BRANCH_DEV }
    }
}

class APIPatchBundle(
    name: String,
    uid: Int,
    displayName: String?,
    createdAt: Long?,
    updatedAt: Long?,
    installedVersionSignature: String?,
    error: Throwable?,
    directory: File,
    endpoint: String,
    autoUpdate: Boolean,
    enabled: Boolean,
    services: RemoteBundleServices,
    val usePrerelease: Boolean = false,
) : RemotePatchBundle(name, uid, displayName, createdAt, updatedAt, installedVersionSignature, error, directory, endpoint, autoUpdate, enabled, services) {
    override suspend fun getLatestInfo() = api.getPatchesUpdate(usePrerelease).getOrThrow()
        .let { it.copy(publicKey = it.publicKey ?: SOURCE_SIGNING_KEY) }

    override suspend fun getFallbackInfo(): ReleaseAsset? =
        if (usePrerelease) {
            api.getPatchesUpdate(false).getOrThrow()
                .let { it.copy(publicKey = it.publicKey ?: SOURCE_SIGNING_KEY) }
        } else null

    // The endpoint is the API identifier rather than a browsable URL
    override val repositoryUrl: String get() = SOURCE_REPO_URL

    override val issuesPageUrl: String get() = "$SOURCE_REPO_URL/issues"

    // Every install already has the default source
    override val addSourceLink: String? get() = null

    override val patchSourceEntry: String get() = patchSourceEntryForEndpoint(SOURCE_REPO_URL)

    override suspend fun fetchChangelogEntries(): List<ChangelogEntry> {
        val branch = if (usePrerelease) BRANCH_DEV else BRANCH_STABLE
        return fetchAndCacheEntries("$uid|$branch") {
            api.fetchPatchesChangelog(branch, stopAfterFirstStable = usePrerelease)
        }
    }

    override suspend fun fetchFullChangelogEntries(): List<ChangelogEntry> =
        fetchAndCacheEntries("$uid|$BRANCH_STABLE|full") {
            api.fetchPatchesChangelog(BRANCH_STABLE, stopAfterFirstStable = false)
        }

    override fun copy(
        error: Throwable?,
        name: String,
        displayName: String?,
        createdAt: Long?,
        updatedAt: Long?,
        autoUpdate: Boolean,
        enabled: Boolean
    ) = APIPatchBundle(
        name, uid, displayName, createdAt, updatedAt,
        installedVersionSignature, error, directory, endpoint, autoUpdate, enabled, services, usePrerelease,
    )

    fun copy(usePrerelease: Boolean) = APIPatchBundle(
        name, uid, displayName, createdAt, updatedAt,
        installedVersionSignature, error, directory, endpoint, autoUpdate, enabled, services, usePrerelease,
    )
}

class GitHubPullRequestBundle(
    name: String,
    uid: Int,
    displayName: String?,
    createdAt: Long?,
    updatedAt: Long?,
    installedVersionSignature: String?,
    error: Throwable?,
    directory: File,
    endpoint: String,
    autoUpdate: Boolean,
    enabled: Boolean,
    services: RemoteBundleServices
) : RemotePatchBundle(name, uid, displayName, createdAt, updatedAt, installedVersionSignature, error, directory, endpoint, autoUpdate, enabled, services) {

    override suspend fun getLatestInfo() = withContext(Dispatchers.IO) {
        val [owner, repo, prNumber] = endpoint.split("/").let { parts ->
            Triple(parts[3], parts[4], parts[6])
        }

        api.getAssetFromPullRequest(owner, repo, prNumber)
    }

    // A pull request is picked on purpose, so adding one takes its bundle whatever patcher it needs.
    // A refresh does not, as it would replace a bundle that works
    override suspend fun download(
        info: ReleaseAsset,
        onProgress: PatchBundleDownloadProgress?,
        rejectNewerPatcher: Boolean
    ) = withContext(Dispatchers.IO) {
        val gitHubPat = services.prefs.gitHubPat.get().also {
            if (it.isBlank()) throw RuntimeException("PAT is required")
        }

        installPatchBundle("Downloading patch bundle", rejectNewerPatcher = rejectNewerPatcher) { staging ->
            with(http.http) {
                prepareGet {
                    url(info.downloadUrl)
                    header("Authorization", "Bearer $gitHubPat")
                    // The client's request timeout covers the whole body, which a large bundle on a
                    // slow link outlasts while bytes are still arriving. The socket timeout still
                    // ends a stalled connection.
                    timeout { requestTimeoutMillis = HttpTimeoutConfig.INFINITE_TIMEOUT_MS }
                }.execute { httpResponse ->
                    val contentType = httpResponse.contentType()?.toString() ?: ""
                    val contentLength = httpResponse.contentLength()
                    val archiveSize = contentLength?.takeIf { it > 0 }

                    // GitHub Actions artifacts can be either:
                    //  - a zip archive (default): Content-Type application/zip or octet-stream with zip magic bytes
                    //  - a raw .mpp file (when compression is disabled in the workflow)
                    val isZip = contentType.contains("zip", ignoreCase = true)
                            || info.downloadUrl.endsWith(".zip", ignoreCase = true)

                    staging.outputStream().use { patchOutput ->
                        if (isZip) {
                            ZipInputStream(httpResponse.bodyAsChannel().toInputStream()).use { zis ->
                                // Use larger buffer for faster I/O (512 KB)
                                val buffer = ByteArray(512 * 1024)
                                val progress = ThrottledDownloadProgress(onProgress)
                                var extractedTotal: Long? = null

                                var entry = zis.nextEntry
                                while (entry != null) {
                                    if (!entry.isDirectory && entry.name.endsWith(".$MPP_EXTENSION")) {
                                        extractedTotal = entry.size.takeIf { it > 0 }

                                        while (true) {
                                            val read = zis.read(buffer)
                                            if (read == -1) break
                                            patchOutput.write(buffer, 0, read)
                                            // The extracted size, once known, is the real total
                                            progress.copied(read, extractedTotal ?: archiveSize)
                                        }
                                        break
                                    }
                                    zis.closeEntry()
                                    entry = zis.nextEntry
                                }

                                if (progress.bytes <= 0L) {
                                    throw IOException("No .mpp file found in the PR artifact")
                                }
                                progress.finished(extractedTotal ?: archiveSize)
                            }
                        } else {
                            // Raw .mpp artifact - stream directly without unzipping
                            val buffer = ByteArray(512 * 1024)
                            val channel = httpResponse.bodyAsChannel()
                            val progress = ThrottledDownloadProgress(onProgress)

                            while (!channel.isClosedForRead) {
                                val read = channel.readAvailable(buffer)
                                if (read <= 0) continue
                                patchOutput.write(buffer, 0, read)
                                progress.copied(read, archiveSize)
                            }

                            if (progress.bytes <= 0L) {
                                throw IOException("Empty .mpp artifact received from PR")
                            }
                            progress.finished(archiveSize)
                        }
                    }
                }
            }
        }

        PatchBundleDownloadResult(
            versionSignature = info.version,
            assetCreatedAtMillis = info.createdAtMillis
        )
    }

    override fun copy(
        error: Throwable?,
        name: String,
        displayName: String?,
        createdAt: Long?,
        updatedAt: Long?,
        autoUpdate: Boolean,
        enabled: Boolean
    ) = GitHubPullRequestBundle(
        name,
        uid,
        displayName,
        createdAt,
        updatedAt,
        installedVersionSignature,
        error,
        directory,
        endpoint,
        autoUpdate,
        enabled,
        services
    )
}

/**
 * Bytes copied by a download, reported at most every 256 KB or 500 ms so a fast link does not
 * flood the UI, and once more when the copy ends.
 */
private class ThrottledDownloadProgress(private val onProgress: PatchBundleDownloadProgress?) {
    var bytes = 0L
        private set
    private var reportedBytes = 0L
    private var reportedAt = 0L

    fun copied(read: Int, total: Long?) {
        bytes += read
        val now = System.currentTimeMillis()
        if (bytes - reportedBytes >= 256 * 1024 || now - reportedAt >= 500) {
            reportedBytes = bytes
            reportedAt = now
            onProgress?.invoke(bytes, total)
        }
    }

    /** The final report, which falls back to the bytes copied when the size was never known. */
    fun finished(total: Long?) {
        onProgress?.invoke(bytes, total ?: bytes)
    }
}
