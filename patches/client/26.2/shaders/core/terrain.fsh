#version 330

#moj_import <minecraft:fog.glsl>
#moj_import <minecraft:globals.glsl>
#moj_import <minecraft:chunksection.glsl>
#moj_import <minecraft:texture_sampling.glsl>

uniform sampler2D Sampler0;
in float sphericalVertexDistance;
in float cylindricalVertexDistance;
in vec4 vertexColor;
in vec2 texCoord0;
out vec4 fragColor;

void main() {
    vec2 texelSize = 1.0 / TextureSize;
    vec4 sampled = UseRgss == 1
        ? sampleRGSS(Sampler0, texCoord0, texelSize)
        : sampleNearest(Sampler0, texCoord0, texelSize);
    vec4 shaded = sampled * vertexColor;
    shaded.rgb = mix(FogColor.rgb, shaded.rgb, ChunkVisibility);
#ifdef ALPHA_CUTOUT
    if (shaded.a < ALPHA_CUTOUT) {
        discard;
    }
#endif
    fragColor = apply_fog(shaded, sphericalVertexDistance, cylindricalVertexDistance,
        FogEnvironmentalStart, FogEnvironmentalEnd, FogRenderDistanceStart,
        FogRenderDistanceEnd, FogColor);
}
