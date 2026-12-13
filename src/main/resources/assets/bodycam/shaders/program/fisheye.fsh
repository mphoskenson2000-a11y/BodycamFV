#version 150

uniform sampler2D DiffuseSampler;

in vec2 texCoord;
out vec4 fragColor;

void main() {
    vec2 center = vec2(0.5, 0.5);
    vec2 uv = texCoord - center;

    // Усиленный рыбий глаз AXON Body 3 (без smoothstep — 100% совместимо с OpenGL Minecraft)
    float r2 = dot(uv, uv);
    float distortion = 1.0 + 0.34 * r2 + 0.14 * r2 * r2;
    float zoom = 0.87;

    vec2 distortedUV = center + uv * distortion * zoom;

    // Плавная хроматическая аберрация по краям экрана
    float edge = clamp((r2 - 0.15) / 0.55, 0.0, 1.0);
    float edgeFactor = edge * edge * (3.0 - 2.0 * edge);
    vec2 caOffset = uv * (0.0085 * edgeFactor);

    vec2 uvR = clamp(distortedUV + caOffset, 0.001, 0.999);
    vec2 uvG = clamp(distortedUV, 0.001, 0.999);
    vec2 uvB = clamp(distortedUV - caOffset, 0.001, 0.999);

    float r = texture(DiffuseSampler, uvR).r;
    float g = texture(DiffuseSampler, uvG).g;
    float b = texture(DiffuseSampler, uvB).b;

    fragColor = vec4(r, g, b, 1.0);
}
