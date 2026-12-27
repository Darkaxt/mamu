/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.domain.bundles

import android.util.Log
import androidx.annotation.StringRes
import app.morphe.manager.R
import app.morphe.manager.data.platform.NetworkInfo
import app.morphe.manager.domain.manager.PreferencesManager
import app.morphe.manager.domain.repository.BlocklistRepository
import app.morphe.manager.network.utils.APIError
import app.morphe.manager.patcher.patch.PatchBundleIncompleteException
import app.morphe.manager.util.*
import io.ktor.client.plugins.ResponseException
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.seconds

/**
 * Brings the remote sources up to date. One pass runs at a time, as two updates of a source share
 * its staging file, and what is asked for meanwhile follows it as one more.
 *
 * @param unnamed The name of a source whose bundle gave it none yet.
 * @param sources The remote sources there are now.
 * @param install Takes over what was downloaded. A source [isCanceled] by then changed while it
 *   downloaded, and the update asked for after the change brings it.
 * @param onRefused Told the sources whose newest release was refused, which is no update for them.
 * @param toast Shows a message while Mamu is in the foreground.
 */
class PatchBundleUpdater(
    private val scope: CoroutineScope,
    private val networkInfo: NetworkInfo,
    private val prefs: PreferencesManager,
    private val blocklist: BlocklistRepository,
    private val unnamed: String,
    private val sources: () -> List<RemotePatchBundle>,
    private val install: suspend (Map<RemotePatchBundle, PatchBundleDownloadResult>) -> Unit,
    private val onRefused: (Set<Int>) -> Unit,
    private val toast: (id: Int, args: Array<out Any?>) -> Unit
) {
    private val _progress = MutableStateFlow<BundleUpdateProgress?>(null)

    /** How the running update is getting on, or how the last one ended for as long as that is shown. */
    val progress: StateFlow<BundleUpdateProgress?> = _progress.asStateFlow()

    private val _fetchErrors = MutableStateFlow<Map<Int, Throwable>>(emptyMap())

    /** Why the last update of each source failed, for those it did. */
    val fetchErrors: StateFlow<Map<Int, Throwable>> = _fetchErrors.asStateFlow()

    private val _pendingUpdates = MutableStateFlow<Map<Int, String>>(emptyMap())

    /**
     * Sources a check found an update for and left it to the user to download, see
     * [PreferencesManager.autoUpdates], each with the version waiting. A source leaves it once
     * it is updated.
     */
    val pendingUpdates: StateFlow<Map<Int, String>> = _pendingUpdates.asStateFlow()

    private val _activeUids = MutableStateFlow<Set<Int>>(emptySet())

    /**
     * The sources being updated: those the running update still has to do and those a queued one
     * waits for. A source the running update is done with is free again at once rather than when
     * the last of the others finishes.
     */
    val activeUids: StateFlow<Set<Int>> = _activeUids.asStateFlow()

    private val jobMutex = Mutex()
    private var job: Job? = null
    private var activeRequest: BundleUpdateRequest? = null
    private val pendingRequests = mutableListOf<BundleUpdateRequest>()

    /** Guards what follows. Taken after [jobMutex] where both are held. */
    private val stateMutex = Mutex()

    /** The sources the running update covers, less those dropped from it. */
    @Volatile
    private var runningUids: Set<Int> = emptySet()

    @Volatile
    private var canceledUids: Set<Int> = emptySet()

    // Of the running update's sources, the ones it has started on and the ones it is done with,
    // so a request for a source it has not reached yet can join it instead of waiting for it
    private var startedUids: Set<Int> = emptySet()
    private var finishedUids: Set<Int> = emptySet()

    /** Sources that joined the running update with a forced redownload, see [join]. */
    private var joinedForcedUids: Set<Int> = emptySet()

    /** The requests that joined the running update, whose messages it then owes too. */
    private var joinedRequests: List<JoinedRequest> = emptyList()

    /**
     * Sources being removed or replaced, told apart as objects: a changed link keeps the uid. They
     * stay among [sources] until the store drops them, and nothing may download for them anymore.
     */
    private var retired: List<RemotePatchBundle> = emptyList()

    /** The download of each source that has one running. */
    private val downloads = ConcurrentHashMap<Int, Job>()

    /** Takes down the result of the last update, see [showFinished]. */
    private var autoClearJob: Job? = null

    /** Forgets why the updates of [uids] failed. */
    fun forgetErrors(uids: Set<Int>) = _fetchErrors.update { it - uids }

    /** Whether the source [uid] was dropped from the running update, see [cancel] and [abandonStarted]. */
    fun isCanceled(uid: Int): Boolean = uid in canceledUids

    /** Publishes [activeUids]. Call it with [stateMutex] held. */
    private fun publishBusy() {
        _activeUids.value = (runningUids - finishedUids) + pendingRequests.flatMap { it.target.uids }
    }

    private suspend fun resetState(uids: Set<Int>) = stateMutex.withLock {
        runningUids = uids
        canceledUids = emptySet()
        startedUids = emptySet()
        finishedUids = emptySet()
        joinedForcedUids = emptySet()
        joinedRequests = emptyList()
        publishBusy()
    }

    /** Call it with [stateMutex] held. */
    private fun RemotePatchBundle.isRetired() = retired.any { it === this }

    /**
     * Whether the end of the running update is shown even when it found nothing new. A request that
     * joined it has that shown only if all its sources were [checked], as one that failed is not up to date.
     */
    private suspend fun reportsUpToDate(request: BundleUpdateRequest, checked: Set<Int>) = stateMutex.withLock {
        request.reportUpToDate || joinedRequests.any { it.request.reportUpToDate && checked.containsAll(it.uids) }
    }

    /**
     * The sources each request waiting for a message asked about: all [targets] when [request]
     * itself does, or else those of every request that joined it.
     */
    private suspend fun awaited(request: BundleUpdateRequest, targets: List<RemotePatchBundle>): List<Set<Int>> =
        stateMutex.withLock {
            if (request.showToast) listOf(targets.uids())
            else joinedRequests.filter { it.request.showToast }.map { it.uids }
        }

    /**
     * Hands the running update the sources of [request] it has not started on yet: it reads each
     * source as it is when it gets to it, so a switched branch or a forced redownload is done
     * there instead of after every other source. Returns the request for what is left, or null
     * when nothing is.
     */
    private suspend fun join(request: BundleUpdateRequest): BundleUpdateRequest? {
        val target = request.target
        if (!target.isSourcesOnly) return request
        return stateMutex.withLock {
            val joined = target.uids.filterTo(mutableSetOf()) {
                it in runningUids && it !in startedUids && it !in canceledUids
            }
            if (joined.isEmpty()) return@withLock request
            joinedForcedUids += if (request.force) joined else joined intersect request.forcedUids
            joinedRequests += JoinedRequest(request, joined)
            if (request.reportUpToDate) _progress.update { it?.copy(quiet = false) }
            val left = target.uids - joined
            if (left.isEmpty()) null
            else request.copy(target = target.copy(uids = left), forcedUids = request.forcedUids intersect left)
        }
    }

    /**
     * Stops the running update from finishing the sources [uids] from what it started reading
     * before they changed, so its result does not overwrite the change. Sources it has not
     * reached are left to [join].
     */
    suspend fun abandonStarted(uids: Set<Int>) {
        val started = stateMutex.withLock {
            val started = uids.filterTo(mutableSetOf()) { it in startedUids && it in runningUids && it !in finishedUids }
            if (started.isEmpty()) return
            runningUids -= started
            canceledUids += started
            publishBusy()
            started
        }
        started.forEach { downloads[it]?.cancel() }
    }

    /**
     * Drops the sources [uids] from the running update and the queued ones, as they are removed
     * or replaced. Returns once their downloads have stopped, so nothing is written to their
     * directories anymore.
     */
    suspend fun cancel(uids: Set<Int>) {
        // Taken in one step with what it covers: once that update is over, the job may be the one
        // of the requests queued behind it, which has nothing to do with these sources
        val emptied = jobMutex.withLock { job.takeIf { drop(uids) } }
        emptied?.cancelAndJoin()
        uids.mapNotNull(downloads::get).onEach { it.cancel() }.joinAll()
    }

    /** Drops [uids] for [cancel]. Returns whether that leaves the running update nothing to do. */
    private suspend fun drop(uids: Set<Int>): Boolean = stateMutex.withLock {
        val present = sources()
        retired = retired.filter { old -> present.any { it === old } } + present.filter { it.uid in uids }
        val queued = pendingRequests.mapNotNull { request ->
            val left = request.target.uids - uids
            request.copy(target = request.target.copy(uids = left), forcedUids = request.forcedUids - uids)
                .takeIf { left.isNotEmpty() || !request.target.isSourcesOnly }
        }
        pendingRequests.clear()
        pendingRequests += queued
        val affected = runningUids intersect uids
        canceledUids += affected
        runningUids -= affected
        publishBusy()
        val remaining = runningUids.size
        if (affected.isNotEmpty()) _progress.update {
            if (remaining == 0) null else it?.copy(total = remaining, completed = it.completed.coerceAtMost(remaining))
        }
        affected.isNotEmpty() && remaining == 0
    }

    /** Runs [download] of the source [uid] so that [cancel] can stop it without the rest of the update. */
    private suspend fun <T> stoppable(uid: Int, download: suspend () -> T): T = supervisorScope {
        val running = async(start = CoroutineStart.LAZY) { download() }
        downloads[uid] = running
        try {
            // Looked at after the download is listed, so a cancellation is seen on either side of it
            if (uid in canceledUids) throw BundleUpdateCanceled()
            running.await()
        } catch (e: CancellationException) {
            if (uid in canceledUids) throw BundleUpdateCanceled()
            throw e
        } finally {
            running.cancel()
            downloads.remove(uid, running)
        }
    }

    /** Runs [request] once no other update does, and returns when it is over. */
    suspend fun runAndAwait(request: BundleUpdateRequest) {
        while (true) {
            val [running, ours] = jobMutex.withLock {
                job?.takeIf { it.isActive }?.let { it to false } ?: (launch(request) to true)
            }
            running.join()
            if (ours) return
        }
    }

    /** Starts [request], or has it follow the running update unless that one covers it. */
    suspend fun start(request: BundleUpdateRequest) {
        jobMutex.withLock {
            if (job?.isActive == true) {
                // Opening the manager checks for updates from the application scope, and again
                // from HomeScreen when it was launched from an update notification. Both ask for
                // the same bundles, so running the second one would download them twice and raise
                // a duplicate progress snackbar
                // A source dropped from the running one, as its link changed, is not covered by it
                if (activeRequest?.covers(request) == true && request.target.uids.none { it in canceledUids }) {
                    Log.d(LOG_TAG, "Skipping update request already covered by the running one")
                    return
                }
                val left = join(request) ?: return
                stateMutex.withLock {
                    pendingRequests += left
                    publishBusy()
                }
            } else {
                launch(request)
            }
        }
    }

    /**
     * Starts [request] as [job], which then takes up the requests queued meanwhile.
     * Call it with [jobMutex] held and no job active.
     */
    private fun launch(request: BundleUpdateRequest): Job {
        activeRequest = request
        return scope.launch {
            try {
                perform(request)
            } finally {
                val finished = coroutineContext.job
                // Held in one step, so a request made as this one ends is either taken up here or
                // starts on its own. A canceled job may be followed by another one already
                withContext(NonCancellable) {
                    jobMutex.withLock {
                        if (job === finished) {
                            job = null
                            activeRequest = null
                            takePending()?.let(::launch)
                        }
                    }
                }
            }
        }.also { job = it }
    }

    /**
     * The source [uid] as the running update of [request] starts on it, with whether it is
     * redownloaded even without a newer version. Null when it was dropped or is gone.
     */
    private suspend fun claim(uid: Int, request: BundleUpdateRequest): Pair<RemotePatchBundle, Boolean>? =
        stateMutex.withLock {
            if (uid in canceledUids) return@withLock null
            // Read as it is now: a branch switched while this waited applies here, and a source
            // removed meanwhile must not get its directory back
            val current = sources().firstOrNull { it.uid == uid }?.takeUnless { it.isRetired() }
            if (current == null) {
                finishedUids += uid
                publishBusy()
                return@withLock null
            }
            startedUids += uid
            current to (request.force || uid in request.forcedUids || uid in joinedForcedUids)
        }

    /** Shows how far the downloads are, [bytes] holding what each source has read of its total. */
    private fun showBytes(bytes: Map<Int, Pair<Long, Long?>>) {
        val snapshot = bytes.values.toList()
        val knownTotals = snapshot.mapNotNull { it.second }
        _progress.update { progress ->
            progress?.copy(
                phase = BundleUpdatePhase.Downloading,
                bytesRead = snapshot.sumOf { it.first },
                bytesTotal = if (knownTotals.size == snapshot.size) knownTotals.sum() else null,
            )
        }
    }

    private suspend fun perform(request: BundleUpdateRequest) = coroutineScope {
        val showToast = request.showToast
        val allowUnsafeNetwork = request.allowUnsafeNetwork
        val autoUpdates = prefs.autoUpdates.get()
        try {
            // Turned off, the launch check does not even say it is offline
            if (request.onLaunch && !allowUnsafeNetwork && !autoUpdates.checksOnLaunch) return@coroutineScope

            if (!networkInfo.isConnected()) {
                Log.d(LOG_TAG, "No internet connection for bundle update")
                showFinished(BundleUpdateResult.NoInternet)
                return@coroutineScope
            }

            val targets = stateMutex.withLock {
                sources().filter { it.isIn(request.target) && !it.isRetired() }
            }

            if (targets.isEmpty()) {
                if (showToast) say(R.string.sources_update_unavailable)
                _progress.value = null
                return@coroutineScope
            }

            val metered = networkInfo.isMetered()
            val downloads = allowUnsafeNetwork || if (request.onLaunch) {
                autoUpdates.downloadsOnLaunch(metered)
            } else {
                !autoUpdates.sparesMobileData || !metered
            }
            if (!downloads) {
                checkOnly(request, targets)
                return@coroutineScope
            }

            resetState(targets.uids())

            stateMutex.withLock {
                _progress.value = BundleUpdateProgress(
                    total = targets.size,
                    completed = 0,
                    phase = BundleUpdatePhase.Checking,
                    result = BundleUpdateResult.None,
                    quiet = !request.reportUpToDate && joinedRequests.none { it.request.reportUpToDate },
                )
            }

            val bundleBytes = ConcurrentHashMap<Int, Pair<Long, Long?>>()
            val completedCount = AtomicInteger(0)
            val downloadDispatcher = Dispatchers.IO.limitedParallelism(4)

            // Read snapshots below use toMutableList() rather than toList(): the latter's
            // size==1 fast path calls iterator().next() without a hasNext() guard, so
            // concurrent removal (many parallel downloads race here) can throw
            // NoSuchElementException between the size check and the read
            val activeNamesMap = ConcurrentHashMap<Int, String>()

            val failed = ConcurrentHashMap<Int, Exception>()
            val checked = ConcurrentHashMap.newKeySet<Int>()

            val updated: Map<RemotePatchBundle, PatchBundleDownloadResult> = try {
                coroutineScope {
                    targets.map { queued ->
                        async(downloadDispatcher) {
                            val claimed = claim(queued.uid, request)
                            if (claimed == null) {
                                // A dropped one is no longer counted in the total
                                if (queued.uid !in canceledUids) {
                                    showDone(completedCount.incrementAndGet(), targets.size, activeNamesMap)
                                }
                                return@async null
                            }
                            val [bundle, forced] = claimed

                            Log.d(LOG_TAG, "Updating patch bundle: ${bundle.name}")

                            activeNamesMap[bundle.uid] = progressLabelFor(bundle)
                            val active = activeNamesMap.entries.toMutableList()
                            _progress.update {
                                it?.copy(activeNames = active.map { e -> e.value }, activeUids = active.map { e -> e.key })
                            }

                            val result = try {
                                val onProgress: PatchBundleDownloadProgress = { bytesRead, bytesTotal ->
                                    if (bundle.uid in canceledUids) throw BundleUpdateCanceled()
                                    bundleBytes[bundle.uid] = bytesRead to bytesTotal
                                    showBytes(bundleBytes)
                                }
                                val r = stoppable(bundle.uid) {
                                    bundle.update(onProgress, force = forced)
                                }
                                // Clear any previous metadata error on success
                                _fetchErrors.update { it - bundle.uid }
                                checked += bundle.uid
                                r
                            } catch (_: BundleUpdateCanceled) {
                                bundleBytes.remove(bundle.uid)
                                null
                            } catch (e: CancellationException) {
                                bundleBytes.remove(bundle.uid)
                                activeNamesMap.remove(bundle.uid)
                                throw e
                            } catch (e: Exception) {
                                bundleBytes.remove(bundle.uid)
                                _fetchErrors.update { it + (bundle.uid to e) }
                                failed[bundle.uid] = e
                                val asking = stateMutex.withLock {
                                    joinedRequests.filter { it.request.showToast && bundle.uid in it.uids }
                                }
                                handleBundleDownloadError(
                                    e, bundle, showToast && !request.onLaunch || asking.isNotEmpty(),
                                    alone = targets.size == 1 || asking.any { it.request.target.uids.size == 1 }
                                )
                                null
                            }

                            stateMutex.withLock {
                                finishedUids += bundle.uid
                                publishBusy()
                            }
                            activeNamesMap.remove(bundle.uid)
                            showDone(completedCount.incrementAndGet(), targets.size, activeNamesMap)

                            if (result != null) bundle to result else null
                        }
                    }.awaitAll().filterNotNull().toMap()
                }
            } catch (e: CancellationException) {
                // Every source was removed, which is no failed update
                throw e
            } catch (e: Exception) {
                Log.e(LOG_TAG, "Failed to update patches", e)
                showFinished(BundleUpdateResult.Error, phase = BundleUpdatePhase.Finalizing)
                if (awaited(request, targets).isNotEmpty()) say(R.string.sources_download_fail, e.simpleMessage())
                return@coroutineScope
            }

            finish(request.copy(reportUpToDate = reportsUpToDate(request, checked)), targets, updated, failed, checked)
        } finally {
            withContext(NonCancellable) { resetState(emptySet()) }
        }
    }

    /** Finds out which of [targets] have an update and leaves it to the user to download. */
    private suspend fun checkOnly(request: BundleUpdateRequest, targets: List<RemotePatchBundle>) {
        // The versions alone cost a few kilobytes, so what is waiting is still known
        val failures = ConcurrentHashMap<Int, Exception>()
        val available = availableUpdates(targets) { source, failure ->
            failures[source.uid] = failure
            _fetchErrors.update { it + (source.uid to failure) }
            handleBundleDownloadError(failure, source, request.showToast, alone = targets.size == 1)
        }.associate { it.bundleUid to it.version }
        val checked = targets.uids() - failures.keys
        _fetchErrors.update { it - checked }
        _pendingUpdates.update { it - checked + available }
        withdrawRefusedOffers(failures)
        val failing = newlyFailing(failures.keys, checked, targets)
        when {
            failing.isNotEmpty() -> showFinished(BundleUpdateResult.Error, targets.size, failedNames = failing.names())
            available.isNotEmpty() -> showFinished(BundleUpdateResult.UpdatesAvailable, targets.size)
            else -> showUpToDate(request, targets.size)
        }
    }

    /** Shows that [done] of [count] sources are through, with the ones still in [active]. */
    private fun showDone(done: Int, count: Int, active: Map<Int, String>) {
        val nextTotal = runningUids.size.takeIf { it > 0 } ?: count
        val newCompleted = done.coerceAtMost(nextTotal)
        val stillActive = active.entries.toMutableList()
        _progress.update { progress ->
            progress?.copy(
                completed = newCompleted,
                activeNames = stillActive.map { it.value },
                activeUids = stillActive.map { it.key },
            )
        }
    }

    /** Installs what was [updated] and shows how the update of [targets] ended. */
    private suspend fun finish(
        request: BundleUpdateRequest,
        targets: List<RemotePatchBundle>,
        updated: Map<RemotePatchBundle, PatchBundleDownloadResult>,
        failed: Map<Int, Exception>,
        checked: Set<Int>
    ) {
        // Updated, or found to have nothing newer, so nothing waits on the user anymore
        _pendingUpdates.update { it - checked }
        withdrawRefusedOffers(failed)
        val failing = newlyFailing(failed.keys, checked, targets)
        if (updated.isNotEmpty()) install(updated)
        awaited(request, targets)
            .mapNotNullTo(linkedSetOf()) { uids ->
                updateMessage(uids, updated.keys.mapTo(mutableSetOf()) { it.uid }, checked, failed.keys, failing.uids())
            }
            .forEach { say(it) }

        if (updated.isEmpty()) {
            when {
                failing.isNotEmpty() -> showFinished(BundleUpdateResult.Error, targets.size, failedNames = failing.names())
                // Every source failed as it did before, or was dropped from the update
                checked.isEmpty() -> _progress.value = null
                else -> showUpToDate(request, targets.size)
            }
            return
        }

        // A partially applied update still reports the sources that started failing
        showFinished(
            if (failing.isEmpty()) BundleUpdateResult.Success else BundleUpdateResult.Error,
            targets.size,
            BundleUpdatePhase.Finalizing,
            failing.names()
        )
    }

    /** Ends a check of [count] sources that found nothing new, said only by a check that reports it. */
    private fun showUpToDate(request: BundleUpdateRequest, count: Int) {
        if (request.reportUpToDate) showFinished(BundleUpdateResult.NoUpdates, count)
        else _progress.value = null
    }

    /**
     * Shows how an update of [count] sources ended until the next one starts. A failure, or
     * having no connection, stays until it is swiped away so it can be read; anything else goes
     * after a few seconds.
     */
    private fun showFinished(
        result: BundleUpdateResult,
        count: Int = 1,
        phase: BundleUpdatePhase = BundleUpdatePhase.Checking,
        failedNames: List<String> = emptyList()
    ) {
        val finished = BundleUpdateProgress(
            total = count, completed = count, phase = phase, result = result, failedNames = failedNames
        )
        _progress.value = finished
        // A result equal to the one before would otherwise be taken down on the earlier clock
        autoClearJob?.cancel()
        if (result == BundleUpdateResult.Error || result == BundleUpdateResult.NoInternet) return
        autoClearJob = scope.launch {
            delay(4.seconds)
            _progress.compareAndSet(finished, null)
        }
    }

    private fun List<RemotePatchBundle>.uids() = mapTo(mutableSetOf(), RemotePatchBundle::uid)

    private fun List<RemotePatchBundle>.names() = map { it.displayTitle }

    /**
     * Remembers which sources are failing after an update in which [failed] failed and [checked]
     * were reached, and returns the ones among [targets] that just started failing,
     * see [updateFailureReport].
     */
    private suspend fun newlyFailing(
        failed: Set<Int>,
        checked: Set<Int>,
        targets: List<RemotePatchBundle>
    ): List<RemotePatchBundle> {
        val known = prefs.knownFailingSources.get().mapNotNullTo(mutableSetOf(), String::toIntOrNull)
        val report = updateFailureReport(failed, checked, known, existing = sources().uids())
        prefs.knownFailingSources.update(report.stillFailing.mapTo(mutableSetOf(), Int::toString))
        return targets.filter { it.uid in report.reported }
    }

    /** A release refused for its signer or content fails the same way again, unlike a lost connection. */
    private fun withdrawRefusedOffers(failures: Map<Int, Exception>) {
        val refused = failures.filterValues {
            it is PatchBundleSignerChangedException || it is PatchBundleIncompleteException
        }.keys
        if (refused.isEmpty()) return
        _pendingUpdates.update { it - refused }
        onRefused(refused)
    }

    private fun say(@StringRes id: Int, vararg args: Any?) = toast(id, args)

    /** A [request] of which the running update does the sources [uids], see [join]. */
    private class JoinedRequest(val request: BundleUpdateRequest, val uids: Set<Int>)

    private class BundleUpdateCanceled : Exception()

    /** The requests that came in during an update as one, or null when none did. Call it with [jobMutex] held. */
    private suspend fun takePending(): BundleUpdateRequest? = stateMutex.withLock {
        val taken = pendingRequests.toList()
        pendingRequests.clear()
        publishBusy()
        taken.takeIf { it.isNotEmpty() }?.let(BundleUpdateRequest::merged)
    }

    private fun RemotePatchBundle.isIn(target: BundleUpdateTarget): Boolean =
        uid in target.uids ||
                target.custom?.invoke(this) == true ||
                (target.autoUpdatable && autoUpdate && enabled && !blocklist.isBlocked(endpoint))

    /**
     * The [bundles] with a newer release than the one installed, read from the versions alone,
     * which costs a few kilobytes rather than the bundles themselves. A source that cannot be
     * reached, or whose latest release was refused, is left out and reported to [onFailure].
     */
    suspend fun availableUpdates(
        bundles: List<RemotePatchBundle>,
        onFailure: suspend (RemotePatchBundle, Exception) -> Unit = { _, _ -> }
    ): List<AvailableBundleUpdate> {
        if (bundles.isEmpty()) return emptyList()

        return try {
            // Checked in parallel, as each one waits on the network
            coroutineScope {
                bundles
                    .map { bundle ->
                        async {
                            try {
                                val info = bundle.fetchLatestReleaseInfo()
                                val latest = info.version.normalizeVersion()
                                // The installed signature keeps the tag's prefix, so both sides are normalized
                                val installed = bundle.installedVersionSignature?.normalizeVersion()
                                // A release that needs a newer Mamu is no update: updating keeps the source
                                if (latest.isNotEmpty() && installed != latest && !bundle.needsNewerManager(info)) {
                                    // Refused before, so it fails here as the download would
                                    bundle.knownRefusal(info)?.let { throw it }
                                    AvailableBundleUpdate(bundle.uid, latest)
                                } else {
                                    null
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w(LOG_TAG, "Failed to check update for bundle ${bundle.name}", e)
                                onFailure(bundle, e)
                                null
                            }
                        }
                    }
                    .awaitAll()
                    .filterNotNull()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(LOG_TAG, "Failed to quietly check for bundle updates", e)
            emptyList()
        }
    }

    private fun progressLabelFor(bundle: RemotePatchBundle): String {
        val explicitDisplayName = bundle.displayName?.trim().takeUnless { it.isNullOrBlank() }
        if (explicitDisplayName != null) return explicitDisplayName

        if (bundle.name == unnamed) {
            guessNameFromEndpoint(bundle.endpoint)?.let { return it }
        }
        return bundle.name
    }

    private fun guessNameFromEndpoint(endpoint: String): String? {
        val source = SourceUrl.parse(endpoint) ?: return null
        val host = source.host
        val segments = source.segments

        // Prefer a segment containing "bundle" (case-insensitive), e.g. ".../piko-latest-patches-bundle.json".
        val bundleCandidates = segments.filter { it.contains("bundle", ignoreCase = true) }
        val chosen = bundleCandidates
            .lastOrNull { seg ->
                val normalized = seg.lowercase(Locale.US)
                normalized !in setOf("bundle", "bundles")
            }
            ?: bundleCandidates.lastOrNull()

        if (chosen != null) {
            val withoutExt = chosen.replace(Regex("\\.[A-Za-z0-9]+$"), "")
            val normalized = withoutExt
                .replace(Regex("[._\\-]+"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .lowercase(Locale.US)

            if (normalized.isNotBlank()) {
                return normalized.replaceFirstChar { c -> c.titlecase(Locale.US) }
            }
        }

        // Fallbacks for code host URL patterns.
        if (segments.isEmpty()) return host
        return when {
            source.codeHost != null -> source.repo ?: host
            host == GITHUB_API_HOST && segments.size >= 3 && segments[0] == "repos" -> segments[2]
            else -> host
        }
    }

    /**
     * Extracts the HTTP status code from an exception.
     */
    private fun Exception.httpCodeOrNull(): Int? = when (this) {
        is APIError -> statusCode.value
        is ResponseException -> response.status.value
        else -> null
    }

    /**
     * Logs a failed source update. A message names it only when it was asked for by itself, or when
     * its signing key changed (which the user can act on); among several sources an upstream failure
     * stays quiet, see [updateFailureReport]. A check nobody asked for (on launch) never shows one.
     */
    private fun handleBundleDownloadError(
        e: Exception,
        bundle: RemotePatchBundle,
        showToast: Boolean,
        alone: Boolean
    ) {
        val code = e.httpCodeOrNull()
        Log.e(LOG_TAG, "Failed to update bundle ${bundle.name} (HTTP $code)", e)
        if (!showToast) return
        val message = when {
            e is PatchBundleSignerChangedException -> R.string.sources_signing_key_changed_named
            !alone -> return
            e is PatchBundleIncompleteException -> R.string.sources_release_incomplete_named
            code != null && code in 400..499 && bundle is JsonPatchBundle && bundle.supportsPrerelease ->
                R.string.sources_download_endpoint_not_found
            else -> R.string.sources_download_fail_named
        }
        say(message, bundle.displayTitle)
    }
}

/** A remote source that has an update waiting, and the version waiting for it. */
data class AvailableBundleUpdate(val bundleUid: Int, val version: String)

/**
 * What a request for the sources [uids] is told once the update it is part of is over, null when
 * there is nothing to add: what [failed] was told as it did. [failing] are those that just started to.
 */
@StringRes
internal fun updateMessage(
    uids: Set<Int>,
    updated: Set<Int>,
    checked: Set<Int>,
    failed: Set<Int>,
    failing: Set<Int>
): Int? = when {
    uids.any { it in updated } -> R.string.sources_update_success.takeIf { uids.none { it in failed } }
    uids.any { it in failing } || uids.none { it in checked } -> null
    else -> R.string.sources_update_unavailable
}
