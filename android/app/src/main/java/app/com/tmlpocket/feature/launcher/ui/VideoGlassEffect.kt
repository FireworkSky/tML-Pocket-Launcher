package app.com.tmlpocket.feature.launcher.ui

import android.annotation.TargetApi
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import org.json.JSONObject

@TargetApi(33)
internal class VideoGlassEffect {
    private val shader = RuntimeShader("""
        uniform shader frame;
        uniform float4 rects[24];
        uniform int count;
        uniform float radius;
        uniform float blur;
        uniform float bend;
        uniform float dispersion;
        half4 main(float2 p) {
            float d = 100000.;
            float2 normal = float2(0., 0.);
            for (int i = 0; i < 24; ++i) {
                if (i >= count) break;
                float4 box = rects[i];
                float2 halfSize = (box.zw-box.xy)*.5;
                float r = min(radius,min(halfSize.x,halfSize.y));
                float2 delta = p - (box.xy+box.zw)*.5;
                float2 q = abs(delta)-halfSize+r;
                float distance = length(max(q,0.))+min(max(q.x,q.y),0.)-r;
                if (distance < d) {
                    d = distance;
                    normal = sign(delta)*(max(q.x,q.y)>0. ? normalize(max(q,0.)+float2(.0001)) : (q.x>q.y ? float2(1.,0.) : float2(0.,1.)));
                }
            }
            if (d >= 0.) return frame.eval(p);
            float edge = pow(clamp(1.+d/max(radius,1.),0.,1.),2.);
            float2 center = p-normal*bend*edge;
            half4 color = frame.eval(center);
            if (blur > .01) {
                color = color*.25 + (frame.eval(center+float2(blur,0.))+frame.eval(center-float2(blur,0.))+frame.eval(center+float2(0.,blur))+frame.eval(center-float2(0.,blur)))*.125 + (frame.eval(center+float2(blur,blur)*.65)+frame.eval(center-float2(blur,blur)*.65)+frame.eval(center+float2(blur,-blur)*.65)+frame.eval(center-float2(blur,-blur)*.65))*.0625;
            }
            float2 split = normal*edge*dispersion;
            if (edge*dispersion > .01) {
                color.r += (frame.eval(center+split).r-frame.eval(center).r)*.5;
                color.b += (frame.eval(center-split).b-frame.eval(center).b)*.5;
            }
            return mix(frame.eval(p),color,clamp(-d,0.,1.));
        }
    """.trimIndent())

    fun configure(settings: JSONObject, width: Int, height: Int, density: Float): RenderEffect {
        val regions = settings.getJSONArray("regions")
        val count = minOf(regions.length(), 24)
        val rects = FloatArray(24 * 4)
        for (i in 0 until count) {
            val rect = regions.getJSONArray(i)
            for (j in 0..3) rects[4*i+j] = rect.getDouble(j).coerceIn(0.0, 1.0).toFloat() * if (j % 2 == 0) width else height
        }
        shader.setFloatUniform("rects", rects)
        shader.setIntUniform("count", count)
        shader.setFloatUniform("radius", 19f * density)
        shader.setFloatUniform("blur", settings.optInt("blur").coerceIn(0,32) * density * .35f)
        shader.setFloatUniform("bend", settings.optInt("refraction").coerceIn(0,100) * density * .12f)
        shader.setFloatUniform("dispersion", settings.optInt("dispersion").coerceIn(0,100) * density * .025f)
        return RenderEffect.createRuntimeShaderEffect(shader,"frame")
    }
}
