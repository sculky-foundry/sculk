#version 330
#extension GL_ARB_separate_shader_objects : require

layout(std140) uniform Projection {
    mat4 ProjMat;
};

layout(std140) uniform TemporalData {
    mat4 ReprojectionMat;
    vec4 TemporalParams;
};

uniform sampler2D InSampler;
uniform sampler2D DepthSampler;
uniform sampler2D HistorySampler;
uniform sampler2D HistoryDepthSampler;

layout(location = 0) in vec2 texCoord;

layout(location = 0) out vec4 fragColor;

const float DEPTH_CLEAR_EPSILON = 0.0000001;
const float FILTER_START_DISTANCE = 96.0;
const float FILTER_FULL_DISTANCE = 256.0;
const float TEMPORAL_MOTION_START_PIXELS = 1.5;
const float TEMPORAL_MOTION_END_PIXELS = 24.0;
const float TEMPORAL_VARIANCE_GAMMA = 1.25;
const float TEMPORAL_VARIANCE_GAMMA_MAX = 2.5;
const float TEMPORAL_VARIANCE_ADAPT_START = 0.02;
const float TEMPORAL_VARIANCE_ADAPT_END = 0.18;

float luminance(vec3 color) {
    return dot(color, vec3(0.2126, 0.7152, 0.0722));
}

vec3 rgbToYCoCg(vec3 color) {
    return vec3(
        dot(color, vec3(0.25, 0.5, 0.25)),
        (color.r - color.b) * 0.5,
        color.g * 0.5 - (color.r + color.b) * 0.25
    );
}

vec3 yCoCgToRgb(vec3 color) {
    float temporary = color.x - color.z;
    return vec3(temporary + color.y, color.x + color.z, temporary - color.y);
}

float clipDepth(float rawDepth) {
#ifdef SCULK_Z_ZERO_TO_ONE
    return rawDepth;
#else
    return rawDepth * 2.0 - 1.0;
#endif
}

bool hasGeometry(float depth) {
#ifdef SCULK_FORWARD_DEPTH
    return depth < 1.0 - DEPTH_CLEAR_EPSILON;
#else
    return depth > DEPTH_CLEAR_EPSILON;
#endif
}

float signedViewZ(float rawDepth) {
    float normalizedDepth = clipDepth(rawDepth);
    float numerator = ProjMat[3][2] - normalizedDepth * ProjMat[3][3];
    float denominator = normalizedDepth * ProjMat[2][3] - ProjMat[2][2];
    return numerator / denominator;
}

float viewDistance(float rawDepth, vec2 uv) {
    float z = signedViewZ(rawDepth);
    vec2 normalizedPosition = uv * 2.0 - 1.0;
    float clipW = ProjMat[2][3] * z + ProjMat[3][3];
    float x = (
        normalizedPosition.x * clipW
        - ProjMat[2][0] * z
        - ProjMat[3][0]
    ) / ProjMat[0][0];
    float y = (
        normalizedPosition.y * clipW
        - ProjMat[2][1] * z
        - ProjMat[3][1]
    ) / ProjMat[1][1];
    return length(vec3(x, y, z));
}

