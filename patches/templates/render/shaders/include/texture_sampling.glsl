#ifndef MINECRAFT_TEXTURE_SAMPLING_GLSL
#define MINECRAFT_TEXTURE_SAMPLING_GLSL

float sculkStableMipBias(vec2 du, vec2 dv, vec2 pixelSize) {
    float minimumTexelSize = max(min(pixelSize.x, pixelSize.y), 0.0000001);
    float minorDerivative = min(length(du), length(dv));
    float majorDerivative = max(length(du), length(dv));
    float footprint = sqrt(max(minorDerivative * majorDerivative, 0.0)) / minimumTexelSize;
    return smoothstep(1.25, 4.0, footprint) * 0.55;
}

vec4 sampleNearest(
    sampler2D source,
    vec2 uv,
    vec2 pixelSize,
    vec2 du,
    vec2 dv,
    vec2 texelScreenSize
) {
    vec2 uvTexelCoordinates = uv / pixelSize;
    vec2 texelCenter = round(uvTexelCoordinates) - 0.5;
    vec2 texelOffset = uvTexelCoordinates - texelCenter;
    texelOffset = (texelOffset - 0.5) * pixelSize / texelScreenSize + 0.5;
    texelOffset = clamp(texelOffset, 0.0, 1.0);
    vec2 stableUv = (texelCenter + texelOffset) * pixelSize;
    float derivativeScale = exp2(sculkStableMipBias(du, dv, pixelSize));
    return textureGrad(source, stableUv, du * derivativeScale, dv * derivativeScale);
}

vec4 sampleNearest(sampler2D source, vec2 uv, vec2 pixelSize) {
    vec2 du = dFdx(uv);
    vec2 dv = dFdy(uv);
    vec2 texelScreenSize = max(sqrt(du * du + dv * dv), vec2(0.0000001));
    return sampleNearest(source, uv, pixelSize, du, dv, texelScreenSize);
}

vec4 sampleRGSS(sampler2D source, vec2 uv, vec2 pixelSize) {
    vec2 du = dFdx(uv);
    vec2 dv = dFdy(uv);
    vec2 texelScreenSize = max(sqrt(du * du + dv * dv), vec2(0.0000001));
    float footprint = max(texelScreenSize.x, texelScreenSize.y);
    float minimumPixelSize = max(min(pixelSize.x, pixelSize.y), 0.0000001);
    float blendFactor = smoothstep(minimumPixelSize, minimumPixelSize * 2.0, footprint);

    float minorDerivative = min(length(du), length(dv));
    float majorDerivative = max(length(du), length(dv));
    float effectiveDerivative = sqrt(max(minorDerivative * majorDerivative, 0.0));
    float mipLevel = max(0.0, log2(max(effectiveDerivative, minimumPixelSize) / minimumPixelSize));
    mipLevel += sculkStableMipBias(du, dv, pixelSize);
    float lowerMip = floor(mipLevel);
    float upperMip = lowerMip + 1.0;
    float mipBlend = fract(mipLevel);

    const vec2 offsets[4] = vec2[](
        vec2(0.125, 0.375),
        vec2(-0.125, -0.375),
        vec2(0.375, -0.125),
        vec2(-0.375, 0.125)
    );
    vec4 lowerColor = vec4(0.0);
    vec4 upperColor = vec4(0.0);
    for (int index = 0; index < 4; ++index) {
        vec2 sampleUv = uv + offsets[index] * pixelSize;
        lowerColor += textureLod(source, sampleUv, lowerMip);
        upperColor += textureLod(source, sampleUv, upperMip);
    }
    vec4 rgssColor = mix(lowerColor, upperColor, mipBlend) * 0.25;
    vec4 nearestColor = sampleNearest(source, uv, pixelSize, du, dv, texelScreenSize);
    return mix(nearestColor, rgssColor, blendFactor);
}

#endif
