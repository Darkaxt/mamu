/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-manager
 *
 * Original hard forked code:
 * https://github.com/Jman-Github/Universal-ReVanced-Manager/blob/597b3173a004f5a9aae54326046dd7fd4c5b7777/app/src/main/java/app/revanced/manager/util/Util.kt
 *
 * See the included NOTICE file for GPLv3 Section 7 terms that apply to Morphe contributions.
 */

package app.morphe.manager.util

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.annotation.MainThread
import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import app.morphe.manager.ManagerApplication
import app.morphe.patcher.apk.Abi
import app.morphe.patcher.patch.ApkArchitecture
import kotlin.properties.PropertyDelegateProvider
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty
import kotlinx.coroutines.CancellationException
/** bundleUid → set of selected patch names. */
typealias PatchSelection = Map<Int, Set<String>>
/** bundleUid → patchName → optionKey → value. */
typealias Options = Map<Int, Map<String, Map<String, Any?>>>

/** Returns true if the device's primary ABI is armeabi-v7a (32-bit ARM). */
fun isArmV7(): Boolean {
    // Only check the primary ABI - ArmV8 devices also list armeabi-v7a as a secondary ABI
    return Build.SUPPORTED_ABIS.firstOrNull()
        ?.let(Abi::architectureOf) == ApkArchitecture.ARMEABI_V7A
}

/** Shows a toast and returns its handle, useful when the caller needs to cancel it later. */
fun Context.toastHandle(string: String, duration: Int = Toast.LENGTH_SHORT): Toast =
    Toast.makeText(this, string, duration).apply { show() }

/** Shows a toast message. */
fun Context.toast(string: String, duration: Int = Toast.LENGTH_SHORT) {
    toastHandle(string, duration)
}

/**
 * Shows a toast only while a Morphe screen is in focus, for work that also runs without one -
 * an update check woken by an FCM push would otherwise toast over another app entirely.
 */
fun Context.toastIfInForeground(string: String, duration: Int = Toast.LENGTH_SHORT) {
    if (!ManagerApplication.isInForeground) return
    toast(string, duration)
}

/** Wraps [action] so it confirms itself with a toast, the feedback every selection gives. */
fun Context.withToast(doneMessage: String, action: () -> Unit): () -> Unit = {
    toast(doneMessage)
    action()
}

/**
 * Safely perform an operation that may fail to avoid crashing the app.
 * If [block] fails, the error will be logged and a toast will be shown to the user to inform them that the action failed.
 *
 * @param context The android [Context].
 * @param toastMsg The toast message to show if [block] throws.
 * @param logMsg The log message.
 * @param block The code to execute.
 */
inline fun uiSafe(context: Context, @StringRes toastMsg: Int, logMsg: String, block: () -> Unit) {
    try {
        block()
    } catch (error: Exception) {
        // Cancellation is how a screen that goes away stops its own work, so reporting it would
        // put an error in front of the user for something they did on purpose
        if (error is CancellationException) throw error

        // Toast must be posted to the main thread
        Handler(Looper.getMainLooper()).post {
            context.toast(context.getString(toastMsg, error.simpleMessage()))
        }
        Log.e(tag, logMsg, error)
    }
}

/** Returns the most meaningful available message from this throwable. */
fun Throwable.simpleMessage() = this.message ?: this.cause?.message ?: this::class.simpleName

/**
 * Returns a human-readable Android version name for this SDK integer.
 */
fun Int.androidVersionName(): String = when (this) {
    37 -> "17"
    36 -> "16"
    35 -> "15"
    34 -> "14"
    33 -> "13"
    32 -> "12L"
    31 -> "12"
    30 -> "11"
    29 -> "10"
    28 -> "9"
    27 -> "8.1"
    26 -> "8.0"
    else -> "$this" // future or very old SDK - just use the number
}

/**
 * Property delegate that stores a non-null value of type [T] in [SavedStateHandle],
 * initializing it with [init] on first access so it survives process death.
 */
@MainThread
fun <T : Any> SavedStateHandle.saveableVar(init: () -> T): PropertyDelegateProvider<Any?, ReadWriteProperty<Any?, T>> =
    PropertyDelegateProvider { _: Any?, property ->
        val name = property.name
        if (name !in this) this[name] = init()
        object : ReadWriteProperty<Any?, T> {
            override fun getValue(thisRef: Any?, property: KProperty<*>): T = get(name)!!
            override fun setValue(thisRef: Any?, property: KProperty<*>, value: T) =
                set(name, value)
        }
    }

/** The [E] entry named [name], or null when nothing matches, as for a stale persisted value. */
inline fun <reified E : Enum<E>> enumByNameOrNull(name: String?): E? =
    enumValues<E>().firstOrNull { it.name == name }
