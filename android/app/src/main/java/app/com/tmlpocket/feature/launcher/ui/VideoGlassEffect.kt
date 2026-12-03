package app.com.tmlpocket.feature.launcher.ui

import android.annotation.TargetApi
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import org.json.JSONObject

@TargetApi(33)
internal class VideoGlassEffect {
    private companion object { const val MAX_REGIONS = 32 }
    private val shader = RuntimeShader("""
        uniform shader frame;
        uniform float4 rects[$MAX_REGIONS];
        uniform float4 clips[$MAX_REGIONS];
        uniform float4 radiiX[$MAX_REGIONS];
        uniform float4 radiiY[$MAX_REGIONS];
        uniform float2 size;
        uniform int count;
        uniform float blur;
        uniform float blurFactors[$MAX_REGIONS];
        uniform float popupExtraBlur;
        uniform float scrollFeather;
        uniform int popupCount;
        uniform float bend;
        uniform float dispersion;

        half4 sampleFrame(float2 p) { return frame.eval(clamp(p, float2(.5), size - .5)); }
        half4 main(float2 p) {
            half4 original = sampleFrame(p);
            for (int i = 0; i < $MAX_REGIONS; ++i) {
                if (i >= count) break;
                float4 box = rects[i];
                float4 clip = clips[i];
                float2 lo = max(box.xy, clip.xy), hi = min(box.zw, clip.zw);
                if (p.x < lo.x || p.y < lo.y || p.x >= hi.x || p.y >= hi.y) continue;
                // Distances to the four actual edges. Clip edges never produce refraction.
                float4 inset = float4(p - box.xy, box.zw - p);
                float2 nearEdge = min(inset.xy, inset.zw);
                float2 side = sign(inset.xy - inset.zw);
                float depth = min(nearEdge.x, nearEdge.y);
                float2 normal = nearEdge.x < nearEdge.y ? float2(side.x,0.) : float2(0.,side.y);
                float4 rx = radiiX[i], ry = radiiY[i];
                float2 dist = float2(0.), radius = float2(0.), quadrant = float2(0.);
                if (inset.x < rx.x && inset.y < ry.x) {
                    dist = inset.xy; radius = float2(rx.x,ry.x); quadrant = float2(-1.,-1.);
                } else if (inset.z < rx.y && inset.y < ry.y) {
                    dist = inset.zy; radius = float2(rx.y,ry.y); quadrant = float2(1.,-1.);
                } else if (inset.z < rx.z && inset.w < ry.z) {
                    dist = inset.zw; radius = float2(rx.z,ry.z); quadrant = float2(1.,1.);
                } else if (inset.x < rx.w && inset.w < ry.w) {
                    dist = inset.xw; radius = float2(rx.w,ry.w); quadrant = float2(-1.,1.);
                }
                if (radius.x > 0.) {
                    float2 v = (radius - dist) / radius;
                    float len = max(length(v), .0001);
                    float2 gradient = v / (len * radius);
                    depth = (1. - len) / max(length(gradient), .0001);
                    normal = quadrant * normalize(gradient);
                }
                if (depth <= 0.) continue;
                float band = max(1., min(2. + bend, min(box.z-box.x,box.w-box.y)*.32));
                float edge = 1. - smoothstep(0., band, depth);
                float2 center = p - normal * min(bend, band) * edge;
                half4 base = sampleFrame(center);
                half4 color = base;
                float regionBlur = blur * blurFactors[i] + (i < popupCount ? popupExtraBlur : 0.);
                if (regionBlur > .01) {
                    float2 a = float2(regionBlur, 0.), b = a.yx;
                    color = base*.25 + (sampleFrame(center+a)+sampleFrame(center-a)+sampleFrame(center+b)+sampleFrame(center-b))*.125;
                    a = float2(regionBlur,regionBlur)*.68; b = float2(a.x,-a.y);
                    color += (sampleFrame(center+a)+sampleFrame(center-a)+sampleFrame(center+b)+sampleFrame(center-b))*.0625;
                }
                if (dispersion * edge > .01) {
                    float2 split = normal * edge * dispersion;
                    color.r += (sampleFrame(center+split).r-base.r)*.5;
                    color.b += (sampleFrame(center-split).b-base.b)*.5;
                }
                // Fade only edges cut by a scrolling ancestor; preserve real rounded borders.
                float reveal = 1.;
                if (clip.y > box.y + .5) reveal *= smoothstep(0., scrollFeather, p.y - clip.y);
                if (clip.w < box.w - .5) reveal *= smoothstep(0., scrollFeather, clip.w - p.y);
                return mix(original, color, reveal * smoothstep(0., 1., depth));
            }
            return original;
        }
    """.trimIndent())

    fun configure(settings: JSONObject, width: Int, height: Int, density: Float): RenderEffect {
        val regions = settings.getJSONArray("regions")
        val rects = FloatArray(MAX_REGIONS * 4)
        val clips = FloatArray(rects.size)
        val radiiX = FloatArray(rects.size)
        val radiiY = FloatArray(rects.size)
        var count = 0
        val blurFactors = FloatArray(MAX_REGIONS) { 1f }
        var popupCount = 0
        for (i in 0 until minOf(regions.length(), MAX_REGIONS)) {
            val region = regions.optJSONArray(i) ?: continue
            if (region.length() !in 16..18) continue
            blurFactors[count] = region.optDouble(17, 1.0).coerceIn(0.0, 2.0).toFloat()
            if (region.optInt(16, 0) == 1) popupCount++
            for (j in 0..3) {
                val axis = if (j % 2 == 0) width else height
                val index = count * 4 + j
                rects[index] = region.getDouble(j).toFloat() * axis
                clips[index] = region.getDouble(4+j).toFloat() * axis
                radiiX[index] = region.getDouble(8+j).toFloat() * width
                radiiY[index] = region.getDouble(12+j).toFloat() * height
            }
            count++
        }
        shader.setFloatUniform("blurFactors", blurFactors)
        shader.setFloatUniform("rects", rects)
        shader.setFloatUniform("clips", clips)
        shader.setFloatUniform("radiiX", radiiX)
        shader.setFloatUniform("radiiY", radiiY)
        shader.setFloatUniform("size", width.toFloat(), height.toFloat())
        shader.setIntUniform("count", count)
        shader.setIntUniform("popupCount", popupCount)
        shader.setFloatUniform("scrollFeather", maxOf(1f, 12f * density))
        shader.setFloatUniform("popupExtraBlur", 12f * density)
        shader.setFloatUniform("blur", settings.optInt("blur").coerceIn(0,32) * density * .35f)
        shader.setFloatUniform("bend", settings.optInt("refraction").coerceIn(0,100) * density * .12f)
        shader.setFloatUniform("dispersion", settings.optInt("dispersion").coerceIn(0,100) * density * .025f)
        return RenderEffect.createRuntimeShaderEffect(shader,"frame")
    }
}
