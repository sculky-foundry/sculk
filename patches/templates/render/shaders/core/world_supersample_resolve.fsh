#version 330
#extension GL_ARB_separate_shader_objects : require

uniform sampler2D InSampler;

layout(location = 0) in vec2 texCoord;
layout(location = 0) out vec4 fragColor;

vec4 fetchClamped(ivec2 coordinate, ivec2 maximumCoordinate) {
    return texelFetch(InSampler, clamp(coordinate, ivec2(0), maximumCoordinate), 0);
}

vec4 cubicWeights(float phase) {
    float phase2 = phase * phase;
    float phase3 = phase2 * phase;
    return vec4(
        -0.5 * phase + phase2 - 0.5 * phase3,
        1.0 - 2.5 * phase2 + 1.5 * phase3,
        0.5 * phase + 2.0 * phase2 - 1.5 * phase3,
        -0.5 * phase2 + 0.5 * phase3
    );
}

void main() {
    ivec2 sourceSize = textureSize(InSampler, 0);
    vec2 sourcePosition = texCoord * vec2(sourceSize) - vec2(0.5);
    ivec2 sourceBase = ivec2(floor(sourcePosition));
    ivec2 maximumCoordinate = sourceSize - ivec2(1);
    vec4 weightsX = cubicWeights(fract(sourcePosition.x));
    vec4 weightsY = cubicWeights(fract(sourcePosition.y));
    vec4 resolved = vec4(0.0);
    vec4 neighborhoodMin = fetchClamped(sourceBase, maximumCoordinate);
    vec4 neighborhoodMax = neighborhoodMin;

    for (int y = 0; y < 4; ++y) {
        for (int x = 0; x < 4; ++x) {
            vec4 sampleColor = fetchClamped(
                sourceBase + ivec2(x - 1, y - 1),
                maximumCoordinate
            );
            resolved += sampleColor * weightsX[x] * weightsY[y];
            if (x >= 1 && x <= 2 && y >= 1 && y <= 2) {
                neighborhoodMin = min(neighborhoodMin, sampleColor);
                neighborhoodMax = max(neighborhoodMax, sampleColor);
            }
        }
    }

    fragColor = clamp(resolved, neighborhoodMin, neighborhoodMax);
}
