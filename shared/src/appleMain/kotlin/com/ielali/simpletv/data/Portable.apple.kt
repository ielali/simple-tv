package com.ielali.simpletv.data

internal actual fun platformNowMillis(): Long = kotlinx.datetime.Clock.System.now().toEpochMilliseconds()
