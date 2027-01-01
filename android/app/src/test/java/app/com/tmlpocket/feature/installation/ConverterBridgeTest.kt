package app.com.tmlpocket.feature.installation

import app.com.tmlpocket.feature.installation.platform.MobileTerrariaPackage
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.nio.ByteBuffer
import org.junit.Assert.*
import org.junit.Test

class ConverterBridgeTest {
    @Test fun converterAndProgressCallbackMatchTheNativeSignatures() {
        val bridge = Class.forName("app.com.tmlpocket.feature.installation.MobileTerrariaConverter")
        val callback = MobileTerrariaPackage.Progress::class.java
        val method = bridge.getDeclaredMethod(
            "convertNative", String::class.java, String::class.java, callback, Int::class.javaPrimitiveType,
        )
        assertNativeInstanceMethod(method, String::class.java)
        val update = callback.getMethod("update", String::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
        assertEquals(Boolean::class.javaPrimitiveType, update.returnType)
    }

    private fun cls(vararg types: Class<*>): Array<Class<*>> = arrayOf(*types)

    @Test fun nativeConversionHelpersExposeExpectedJniSignatures() {
        val bridge = Class.forName("app.com.tmlpocket.feature.installation.MobileTerrariaConverter")
        val str = String::class.java
        val strArr = Array<String>::class.java
        val bytes = ByteArray::class.java
        val i32 = Int::class.javaPrimitiveType!!
        val expected: List<Triple<String, Array<Class<*>>, Class<*>>> = listOf(
            Triple("writeUiTexturesNative", cls(str, str, i32, i32, IntArray::class.java), Void.TYPE),
            Triple("prepareTouchRecipesNative", cls(str, bytes), str),
            Triple("touchRecipeNamesNative", cls(str), strArr),
            Triple("touchRecipeSizeNative", cls(str, str), FloatArray::class.java),
            Triple("touchRecipeOpsNative", cls(str, str), bytes),
            Triple("touchGameDirMissingNative", cls(str, str), strArr),
            Triple("touchWriteRawNative", cls(str, i32, i32, ByteBuffer::class.java), Void.TYPE),
            Triple("encodePngNative", cls(i32, i32, IntArray::class.java), bytes),
            Triple("prepareWorkspaceNative", cls(str, bytes, bytes, bytes), str),
            Triple("textureCacheDirNative", cls(str, str), str),
            Triple("textureCacheReadyNative", cls(str), Boolean::class.javaPrimitiveType!!),
            Triple("peArtIndexNative", cls(str, str, bytes, bytes, bytes), str),
        )
        for ((name, params, returnType) in expected) {
            val method = bridge.getDeclaredMethod(name, *params)
            assertNativeInstanceMethod(method, returnType)
        }
        assertFalse(bridge.declaredMethods.any { it.name == "writeXnbRgbaNative" })
        assertThrows(ClassNotFoundException::class.java) {
            Class.forName("app.com.tmlpocket.feature.installation.conversion.MobileUiTextures")
        }
    }

    private fun assertNativeInstanceMethod(method: Method, returnType: Class<*>) {
        assertTrue(method.name, Modifier.isNative(method.modifiers))
        assertFalse(method.name, Modifier.isStatic(method.modifiers))
        assertEquals(method.name, returnType, method.returnType)
    }
}
