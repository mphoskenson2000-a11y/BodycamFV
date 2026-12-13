#version 150

uniform sampler2D DiffuseSampler;

in vec2 texCoord;
out vec4 fragColor;

void main() {
    vec2 center = vec2(0.5, 0.5);
    vec2 uv = texCoord - center;

    // Усиленная дисторсия широкоугольной линзы AXON Body 3 (более выраженный рыбий глаз)
    float r2 = dot(uv, uv);
    float distortion = 1.0 + 0.34 * r2 + 0.14 * r2 * r2;
    float zoom = 0.87;

    vec2 distortedUV = center + uv * distortion * zoom;

    // Лёгкая хроматическая аберрация на самой кромке линзы
    float edgeFactor = smoothstep(0.18, 0.72, r2);
    vec2 caOffset = uv * (0.0085 * edgeFactor);

    vec2 uvR = clamp(distortedUV + caOffset, 0.001, 0.999);
    vec2 uvG = clamp(distortedUV, 0.001, 0.999);
    vec2 uvB = clamp(distortedUV - caOffset, 0.001, 0.999);

    float r = texture(DiffuseSampler, uvR).r;
    float g = texture(DiffuseSampler, uvG).g;
    float b = texture(DiffuseSampler, uvB).b;

    fragColor = vec4(r, g, b, 1.0);
}
