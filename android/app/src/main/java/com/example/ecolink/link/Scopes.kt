package com.example.ecolink.link

import android.util.Log
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob

/**
 * For work in the background. An error there, such as a permission that is missing on one brand,
 * ends only this piece of work. It must not end the app, and with it all connections.
 */
fun backgroundScope(dispatcher: CoroutineContext, name: String) = CoroutineScope(
    SupervisorJob() + dispatcher + CoroutineExceptionHandler { _, error -> Log.e(name, "Something failed", error) }
)
