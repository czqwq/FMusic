#version 120

uniform vec4 u_Bounds;// x y width height
uniform float u_Radius;
uniform vec4 u_FillColor;
uniform vec4 u_BottomColor;

uniform float u_BorderWidth;
uniform vec4 u_BorderColor;

uniform vec4 u_ShadowColor;
uniform float u_ShadowSize;
uniform vec2 u_ShadowOffset;
// 1 = 光晕只画在形状外面
uniform float u_ShadowOutside;

uniform float u_Opacity;

varying vec2 v_Position;

float sdRoundBox(vec2 p, vec2 b, float r) {
    vec2 q = abs(p) - b + r;
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
}

void main() {
    vec2 local = v_Position - u_Bounds.xy;
    vec2 center = u_Bounds.zw * 0.5;

    float fillDist = sdRoundBox(local - center, center, u_Radius);
    float aa = fwidth(fillDist);
    float fillAlpha = 1.0 - smoothstep(-aa, 0.0, fillDist);

    vec4 fill = mix(u_FillColor, u_BottomColor, clamp(local.y / max(u_Bounds.w, 1.0), 0.0, 1.0));
    vec4 fillColor = vec4(fill.rgb * fill.a, fill.a);
    vec4 shapeColor = fillColor * fillAlpha;
    // 形状（含边框）外缘的距离：光晕只画外面时用
    float shapeDist = fillDist;

    float hasRadius = step(0.1, u_Radius);
    if (u_BorderWidth > 0.0) {
        float expandedDist = fillDist - u_BorderWidth;
        float rectOuterDist = sdRoundBox(local - center, center + vec2(u_BorderWidth), 0.0);
        float outerDist = mix(rectOuterDist, expandedDist, hasRadius);

        shapeDist = outerDist;
        float outerAlpha = 1.0 - smoothstep(-aa, 0.0, outerDist);
        vec4 borderColor = vec4(u_BorderColor.rgb * u_BorderColor.a, u_BorderColor.a);
        shapeColor = mix(borderColor, fillColor, fillAlpha) * outerAlpha;
    }

    vec4 shadowColor = vec4(0.0);
    if (u_ShadowSize > 0.0) {
        vec2 shadowLocal = local - vec2(u_ShadowOffset.x, -u_ShadowOffset.y);

        float shadowDistRound = sdRoundBox(shadowLocal - center, center, u_Radius) - u_BorderWidth;
        float shadowDistRect = sdRoundBox(shadowLocal - center, center + vec2(u_BorderWidth), 0.0);
        float shadowDist = mix(shadowDistRect, shadowDistRound, hasRadius);

        float shadowMask = 1.0 - smoothstep(0.0, u_ShadowSize, shadowDist);
        shadowMask *= mix(1.0, smoothstep(-aa, 0.0, shapeDist), u_ShadowOutside);
        float shadowAlpha = shadowMask * u_ShadowColor.a;
        shadowColor = vec4(u_ShadowColor.rgb * shadowAlpha, shadowAlpha);
    }

    vec4 color = shapeColor + shadowColor * (1.0 - shapeColor.a);
    // The canvas uses straight-alpha blending.
    gl_FragColor = vec4(color.rgb / max(color.a, 0.00001), color.a * u_Opacity);
}
