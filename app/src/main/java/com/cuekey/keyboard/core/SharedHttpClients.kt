package com.cuekey.keyboard.core

import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Process-wide shared OkHttpClient pool so MainActivity, IME, GitHub updater,
 * and model downloader reuse sockets/threads cleanly instead of spawning 5 separate pools.
 */
object SharedHttpClients {

    val apiClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectionPool(ConnectionPool(5, 90, TimeUnit.SECONDS))
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(32, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .callTimeout(38, TimeUnit.SECONDS)
            .build()
    }

    fun evictIdleConnections() {
        try {
            apiClient.connectionPool.evictAll()
        } catch (_: Exception) {
        }
    }
}
