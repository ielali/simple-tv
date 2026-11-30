package com.ielali.simpletv.data

import okio.IOException

internal actual fun isHostNotFound(e: IOException): Boolean = e is java.net.UnknownHostException || e is HostNotFoundException
internal actual fun isTimeout(e: IOException): Boolean = e is java.net.SocketTimeoutException || e is TimedOutException
