#version 330
#extension GL_ARB_separate_shader_objects : require

layout(std140) uniform OutlineData {
    vec4 TargetInfo;
    vec4 LocalInfo;
    vec4 DrawInfo;
    vec4 DepthInfo;
    vec4 SegmentStart[256];
    vec4 SegmentEnd[256];
    vec4 SegmentColor[256];
};

uniform sampler2D DepthSampler;

layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 fragColor;

const float MINIMUM_FILTER_WIDTH = 0.75;
const float MINIMUM_DEPTH_TOLERANCE = 0.00002;

void main() {
    vec2 nativePixel = texCoord * TargetInfo.xy;
    if (any(lessThan(nativePixel, LocalInfo.xy))
        || any(greaterThanEqual(nativePixel, LocalInfo.xy + LocalInfo.zw))) {
        discard;
    }

    int segmentCount = int(DrawInfo.x + 0.5);
    float sceneDepth = texture(DepthSampler, texCoord + DepthInfo.xy).r;
    float bestAlpha = 0.0;
    vec3 bestColor = vec3(0.0);
    for (int index = 0; index < 256; ++index) {
        if (index >= segmentCount) {
            break;
        }
        vec2 start = SegmentStart[index].xy;
        vec2 end = SegmentEnd[index].xy;
        vec2 delta = end - start;
        float squaredLength = dot(delta, delta);
        float amount = squaredLength > 0.000001
            ? clamp(dot(nativePixel - start, delta) / squaredLength, 0.0, 1.0)
            : 0.0;
        float distanceToLine = length(nativePixel - mix(start, end, amount));
        float halfLineWidth = SegmentStart[index].w * 0.5;
        float filterWidth = max(fwidth(distanceToLine) * 1.25, MINIMUM_FILTER_WIDTH);
        float coverage = clamp(
            0.5 - (distanceToLine - halfLineWidth) / filterWidth,
            0.0,
            1.0
        );
        if (coverage <= 0.0) {
            continue;
        }

        float lineDepth = mix(SegmentStart[index].z, SegmentEnd[index].z, amount);
        float tolerance = max(
            MINIMUM_DEPTH_TOLERANCE,
            max(abs(sceneDepth), abs(lineDepth)) * 0.000004
        );
#ifdef SCULK_REVERSE_DEPTH
        float occlusion = sceneDepth - lineDepth;
#else
        float occlusion = lineDepth - sceneDepth;
#endif
        float depthCoverage = 1.0 - smoothstep(
            tolerance,
            2.0 * tolerance,
            occlusion
        );
        float alpha = SegmentColor[index].a * coverage * depthCoverage;
        if (alpha > bestAlpha) {
            bestAlpha = alpha;
            bestColor = SegmentColor[index].rgb;
        }
    }

    fragColor = vec4(bestColor * bestAlpha, bestAlpha);
    if (fragColor.a <= 0.0) {
        discard;
    }
}
