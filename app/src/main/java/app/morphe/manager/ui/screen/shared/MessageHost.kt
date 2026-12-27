/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 */

package app.morphe.manager.ui.screen.shared

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.morphe.manager.R
import app.morphe.manager.notification.Message
import app.morphe.manager.notification.MessageSurface
import app.morphe.manager.notification.UserMessages
import com.composables.icons.materialsymbols.MaterialSymbols
import com.composables.icons.materialsymbols.rounded.Close
import org.koin.compose.koinInject

/** How far a message floats above the navigation bar or the keyboard, clear of the screen's bottom edge. */
private val MessageBottomInset = 64.dp

/**
 * [content] with the app's messages shown over its bottom edge while it is the top surface. The
 * snackbar keeps one place on every surface, just clear of the navigation bar or the keyboard.
 * It sits over whatever bar the surface has there rather than moving with the bars of each, and
 * is only as wide as its text needs.
 *
 * A message only fades as it comes up and as it goes. Moving between surfaces it stays as it is,
 * so it stands still while the screen under it changes.
 *
 * @param accepting Whether the surface still takes messages. One on its way out gives them up at
 * once, so the surface below carries on with the message that is up. It goes on showing the one it
 * had until it is gone, rather than leaving a hole in it as it fades.
 */
@Composable
fun MessageHost(
    modifier: Modifier = Modifier,
    accepting: Boolean = true,
    content: @Composable BoxScope.() -> Unit
) {
    val messages = koinInject<UserMessages>()
    val surface = remember { MessageSurface() }
    if (accepting) {
        DisposableEffect(messages, surface) {
            messages.attach(surface)
            onDispose { messages.detach(surface) }
        }
    }
    // Opening on top of the others, it shows the message up from its first frame, before it has
    // taken its place among them and that reaches it, so its window never covers it for a frame
    val playing by remember(messages, surface) { messages.playingOn(surface) }
        .collectAsState(initial = if (accepting) messages.currentNow else null)
    val current by messages.current.collectAsState(initial = messages.currentNow)
    val held = remember { HeldMessage() }
    if (accepting) held.message = playing
    val shown = if (accepting) playing else held.message?.takeIf { it === current }

    Box(modifier = modifier) {
        content()
        AnimatedContent(
            targetState = shown,
            // Faded only, as the room it takes growing up from the bottom edge would read as a slide
            transitionSpec = {
                val enter = targetState?.takeIf { messages.startsOn(it, surface) }
                    ?.let { fadeIn(tween(MessageFadeDuration)) } ?: EnterTransition.None
                val exit = initialState?.takeUnless(messages::isPlaying)
                    ?.let { fadeOut(tween(MessageFadeDuration)) } ?: ExitTransition.None
                (enter togetherWith exit).using(null)
            },
            contentAlignment = Alignment.BottomCenter,
            label = "message",
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.ime))
                .widthIn(max = Defaults.ContentMaxWidth)
                .padding(
                    start = Defaults.SpaceLarge,
                    top = Defaults.SpaceSmall,
                    end = Defaults.SpaceLarge,
                    bottom = MessageBottomInset
                )
                .semantics { liveRegion = LiveRegionMode.Polite }
        ) { message ->
            if (message != null) {
                key(message) { MessageBubble(message, messages) }
            }
        }
    }
}

/**
 * [message] as a pill as wide as what it holds, in the colors Material gives a snackbar. Drawn here
 * rather than as a Material [androidx.compose.material3.Snackbar], which always takes the whole
 * width it is offered.
 */
@Composable
private fun MessageBubble(message: Message, messages: UserMessages) {
    val hasControls = message.action != null || message.long
    // Swiped off either side, as a message on a phone can be, the button staying for whoever does
    // not swipe
    SwipeToDismissBox(
        state = rememberSwipeToDismissBoxState(),
        backgroundContent = {},
        onDismiss = { messages.dismiss(message) }
    ) {
        Surface(
            // Rounded off whole, as the pill floating over the screens is
            shape = CircleShape,
            color = SnackbarDefaults.color,
            contentColor = SnackbarDefaults.contentColor
        ) {
            Row(
                modifier = Modifier
                    .heightIn(min = MessageMinHeight)
                    .padding(
                        start = Defaults.SpaceLarge,
                        // The buttons bring their own room, as they do in a Material snackbar
                        end = if (hasControls) Defaults.SpaceExtraSmall else Defaults.SpaceLarge
                    ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = message.text(LocalContext.current),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .padding(vertical = Defaults.SpaceMedium)
                )
                message.action?.let { action ->
                    TextButton(
                        onClick = { messages.perform(message) },
                        colors = ButtonDefaults.textButtonColors(contentColor = SnackbarDefaults.actionColor)
                    ) { Text(stringResource(action.label)) }
                }
                // One that stays up a while can be closed once read, a short one goes before a
                // close button would be reached
                if (message.long) {
                    TooltipIconButton(
                        onClick = { messages.dismiss(message) },
                        icon = MaterialSymbols.Rounded.Close,
                        contentDescription = stringResource(R.string.close),
                        tint = SnackbarDefaults.dismissActionContentColor
                    )
                }
            }
        }
    }
}

/** The message a [MessageHost] showed while it took them, held as it goes. */
private class HeldMessage(var message: Message? = null)

private const val MessageFadeDuration = 200

/** The height Material gives a snackbar, kept by the pill drawn in its place. */
private val MessageMinHeight = 48.dp
