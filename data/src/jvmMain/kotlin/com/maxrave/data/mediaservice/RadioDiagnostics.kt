package com.maxrave.data.mediaservice

import kotlinx.serialization.json.*
import java.io.File

/** Explicit opt-in; never records cookies, request headers or signed media URLs. */
internal object RadioDiagnostics {
    val enabled get() = java.lang.Boolean.getBoolean("rishify.radioTrace")
    private var traceHome: String? = null
    private var traceFile: File? = null
    @Synchronized fun record(stage: String, detail: String) {
        if (!enabled) return
        runCatching {
        val home = System.getProperty("user.home")
        if (traceHome != home) {
            traceHome = home
            traceFile = File(home, ".rishify/diagnostics/radio-${System.currentTimeMillis()}.jsonl").apply { parentFile.mkdirs() }
        }
        val file = checkNotNull(traceFile)
        if (file.length() >= 64L * 1024 * 1024) return
        file.appendText(buildJsonObject {
            put("at", System.currentTimeMillis()); put("stage", stage); put("detail", detail)
        }.toString()+"\n")
        }
    }
}
