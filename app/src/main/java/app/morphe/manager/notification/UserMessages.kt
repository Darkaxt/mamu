/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.notification

import android.content.Context
import android.os.Build
import android.util.Log
import android.view.accessibility.AccessibilityManager
import androidx.annotation.StringRes
import app.morphe.manager.ManagerApplication
import app.morphe.manager.util.AppCoroutineScope
import app.morphe.manager.util.LOG_TAG
import app.morphe.manager.util.simpleMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Short messages for the user, shown as a snackbar on whichever surface is on top, see
 * `MessageHost`. A screen or the work behind it raises one without holding a [Context], as a
 * string resource is resolved by the surface that shows it.
 *
 * The messages are played here, one at a time and on a clock of their own, while the surfaces only
 * draw the one playing. A surface opening or closing therefore moves the message that is up to
 * another surface without starting it over, and one raised before any surface is up waits for the
 * first.
 */
class UserMessages(
    context: Context,
    scope: AppCoroutineScope
) {
    private val appContext = context.applicationContext
    private val incoming = Channel<Message>(Channel.UNLIMITED)
    private val surfaces = MutableStateFlow<List<MessageSurface>>(emptyList())
    private val playing = MutableStateFlow<Playing?>(null)

    init {
        scope.launch {
            for (message in incoming) play(message)
        }
    }

    fun show(text: String, long: Boolean = false, action: MessageAction? = null) =
        post(Message({ text }, long, action))

    fun show(@StringRes text: Int, vararg args: Any?, long: Boolean = false, action: MessageAction? = null) =
        post(Message({ it.getString(text, *args) }, long, action))

    /**
     * Shows [text] only while a Morphe screen is in focus, for work that also runs without one: an
     * update check woken by an FCM push would otherwise leave it waiting for the app to come back.
     */
    fun showIfInForeground(@StringRes text: Int, vararg args: Any?) {
        if (ManagerApplication.isInForeground) show(text, *args)
    }

    /** Shows [text] until the returned handle takes it down, for work whose end is not known up front. */
    fun showUntilDismissed(@StringRes text: Int): MessageHandle {
        val closed = CompletableDeferred<Unit>()
        post(Message({ it.getString(text) }, long = true, closed = closed, untilClosed = true))
        return MessageHandle(closed)
    }

    /** [action], confirming itself with [done], the feedback every selection gives. */
    fun confirming(done: String, action: () -> Unit): () -> Unit = {
        show(done)
        action()
    }

    private fun post(message: Message) {
        incoming.trySend(message)
    }

    private suspend fun play(message: Message) {
        if (message.closed.isCompleted) return
        val first = surfaces.first { it.isNotEmpty() }.last()
        playing.value = Playing(message, cameOn = first)
        val timeout = message.timeout()
        if (timeout == null) message.closed.await() else withTimeoutOrNull(timeout) { message.closed.await() }
        // Over, so a press landing on it as it fades no longer acts
        message.closed.complete(Unit)
        playing.value = null
    }

    /** How long [this] stays up, or null for one that stays until it is closed. */
    private fun Message.timeout(): Duration? {
        if (untilClosed) return null
        val base = if (long) LongMessageDuration else ShortMessageDuration
        val accessibility = appContext.getSystemService(AccessibilityManager::class.java)
        return readableTimeout(base, accessibility, hasAction = action != null)
    }

    /** The message playing, while [surface] is the one on top, and nothing while another is. */
    internal fun playingOn(surface: MessageSurface): Flow<Message?> =
        combine(playing, surfaces) { up, open -> up?.message?.takeIf { open.lastOrNull() === surface } }

    /** The message up, on whichever surface, as it changes. */
    internal val current: Flow<Message?> = playing.map { it?.message }

    /** The message up right now, on whichever surface. */
    internal val currentNow: Message?
        get() = playing.value?.message

    /** Whether [message] is still up, on whichever surface. */
    internal fun isPlaying(message: Message): Boolean = currentNow === message

    /**
     * Whether [message] comes up on [surface] as it starts, rather than handed over from another
     * surface it was showing on.
     */
    internal fun startsOn(message: Message, surface: MessageSurface): Boolean =
        playing.value.let { up -> up != null && up.message === message && up.cameOn === surface }

    internal fun attach(surface: MessageSurface) {
        surfaces.update { it + surface }
        handOver()
    }

    internal fun detach(surface: MessageSurface) {
        surfaces.update { it - surface }
        handOver()
    }

    // A message moving to another surface has come up already, so it carries on there as it is
    private fun handOver() {
        val top = surfaces.value.lastOrNull()
        playing.update { up -> up?.takeIf { it.cameOn === top } ?: up?.copy(cameOn = null) }
    }

    /** Takes [message] down, as the user swiping or closing it does. */
    internal fun dismiss(message: Message) {
        message.closed.complete(Unit)
    }

    /** Runs the action on [message], which takes it down. Once, however many times it is pressed. */
    internal fun perform(message: Message) {
        if (message.closed.complete(Unit)) message.action?.onClick?.invoke()
    }
}

/** A button on a message, such as one undoing what the message reports. */
class MessageAction(@param:StringRes val label: Int, val onClick: () -> Unit)

/** How long a short message stays up, as long as Material keeps its own. */
private val ShortMessageDuration = 4.seconds

/** How long a long message stays up, unless accessibility settings ask for longer. */
private val LongMessageDuration = 6.seconds

/**
 * [base], stretched to what the user's accessibility settings recommend for a message that holds
 * text and, with [hasAction], a control, as Material stretches its own.
 */
private fun readableTimeout(base: Duration, accessibility: AccessibilityManager?, hasAction: Boolean): Duration {
    if (accessibility == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return base
    return accessibility.getRecommendedTimeoutMillis(
        base.inWholeMilliseconds.toInt(),
        if (hasAction) {
            AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_ICONS or
                    AccessibilityManager.FLAG_CONTENT_CONTROLS
        } else {
            AccessibilityManager.FLAG_CONTENT_TEXT or AccessibilityManager.FLAG_CONTENT_ICONS
        }
    ).milliseconds
}

/** Takes down a message shown by [UserMessages.showUntilDismissed], wherever it has got to. */
class MessageHandle internal constructor(private val closed: CompletableDeferred<Unit>) {
    fun dismiss() {
        closed.complete(Unit)
    }
}

internal class Message(
    val text: (Context) -> String,
    val long: Boolean,
    val action: MessageAction? = null,
    /** Completed when the message is over, however it ended. */
    val closed: CompletableDeferred<Unit> = CompletableDeferred(),
    /** Whether it stays until [closed], rather than for a time. */
    val untilClosed: Boolean = false
)

/** A place messages are drawn, which is the top one of those open. */
internal class MessageSurface

/** The message up, and the surface it came up on while it is still the one showing it. */
private data class Playing(val message: Message, val cameOn: MessageSurface?)

/**
 * Runs [block], and should it fail, logs the error and tells the user, so a failed action never
 * crashes the app.
 *
 * @param failure The message to show if [block] throws, given the error's message.
 * @param logMsg The log message.
 */
inline fun UserMessages.reportingFailure(@StringRes failure: Int, logMsg: String, block: () -> Unit) {
    try {
        block()
    } catch (error: Exception) {
        // Cancellation is how a screen that goes away stops its own work, so reporting it would
        // put an error in front of the user for something they did on purpose
        if (error is CancellationException) throw error

        show(failure, error.simpleMessage())
        Log.e(LOG_TAG, logMsg, error)
    }
}
