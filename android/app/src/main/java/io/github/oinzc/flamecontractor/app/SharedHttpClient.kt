package io.github.oinzc.flamecontractor.app

import okhttp3.OkHttpClient

/** Feature clients derive their timeouts and policies from this process-wide connection pool. */
internal object SharedHttpClient {
    val client: OkHttpClient by lazy { OkHttpClient() }
}
