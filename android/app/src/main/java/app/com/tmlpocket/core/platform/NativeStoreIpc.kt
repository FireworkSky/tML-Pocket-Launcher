package app.com.tmlpocket.core.platform

import org.json.JSONTokener

/** JNI bridge to `tml-perf-core`'s managed store runtime socket client. */
internal object NativeStoreIpc {
    interface Callbacks {
        fun cancelled(): Boolean
        fun progress(message: String, progress: Int)
    }

    val isLoaded: Boolean = runCatching {
        try {
            System.loadLibrary("main")
        } catch (error: UnsatisfiedLinkError) {
            if (error.message?.contains("dl_unwind_find_exidx") != true) throw error
            System.loadLibrary("tml_arm_unwind")
            System.loadLibrary("main")
        }
        true
    }.getOrDefault(false)

    private external fun nativeRequest(
        endpoint: String,
        secret: String,
        method: String,
        transferId: String?,
        params: ByteArray,
        callbacks: Callbacks,
    ): ByteArray?

    fun request(
        endpoint: String,
        secret: String,
        method: String,
        transferId: String?,
        params: String,
        callbacks: Callbacks,
    ): Any {
        check(isLoaded) { "The store runtime native client is unavailable." }
        val data = nativeRequest(
            endpoint,
            secret,
            method,
            transferId,
            params.toByteArray(Charsets.UTF_8),
            callbacks,
        ) ?: return true
        return JSONTokener(String(data, Charsets.UTF_8)).nextValue()
    }
}