void selectRepresentativeSample(
    inout float representativeDepth,
    inout vec2 representativeUv,
    float candidateDepth,
    vec2 candidateUv
) {
#ifdef SCULK_FORWARD_DEPTH
    if (candidateDepth < representativeDepth) {
#else
    if (candidateDepth > representativeDepth) {
#endif
        representativeDepth = candidateDepth;
        representativeUv = candidateUv;
    }
}

void main() {
    vec2 pixel = 1.0 / vec2(textureSize(InSampler, 0));
    float centerDepth = texture(DepthSampler, texCoord).r;
    bool centerHasGeometry = hasGeometry(centerDepth);
    float representativeDepth = centerDepth;
    vec2 representativeUv = texCoord;

    if (!centerHasGeometry) {
        selectRepresentativeSample(
            representativeDepth,
            representativeUv,
            texture(DepthSampler, texCoord + vec2(pixel.x, 0.0)).r,
            texCoord + vec2(pixel.x, 0.0)
        );
        selectRepresentativeSample(
            representativeDepth,
            representativeUv,
            texture(DepthSampler, texCoord - vec2(pixel.x, 0.0)).r,
            texCoord - vec2(pixel.x, 0.0)
        );
        selectRepresentativeSample(
            representativeDepth,
            representativeUv,
            texture(DepthSampler, texCoord + vec2(0.0, pixel.y)).r,
            texCoord + vec2(0.0, pixel.y)
        );
        selectRepresentativeSample(
            representativeDepth,
            representativeUv,
            texture(DepthSampler, texCoord - vec2(0.0, pixel.y)).r,
            texCoord - vec2(0.0, pixel.y)
        );
    }

    vec4 center = texture(InSampler, texCoord);
    if (!hasGeometry(representativeDepth)) {
        fragColor = center;
        return;
    }

    float radialDistance = viewDistance(representativeDepth, texCoord);
    float distanceWeight = smoothstep(
        FILTER_START_DISTANCE,
        FILTER_FULL_DISTANCE,
        radialDistance
    );
    if (distanceWeight <= 0.0) {
        fragColor = center;
        return;
    }

    float sampleRadius = mix(0.85, 1.25, smoothstep(
        FILTER_START_DISTANCE,
        512.0,
        radialDistance
    ));
    vec2 samplePixel = pixel * sampleRadius;
    vec4 north = texture(InSampler, texCoord + vec2(0.0, samplePixel.y));
    vec4 south = texture(InSampler, texCoord - vec2(0.0, samplePixel.y));
    vec4 east = texture(InSampler, texCoord + vec2(samplePixel.x, 0.0));
    vec4 west = texture(InSampler, texCoord - vec2(samplePixel.x, 0.0));
    vec4 northEast = texture(InSampler, texCoord + samplePixel);
    vec4 northWest = texture(InSampler, texCoord + vec2(-samplePixel.x, samplePixel.y));
    vec4 southEast = texture(InSampler, texCoord + vec2(samplePixel.x, -samplePixel.y));
    vec4 southWest = texture(InSampler, texCoord - samplePixel);

    float centerLuma = luminance(center.rgb);
    float northLuma = luminance(north.rgb);
    float southLuma = luminance(south.rgb);
    float eastLuma = luminance(east.rgb);
    float westLuma = luminance(west.rgb);
    float northEastLuma = luminance(northEast.rgb);
    float northWestLuma = luminance(northWest.rgb);
    float southEastLuma = luminance(southEast.rgb);
    float southWestLuma = luminance(southWest.rgb);
    float cardinalMinimumLuma = min(min(northLuma, southLuma), min(eastLuma, westLuma));
    float diagonalMinimumLuma = min(
        min(northEastLuma, northWestLuma),
        min(southEastLuma, southWestLuma)
    );
    float cardinalMaximumLuma = max(max(northLuma, southLuma), max(eastLuma, westLuma));
    float diagonalMaximumLuma = max(
        max(northEastLuma, northWestLuma),
        max(southEastLuma, southWestLuma)
    );
    float minimumLuma = min(centerLuma, min(cardinalMinimumLuma, diagonalMinimumLuma));
    float maximumLuma = max(centerLuma, max(cardinalMaximumLuma, diagonalMaximumLuma));

    vec3 cardinalMinimum = min(min(north.rgb, south.rgb), min(east.rgb, west.rgb));
    vec3 diagonalMinimum = min(
        min(northEast.rgb, northWest.rgb),
        min(southEast.rgb, southWest.rgb)
    );
    vec3 cardinalMaximum = max(max(north.rgb, south.rgb), max(east.rgb, west.rgb));
    vec3 diagonalMaximum = max(
        max(northEast.rgb, northWest.rgb),
        max(southEast.rgb, southWest.rgb)
    );
    vec3 localMinimum = min(center.rgb, min(cardinalMinimum, diagonalMinimum));
    vec3 localMaximum = max(center.rgb, max(cardinalMaximum, diagonalMaximum));
    vec3 centerYCoCg = rgbToYCoCg(center.rgb);
    vec3 northYCoCg = rgbToYCoCg(north.rgb);
    vec3 southYCoCg = rgbToYCoCg(south.rgb);
    vec3 eastYCoCg = rgbToYCoCg(east.rgb);
    vec3 westYCoCg = rgbToYCoCg(west.rgb);
    vec3 northEastYCoCg = rgbToYCoCg(northEast.rgb);
    vec3 northWestYCoCg = rgbToYCoCg(northWest.rgb);
    vec3 southEastYCoCg = rgbToYCoCg(southEast.rgb);
    vec3 southWestYCoCg = rgbToYCoCg(southWest.rgb);
    vec3 neighborhoodMean = (
        centerYCoCg
        + northYCoCg + southYCoCg + eastYCoCg + westYCoCg
        + northEastYCoCg + northWestYCoCg + southEastYCoCg + southWestYCoCg
    ) / 9.0;
    vec3 neighborhoodSecondMoment = (
        centerYCoCg * centerYCoCg
        + northYCoCg * northYCoCg + southYCoCg * southYCoCg
        + eastYCoCg * eastYCoCg + westYCoCg * westYCoCg
        + northEastYCoCg * northEastYCoCg + northWestYCoCg * northWestYCoCg
        + southEastYCoCg * southEastYCoCg + southWestYCoCg * southWestYCoCg
    ) / 9.0;
    vec3 rgbRangeVector = localMaximum - localMinimum;
    float rgbRange = max(rgbRangeVector.r, max(rgbRangeVector.g, rgbRangeVector.b));
    float edgeRange = max(maximumLuma - minimumLuma, rgbRange * 0.65);
    float edgeThreshold = max(0.018, maximumLuma * 0.055);
    if (edgeRange <= edgeThreshold) {
        fragColor = center;
        return;
    }

    vec3 gaussianAverage = (
        center.rgb * 2.0
        + (north.rgb + south.rgb + east.rgb + west.rgb) * 1.0
        + northEast.rgb + northWest.rgb + southEast.rgb + southWest.rgb
    ) / 10.0;
    vec2 gradient = vec2(
        (northEastLuma + 2.0 * eastLuma + southEastLuma)
            - (northWestLuma + 2.0 * westLuma + southWestLuma),
        (northWestLuma + 2.0 * northLuma + northEastLuma)
            - (southWestLuma + 2.0 * southLuma + southEastLuma)
    );
    float gradientLength = length(gradient);
    vec3 edgeTangentAverage = gaussianAverage;
    if (gradientLength > 0.0001) {
        vec2 edgeTangent = vec2(-gradient.y, gradient.x) / gradientLength;
        edgeTangentAverage = 0.5 * (
            texture(InSampler, texCoord + edgeTangent * samplePixel).rgb
            + texture(InSampler, texCoord - edgeTangent * samplePixel).rgb
        );
    }

    vec3 filtered = clamp(mix(gaussianAverage, edgeTangentAverage, 0.15), localMinimum, localMaximum);
    float edgeWeight = smoothstep(edgeThreshold, edgeThreshold + 0.02, edgeRange);
    bool historyUsable = TemporalParams.x > 0.5
        && hasGeometry(representativeDepth);
    vec2 historyUv = representativeUv;
    float expectedHistoryDepth = representativeDepth;
    if (historyUsable) {
        vec4 previousClip = ReprojectionMat * vec4(
            representativeUv * 2.0 - 1.0,
            clipDepth(representativeDepth),
            1.0
        );
        historyUsable = abs(previousClip.w) > 0.000001;
        if (historyUsable) {
            vec3 previousNdc = previousClip.xyz / previousClip.w;
            historyUv = previousNdc.xy * 0.5 + 0.5;
#ifdef SCULK_Z_ZERO_TO_ONE
            expectedHistoryDepth = previousNdc.z;
#else
            expectedHistoryDepth = previousNdc.z * 0.5 + 0.5;
#endif
            historyUsable = all(greaterThanEqual(historyUv, vec2(0.0)))
                && all(lessThanEqual(historyUv, vec2(1.0)))
                && expectedHistoryDepth >= 0.0
                && expectedHistoryDepth <= 1.0;
        }
    }

    vec3 history = texture(HistorySampler, historyUv).rgb;
    vec3 neighborhoodDeviation = sqrt(max(
        neighborhoodSecondMoment - neighborhoodMean * neighborhoodMean,
        vec3(0.0)
    ));
    vec3 historyYCoCg = rgbToYCoCg(history);
    float varianceGamma = mix(
        TEMPORAL_VARIANCE_GAMMA,
        TEMPORAL_VARIANCE_GAMMA_MAX,
        smoothstep(
            TEMPORAL_VARIANCE_ADAPT_START,
            TEMPORAL_VARIANCE_ADAPT_END,
            neighborhoodDeviation.x
        )
    );
    vec3 clippedHistoryYCoCg = clamp(
        historyYCoCg,
        neighborhoodMean - varianceGamma * neighborhoodDeviation,
        neighborhoodMean + varianceGamma * neighborhoodDeviation
    );
    vec3 clampedHistory = clamp(
        yCoCgToRgb(clippedHistoryYCoCg),
        localMinimum,
        localMaximum
    );
    float historyDepth = texture(HistoryDepthSampler, historyUv).r;
    float reprojectionDistancePixels = length((historyUv - texCoord) / pixel);
    float motionConfidence = 1.0 - smoothstep(
        TEMPORAL_MOTION_START_PIXELS,
        TEMPORAL_MOTION_END_PIXELS,
        reprojectionDistancePixels
    );
    float depthConfidence = 0.0;
    if (!historyUsable || !hasGeometry(historyDepth)) {
        depthConfidence = 0.0;
    } else {
        float expectedHistoryViewZ = signedViewZ(expectedHistoryDepth);
        float historyViewZ = signedViewZ(historyDepth);
        float viewDepthTolerance = max(0.25, abs(expectedHistoryViewZ) * 0.0025);
        depthConfidence = 1.0 - smoothstep(
            viewDepthTolerance,
            viewDepthTolerance * 2.0,
            abs(historyViewZ - expectedHistoryViewZ)
        );
    }

    float temporalDelta = max(
        abs(centerLuma - luminance(clampedHistory)),
        length(centerYCoCg.yz - rgbToYCoCg(clampedHistory).yz) * 0.5
    );
    float temporalInstability = smoothstep(0.008, 0.045, temporalDelta)
        * (1.0 - smoothstep(0.12, 0.30, temporalDelta));
    float shimmerConfidence = distanceWeight
        * edgeWeight
        * temporalInstability
        * depthConfidence;
    float spatialWeight = shimmerConfidence * 0.10;
    float temporalWeight = shimmerConfidence * mix(0.78, 0.90, motionConfidence);
    vec3 spatiallyResolved = mix(center.rgb, filtered, spatialWeight);
    fragColor = vec4(mix(spatiallyResolved, clampedHistory, temporalWeight), center.a);
}
