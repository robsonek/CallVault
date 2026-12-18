/*
 * CallVault: FOSS call recording, self-contained over embedded ADB
 *  Copyright (C) 2026-present The CallVault Authors
 *  This software is licensed under the GNU General Public License v3 or later, with additional terms as permitted under Section 7.
 *  The full license text is available in the LICENSE file at the root of this project.
 *  This software is distributed WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 */

package com.baba.callvault.summary

import com.baba.callvault.data.settings.FreezeGate
import com.baba.callvault.data.settings.FrozenConsumer
import android.content.Context
import androidx.annotation.VisibleForTesting
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.baba.callvault.R
import com.baba.callvault.data.AppPreferences
import com.baba.callvault.data.LibraryWords
import com.baba.callvault.data.settings.OpenRouterSettings
import com.baba.callvault.data.transcripts.db.TranscriptDatabase
import com.baba.callvault.system.diagnostics.CallEndLog
import com.baba.callvault.transcription.ChineseScript
import com.baba.callvault.transcription.DeleteStamps
import com.baba.callvault.transcription.EngineRuns
import com.baba.callvault.transcription.HeavyModelPermit
import com.baba.callvault.transcription.HeavyWorkNotification
import com.baba.callvault.transcription.Interrupt
import com.baba.callvault.transcription.RenameForwarding
import com.baba.callvault.transcription.RunKind
import com.baba.callvault.transcription.RunYield
import com.baba.callvault.transcription.TranscriptionDeferrals
import com.baba.callvault.transcription.TranscriptionKick
import com.baba.callvault.transcription.TranscriptionProgress
import com.baba.callvault.transcription.YieldReason
import com.baba.callvault.transcription.YieldTicker
import com.baba.callvault.transcription.cloud.CloudError
import com.baba.callvault.transcription.model.DownloadNetworkChoice
import com.baba.callvault.transcription.model.ModelRepository
import com.baba.callvault.utils.AppLogger
import com.baba.callvault.utils.runCatchingSuspend
import com.baba.callvault.utils.safelog.Arg
import com.baba.callvault.utils.safelog.SafeLine
import com.baba.callvault.utils.safelog.templates.LibraryLines
import com.baba.callvault.utils.workerStopReason
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Summarises one call in the background.
 *
 * Deliberately thin, like [com.baba.callvault.transcription.TranscriptionWorker]: everything worth
 * testing lives in [SummaryRunner], which needs neither WorkManager nor a native library.
 *
 * **One recording per request, never a sweep.** Summarising is roughly ninety seconds of full CPU
 * and gigabytes of memory per call, so draining a library would be hours of heat for pages nobody
 * asked for. See [SummaryQueue].
 *
 * **Every check before the notification (G10 §6.1, N2-133).** In this order, all before `setForeground`, so a
 * summary that cannot run yet posts nothing:
 *
 * | Check | Outcome |
 * |---|---|
 * | the recording is gone (no catalog row, no forwarding, no transcript) | `failure(recording-gone)` + line |
 * | the request carries the UNREAD flag, or a `(name, SUMMARY)` stamp is newer than its `requestSeq` | `failure(no-summary)` with its reason + line; nothing loaded |
 * | the model is not installed (on the phone only) | `failure(model-missing)`: terminal; the card shows the download blocker |
 * | OpenRouter, mobile data not allowed, the network metered, absent or unread | retry, a SYSTEM_STOP deferral, nothing sent; rebuilt at app start with the Wi-Fi rule |
 * | a call ([RunYield]) | retry, a YIELD deferral; kicked on call end |
 * | the heavy-model permit is held by anyone (on the phone only) | retry, a PERMIT deferral; kicked on the permit's release |
 * | all clear | `setForeground`, run with a SUMMARY token |
 *
 * With OpenRouter set up ([SummaryRouting.cloudHost]) nothing runs on this phone's cores, so neither the downloaded model nor the
 * permit is asked for, and a call that starts mid-run does not stop it (a call before it still defers it). A cloud refusal ends as
 * `failure(no-summary)`, never a retry: each try is a paid request ([resultFor]).
 *
 * A deferral is committed ([TranscriptionDeferrals.recordSummary]) before retry() is returned, so the kick guard can
 * prove "every retry was a deferral" (§3.9). How the run's token ends decides the result ([resultFor]).
 */
class SummaryWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    /**
     * Asked for by WorkManager when this runs as expedited work, and used by [doWork] otherwise.
     * See [HeavyWorkNotification]: this job holds a multi-gigabyte model for around ninety seconds,
     * which is exactly the shape Android reclaims first at cached-process priority.
     */
    override suspend fun getForegroundInfo(): ForegroundInfo =
        HeavyWorkNotification.forWork(applicationContext, R.string.heavy_work_summarising)

    /** Why OpenRouter refused this run's summary, when it did: kept for the failure's output ([KEY_CLOUD_KIND]). */
    private var cloudRefusal: CloudError.Kind? = null

    /** What the checks before the notification decided. */
    private sealed interface Preflight {
        /** [cloud] is the OpenRouter host when the summary is written there ([modelPath] is then empty), else null. */
        data class Go(val displayName: String, val modelPath: String, val language: String, val cloud: CloudSummaryHost? = null) : Preflight
        data class Done(val result: Result) : Preflight
        data class Defer(val cause: TranscriptionDeferrals.Cause) : Preflight
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (FreezeGate.holds(applicationContext, FrozenConsumer.SUMMARY)) return@withContext Result.success()
        val queued = inputData.getString(KEY_DISPLAY_NAME)
            ?: run {
                // Should be impossible — WorkManager always carries the name — but a summary that
                // never happens for no stated reason is the worst possible shape for this to fail in.
                AppLogger.e(TAG, "Summary job started with no recording name; nothing to summarise")
                return@withContext Result.failure()
            }
        val model = SummaryModel.fromId(inputData.getString(KEY_MODEL_ID)) ?: SummaryModel.DEFAULT
        // Absent is 0 (r3 R3-2): a 2.5.1 request, or one queued before the sequence existed, runs; a newer stamp still blocks it.
        val requestSeq = inputData.getLong(KEY_REQUEST_SEQ, 0L)
        val requestSeqUnread = inputData.getBoolean(KEY_REQUEST_SEQ_UNREAD, false)
        val watch = RunYield.Watch(RunKind.SUMMARY)

        val go = when (val pre = preflight(queued, model, requestSeq, requestSeqUnread, watch)) {
            is Preflight.Go -> pre
            is Preflight.Defer -> return@withContext deferred(queued, pre.cause)
            is Preflight.Done -> return@withContext finished(queued, pre.result)
        }

        // Promote out of cached-process priority before the model is loaded, and only now that it can run (N2-133).
        // Best-effort: a phone that refuses the foreground service should still summarise, just more vulnerable to being
        // killed — failing outright here would be worse than the risk it guards against.
        foregroundHook()
        runCatchingSuspend { setForeground(getForegroundInfo()) }
            .onFailure { AppLogger.w(TAG, "Could not run summarisation in the foreground: ${it.javaClass.simpleName}") }

        // In the cloud, the same runner with bigger chunks, and the summary stored as written by the cloud model (SummaryRouting.engineId).
        val runner = go.cloud?.let { SummaryRunner(applicationContext, it, chunkChars = SummaryRouting.CLOUD_CHUNK_CHARS) }
            ?: runnerFactory(applicationContext)
        val modelId = go.cloud?.engineId ?: model.id
        val summary = summarise(go.displayName, modelId, go.modelPath, go.language, requestSeq, watch, runner, isCloud = go.cloud != null)
        val result = resultFor(go.displayName, summary != null, runner, requestSeq)
        // Always on, counts and codes only: how it ended (kept without the template counts when D11 is reverted).
        val outcomeWord: Arg = runner.outcome.let { if (it == null) LibraryWords.word(LibraryLines.SUMMARY_WORD_NONE) else Arg.code(it) }
        val interruptWord: Arg = runner.interrupt.let { if (it == null) LibraryWords.word(LibraryLines.SUMMARY_WORD_CLEAR) else Arg.line(it.codeLine()) }
        CallEndLog.record(applicationContext, SafeLine.of(LibraryLines.SUMMARY_END, outcomeWord, interruptWord))
        if (result == null) return@withContext deferred(queued, deferCause(runner))
        finished(queued, result)
    }

    /** The §6.1 checks, in order, before anything is posted or loaded. */
    private suspend fun preflight(
        queued: String,
        model: SummaryModel,
        requestSeq: Long,
        requestSeqUnread: Boolean,
        watch: RunYield.Watch,
    ): Preflight {
        val displayName = when (val resolved = RenameForwarding.resolve(applicationContext, queued)) {
            is RenameForwarding.Resolved.Name -> resolved.name
            // The catalog could not be read: not "gone" (checklist 1). Waits, and only a read that succeeds kicks it.
            RenameForwarding.Resolved.Unread -> return Preflight.Defer(TranscriptionDeferrals.Cause.CATALOG_UNREAD)
            RenameForwarding.Resolved.Gone, is RenameForwarding.Resolved.Unusable -> when (hasTranscript(queued)) {
                // A transcript whose recording is gone is still summarised: the Summaries and Transcripts pages keep such
                // rows, and the summary is written from the text, not the audio.
                true -> queued
                null -> return Preflight.Defer(TranscriptionDeferrals.Cause.STORE_UNREAD)
                false -> {
                    CallEndLog.record(applicationContext, SafeLine.of(LibraryLines.SUMMARY_NOT_RUN_RECORDING_GONE))
                    return Preflight.Done(Result.failure(workDataOf(KEY_ERROR to ERROR_RECORDING_GONE)))
                }
            }
        }
        if (requestSeqUnread) {
            CallEndLog.record(applicationContext, SafeLine.of(LibraryLines.SUMMARY_NOT_RUN_UNCONFIRMED))
            return Preflight.Done(noSummary(REASON_UNCONFIRMED))
        }
        when (val stamp = DeleteStamps.newestId(applicationContext, displayName, DeleteStamps.Kind.SUMMARY)) {
            is DeleteStamps.Read -> if (stamp.id > requestSeq) {
                CallEndLog.record(applicationContext, SafeLine.of(LibraryLines.SUMMARY_NOT_RUN_DELETED_AFTER_REQUEST))
                return Preflight.Done(noSummary(REASON_DELETED_AFTER_REQUEST))
            }
            // Unknown is never "not deleted" (§2.7): the request waits, its row untouched.
            DeleteStamps.Unread -> return Preflight.Defer(TranscriptionDeferrals.Cause.STORE_UNREAD)
            DeleteStamps.None -> Unit
        }
        // OpenRouter, when chosen, agreed to and keyed: no model to load, so no download to wait for and no permit to take.
        val cloud = cloudHostOf(applicationContext)
        val modelPath = if (cloud != null) "" else modelPathOf(applicationContext, model) ?: run {
            // Terminal (#261): a retry with no cap held this request, and on the old shared chain every later one. The card
            // shows the download blocker; Summarise again once it is installed.
            CallEndLog.record(applicationContext, SafeLine.of(LibraryLines.SUMMARY_NOT_RUN_MODEL_MISSING))
            return Preflight.Done(Result.failure(workDataOf(KEY_ERROR to ERROR_MODEL_MISSING)))
        }
        // The request's network rule was fixed when it was queued (none for the phone's model), but the host is chosen again here:
        // OpenRouter turned on while it waited must not send the transcript over mobile data the user did not allow. Nothing is
        // sent; the back-off runs it again, and the app start rebuilds it through SummaryScheduler.enqueue, which then waits for
        // the network the settings ask for. Unknown is not Wi-Fi.
        if (cloud != null && !OpenRouterSettings(applicationContext).summaryMobileData && unmeteredNowOf(applicationContext) != true) {
            AppLogger.i(TAG, "OpenRouter summary not started: mobile data is not allowed and the network is metered or unknown")
            return Preflight.Defer(TranscriptionDeferrals.Cause.SYSTEM_STOP)
        }
        // Unknown is not a call (S6): a read that throws lets the summary go, as the ticker's does.
        if (runCatchingSuspend { watch.reason(applicationContext, includeHotSaver = false) }.getOrNull() == YieldReason.CALL) {
            CallEndLog.record(applicationContext, SafeLine.of(LibraryLines.SUMMARY_DEFERRED_CALL))
            return Preflight.Defer(TranscriptionDeferrals.Cause.YIELD)
        }
        // Anyone: a transcription on the same cores, a clip, or another summary. Released, the permit kicks this one.
        if (cloud == null && HeavyModelPermit.isHeld) {
            afterPermitCheck()
            AppLogger.i(TAG, "The heavy-model permit is held; deferring the summary")
            return Preflight.Defer(TranscriptionDeferrals.Cause.PERMIT)
        }
        // The transcript's language, read here so an unreadable store is a deferral before anything is posted or loaded, never
        // a throw out of doWork that skips the clean-up (review G10-D r1, kotlin L2).
        val language = runCatchingSuspend { languageFor(displayName) }.getOrNull()
            ?: return Preflight.Defer(TranscriptionDeferrals.Cause.STORE_UNREAD)
        return Preflight.Go(displayName, modelPath, language, cloud)
    }

    /** Whether [name] has a transcript row; null when the store cannot be read. Never creates the database. */
    private suspend fun hasTranscript(name: String): Boolean? {
        if (!TranscriptDatabase.exists(applicationContext)) return false
        return runCatchingSuspend { TranscriptDatabase.get(applicationContext).transcriptDao().findTranscript(name) != null }.getOrNull()
    }

    /**
     * The language the summary is written in. Resolved to a concrete language before the prompt is built, never left for the
     * model to infer. "Write in the same language as the conversation" is what produced a Hebrew call summarised into
     * English — on a garbled transcript there is no identifiable main language and a small model resolves that by writing
     * English. See SummaryLanguage. Throws when the store cannot be read.
     */
    private suspend fun languageFor(displayName: String): String {
        val prefs = AppPreferences(applicationContext)
        val transcript = TranscriptDatabase.get(applicationContext)
            .transcriptDao()
            .observe(displayName)
            .first()
        // Chinese becomes zh-HK / zh-TW on a Hong Kong / Taiwan phone or app, so the prompt asks for Traditional.
        return ChineseScript.summaryLanguage(
            SummaryLanguage.resolve(
                chosen = prefs.getSummaryLanguage(),
                transcriptionSetting = prefs.getTranscriptionLanguage(),
                transcriptLanguage = transcript?.transcript?.language,
                transcriptText = transcript?.segments.orEmpty().joinToString(" ") { it.text },
                deviceLanguage = Locale.getDefault().language
            ),
            ChineseScript.effectiveLocale()
        )
    }

    private suspend fun summarise(
        displayName: String,
        modelId: String,
        modelPath: String,
        language: String,
        requestSeq: Long,
        watch: RunYield.Watch,
        runner: SummaryRunner,
        /** A cloud run uses none of the phone's cores, so a call does not stop it: stopping would only pay for every pass again. */
        isCloud: Boolean = false,
    ): CallSummary? = kotlinx.coroutines.coroutineScope {
        AppLogger.i(TAG, "Summarising in $language")

        AppLogger.i(TAG, "Summarising one recording with $modelId")

        // Chunks are the only place the runner can report from, and a chunk is about a minute. The
        // gap between them is far too long to leave a bar still, so the same asymptotic prediction
        // transcription uses fills it: always moving, never arriving, corrected by real progress.
        var completedChunks = 0
        var totalChunks = 0
        var shownPercent = 0
        val startedAt = System.currentTimeMillis()

        suspend fun publish(percent: Int) {
            setProgress(
                workDataOf(
                    KEY_DISPLAY_NAME to displayName,
                    KEY_COMPLETED to completedChunks,
                    KEY_TOTAL to totalChunks,
                    KEY_PERCENT to percent
                )
            )
        }

        // A call every 5th tick (2 s), on this request's own run (M4): a yield aborts the generate through the token. Not in the
        // cloud: the call before the run (preflight) still defers it, but one starting mid-run would discard paid answers.
        val yieldTicker = YieldTicker(watch, current = { null })
        var toldYield = false
        val ticker = launch {
            while (isActive) {
                if (isStopped) {
                    // This request's own run only, as a system stop (H5); a summary Stop wrote UserStop first and wins.
                    AppLogger.i(TAG, "Stopped; asking the model to abort")
                    EngineRuns.interruptWork(id, Interrupt.SystemStop("stopReason=${workerStopReason()}"))
                    break
                }
                if (!isCloud) yieldTicker.tick(applicationContext)?.takeIf { it == YieldReason.CALL }?.let { reason ->
                    if (EngineRuns.interruptWork(id, Interrupt.Yield(reason)) > 0 && !toldYield) {
                        toldYield = true
                        CallEndLog.record(applicationContext, SafeLine.of(LibraryLines.SUMMARY_YIELDED_CALL))
                    }
                }
                shownPercent = TranscriptionProgress.display(
                    reportedPercent = SummaryProgress.chunkAnchor(completedChunks, totalChunks),
                    elapsedMs = System.currentTimeMillis() - startedAt,
                    estimatedMs = SummaryProgress.estimatedMs(totalChunks),
                    previous = shownPercent
                )
                publish(shownPercent)
                delay(pollMs)
            }
        }

        try {
            runCatchingSuspend {
                runner.run(
                    displayName = displayName,
                    modelId = modelId,
                    modelPath = modelPath,
                    language = language,
                    now = System.currentTimeMillis(),
                    shouldStop = { isStopped },
                    workId = id,
                    requestSeq = requestSeq,
                    onProgress = { completed, total ->
                        completedChunks = completed
                        totalChunks = total
                    }
                )
            }.onFailure {
                // A cloud refusal (bad key, a model OpenRouter no longer has, no network) ends here, by its kind and status only:
                // nothing stored, no outcome, so resultFor ends it as failure(no-summary), never a retry.
                val what = if (it is CloudError) "OpenRouter ${it.kind}${it.httpStatus?.let { s -> " (HTTP $s)" }.orEmpty()}" else it.javaClass.simpleName
                AppLogger.w(TAG, "Summarising failed: $what")
                if (it is CloudError) cloudRefusal = it.kind
            }.getOrNull()
        } finally {
            ticker.cancel()
        }
    }

    /**
     * How the run ended, as a result (G10 §6.1 token table); null means "retry, as a deferral" ([deferCause] says which).
     *
     * | Token at the end | Result |
     * |---|---|
     * | stored | `success()` |
     * | `Delete(RECORDING)` | `failure(recording-gone)` |
     * | `Delete(TEXT)` | `failure(no-summary)`, reason "text deleted" or "summary deleted"; never "recording gone" (r2 M3) |
     * | `UserStop` | `success()` |
     * | `Yield` / `SystemStop` | retry; kicked on call end / app start |
     * | the store failed after the generation | retry on the back-off only (STORE_WRITE_FAILED, no kick); at [MAX_STORE_FAILURES] for the recording, `failure(no-summary)`, reason "store unreadable" |
     * | a newer stamp at the store | `failure(no-summary)`, reason "deleted after request" |
     * | none, nothing parsed | `failure(no-summary)`, which fails only this recording |
     * | none, a [CloudError] thrown out of the run (no outcome) | `failure(no-summary)` + [KEY_CLOUD_KIND]: the card shows Failed and why; never a retry, each try is a paid request |
     */
    private suspend fun resultFor(displayName: String, stored: Boolean, runner: SummaryRunner, requestSeq: Long): Result? {
        if (stored) {
            SummaryStoreFailures.clear(applicationContext, listOf(displayName))
            return Result.success()
        }
        val stop = runner.interrupt
        return when {
            stop is Interrupt.Delete && stop.scope == Interrupt.Delete.Scope.RECORDING ->
                Result.failure(workDataOf(KEY_ERROR to ERROR_RECORDING_GONE))
            stop is Interrupt.Delete -> noSummary(textDeleteReason(displayName, requestSeq))
            // Stopped on purpose. Not a failure, and retrying would restart work the user cancelled.
            stop == Interrupt.UserStop -> Result.success()
            stop is Interrupt.Yield || stop is Interrupt.SystemStop || isStopped -> null
            runner.outcome == SummaryRunner.Outcome.STAMP_BLOCKED -> noSummary(REASON_DELETED_AFTER_REQUEST)
            // A store that failed AFTER the generation: counted per recording name (a kick's new work id cannot reset it), retried
            // by the back-off only (a cause no kick resolves), and terminal at MAX_STORE_FAILURES, so a lasting fault (a full
            // disk, a locked database) never re-runs a multi-minute generation for ever (review G10-D r1 G-M3, r2 G2-M1).
            runner.outcome == SummaryRunner.Outcome.STORE_UNREAD ->
                if (SummaryStoreFailures.record(applicationContext, displayName) >= MAX_STORE_FAILURES) {
                    CallEndLog.record(applicationContext, SafeLine.of(LibraryLines.SUMMARY_NOT_STORED_NOT_RETRIED))
                    noSummary(REASON_STORE_UNREADABLE)
                } else null
            // Nothing parsed, or a cloud refusal (a CloudError leaves no outcome): terminal for this recording, never a retry.
            else -> Result.failure(
                cloudRefusal?.let { workDataOf(KEY_ERROR to ERROR_NO_SUMMARY, KEY_CLOUD_KIND to it.name) } ?: workDataOf(KEY_ERROR to ERROR_NO_SUMMARY)
            )
        }
    }

    private fun deferCause(runner: SummaryRunner): TranscriptionDeferrals.Cause = when {
        runner.interrupt is Interrupt.Yield -> TranscriptionDeferrals.Cause.YIELD
        runner.outcome == SummaryRunner.Outcome.STORE_UNREAD && runner.interrupt == null -> TranscriptionDeferrals.Cause.STORE_WRITE_FAILED
        else -> TranscriptionDeferrals.Cause.SYSTEM_STOP
    }

    /** "text deleted" when the transcript was deleted after this request, else "summary deleted" (the summary-only delete). */
    private suspend fun textDeleteReason(displayName: String, requestSeq: Long): String =
        when (val stamp = DeleteStamps.newestId(applicationContext, displayName, DeleteStamps.Kind.TRANSCRIPT)) {
            is DeleteStamps.Read -> if (stamp.id > requestSeq) REASON_TEXT_DELETED else REASON_SUMMARY_DELETED
            DeleteStamps.None -> REASON_SUMMARY_DELETED
            DeleteStamps.Unread -> REASON_TEXT_DELETED
        }

    private fun noSummary(reason: String): Result = Result.failure(workDataOf(KEY_ERROR to ERROR_NO_SUMMARY, KEY_REASON to reason))

    /** A retry that was a deferral: committed before retry() returns, so the kick can prove it (§3.9). */
    private fun deferred(queued: String, cause: TranscriptionDeferrals.Cause): Result {
        TranscriptionDeferrals.recordSummary(applicationContext, id, cause)
        // The permit freed between the check and now: its release kick may already have run and seen this request RUNNING,
        // not waiting, so it would wait out the back-off. One more kick, queued after this deferral (review G10-D r1, G-L1).
        if (cause == TranscriptionDeferrals.Cause.PERMIT && !HeavyModelPermit.isHeld) {
            TranscriptionKick.request(applicationContext, TranscriptionKick.Reason.PERMIT_RELEASE)
        }
        // The run is over, so the next attempt is not a double tap (C175).
        SummaryScheduler.requestFinished(queued)
        AppLogger.i(TAG, "Summary deferred (${cause.name})")
        return Result.retry()
    }

    private fun finished(queued: String, result: Result): Result {
        TranscriptionDeferrals.clearSummary(applicationContext, id)
        // The run is over, so a retry after a failure is a new request, not a double tap (C175).
        SummaryScheduler.requestFinished(queued)
        return result
    }

    companion object {
        private const val TAG = "CV:SummaryWorker"

        private const val ABORT_POLL_MS = 400L

        /** Which recording to summarise. Required. */
        const val KEY_DISPLAY_NAME = "displayName"

        /** Which model to use. Absent means the default. */
        const val KEY_MODEL_ID = "modelId"

        /** The delete-stamp sequence read when the summary was requested (G10 §2.7); absent is 0. */
        const val KEY_REQUEST_SEQ = "requestSeq"

        /** The request site could not read the sequence (r2 M5): the explicit flag, never 0. */
        const val KEY_REQUEST_SEQ_UNREAD = "requestSeqUnread"

        /**
         * Progress keys, mirroring the transcription worker's so the UI reads them the same way.
         *
         * The recording's name travels here, as it already does for transcription; the summary text
         * never leaves the database.
         */
        const val KEY_COMPLETED = "completed"
        const val KEY_TOTAL = "total"
        const val KEY_PERCENT = "percent"
        const val KEY_ERROR = "error"

        /** The run produced nothing that parsed, so nothing was stored. */
        const val ERROR_NO_SUMMARY = "no-summary"

        /** The recording was deleted while it was summarised (G10 §2.0). */
        const val ERROR_RECORDING_GONE = "recording-gone"

        /** The summariser is not installed: terminal; the card shows the download blocker (G10 §6.1). */
        const val ERROR_MODEL_MISSING = "model-missing"

        /** Why a no-summary ended, when its text was deleted under it: never worded as "recording gone" (r2 M3). */
        const val KEY_REASON = "reason"
        const val REASON_TEXT_DELETED = "text deleted"
        const val REASON_SUMMARY_DELETED = "summary deleted"
        const val REASON_DELETED_AFTER_REQUEST = "deleted after request"
        const val REASON_UNCONFIRMED = "unconfirmed"
        const val REASON_STORE_UNREADABLE = "store unreadable"

        /**
         * Why OpenRouter refused a cloud summary (a [CloudError.Kind] name), on a `failure(no-summary)`, so the card can say it.
         * Never under [KEY_REASON]: a reason makes the card offer a fresh summary instead of showing the failure.
         */
        const val KEY_CLOUD_KIND = "cloudKind"

        /** A recording whose store failed after its generation this many times ends with a reason, never another run. */
        const val MAX_STORE_FAILURES = 2


        /** Test seams; production values below. */
        @VisibleForTesting
        internal var modelPathOf: (Context, SummaryModel) -> String? = { c, m -> ModelRepository.pathFor(c, m)?.absolutePath }

        @VisibleForTesting
        internal var runnerFactory: (Context) -> SummaryRunner = { SummaryRunner(it) }

        /** The OpenRouter host, or null for the phone's model. */
        @VisibleForTesting
        internal var cloudHostOf: (Context) -> CloudSummaryHost? = SummaryRouting::cloudHost

        /** True on an unmetered network with internet, false on a metered one or none, null when it cannot be read. */
        @VisibleForTesting
        internal var unmeteredNowOf: (Context) -> Boolean? = DownloadNetworkChoice::onUnmeteredNow

        /** Runs between the permit check and the deferral, so a test can free the permit in that window. */
        @VisibleForTesting
        internal var afterPermitCheck: () -> Unit = {}

        /** How often the run's ticker looks for a stop or a call; shortened by tests. */
        @VisibleForTesting
        internal var pollMs: Long = ABORT_POLL_MS

        /** Runs right before `setForeground`, so a test sees when the notification would be posted. */
        @VisibleForTesting
        internal var foregroundHook: () -> Unit = {}

        @VisibleForTesting
        internal fun resetForTest() {
            modelPathOf = { c, m -> ModelRepository.pathFor(c, m)?.absolutePath }
            runnerFactory = { SummaryRunner(it) }
            cloudHostOf = SummaryRouting::cloudHost
            unmeteredNowOf = DownloadNetworkChoice::onUnmeteredNow
            pollMs = ABORT_POLL_MS
            foregroundHook = {}
            afterPermitCheck = {}
        }
    }
}
