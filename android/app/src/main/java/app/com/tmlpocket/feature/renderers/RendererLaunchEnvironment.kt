package app.com.tmlpocket.feature.renderers

import java.io.File

object RendererLaunchEnvironment {
    fun forRenderer(renderer: StagedRenderer?): Map<String, String> =
        if (renderer == null) emptyMap()
        else buildMap {
            put("FNA3D_OPENGL_DRIVER", renderer.backend.id)
            put("RALCORE_NATIVEDIR", renderer.libraryDirectory.absolutePath)
            when (renderer.backend) {
                RendererBackend.GL4ES -> {
                    put("FNA3D_OPENGL_LIBRARY", File(renderer.libraryDirectory, "libGL_gl4es.so").absolutePath)
                    put("FNA3D_MOJOSHADER_PROFILE", "glsl120")
                }
                RendererBackend.MOBILEGLUES -> {
                    // MobileGlues exposes Desktop OpenGL on top of GLES 3.2 and translates Desktop GLSL to GLSL ES 320.
                    put("FNA3D_OPENGL_LIBRARY", File(renderer.libraryDirectory, "libmobileglues.so").absolutePath)
                    put("FNA3D_OPENGL_FORCE_ES3", "0")
                    put("FNA3D_MOJOSHADER_PROFILE", "glsl120")
                    val mgDir = File(renderer.libraryDirectory, "mg-data").apply { mkdirs() }
                    put("MG_DIR_PATH", mgDir.absolutePath)
                }
                RendererBackend.ANGLE -> Unit
            }
        }
}
