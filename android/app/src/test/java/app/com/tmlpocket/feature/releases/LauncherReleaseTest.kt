package app.com.tmlpocket.feature.releases

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LauncherReleaseTest {
    private fun assets(vararg names: String) = JSONArray(names.map {
        JSONObject().put("name", it).put("browser_download_url", "https://example.org/" + it)
    })

    @Test fun picksMatchingArchitectureAndFlavorIndependentlyOfListingOrder() {
        val files = assets("universal.apk", "armv7-release.apk", "arm64-infer.apk", "arm64-release.apk")
        fun choose(abis: List<String>, infer: Boolean = false) =
            LauncherRelease.selectApkAsset(files, abis, infer)?.getString("name")

        assertEquals("arm64-release.apk", choose(listOf("arm64-v8a", "armeabi-v7a")))
        assertEquals("arm64-infer.apk", choose(listOf("arm64-v8a"), infer = true))
        assertEquals("armv7-release.apk", choose(listOf("armeabi-v7a")))
        assertEquals("universal.apk", choose(emptyList()))
    }

    @Test fun ignoresNonApkAndInsecureAssets() {
        val files = assets("notes.txt", "arm64.apk")
        files.getJSONObject(1).put("browser_download_url", "http://example.org/arm64.apk")
        assertNull(LauncherRelease.selectApkAsset(files, listOf("arm64-v8a"), false))
    }
}
