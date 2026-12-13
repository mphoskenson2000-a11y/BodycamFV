#version 150

uniform sampler2D DiffuseSampler;

in vec2 texCoord;
out vec4 fragColor;

void main() {
    vec2 center = vec2(0.5, 0.5);
    vec2 uv = texCoord - center;

    // Мощный, сильно заметный эффект рыбьего глаза (сверхширокоугольная линза 170°)
    float r2 = dot(uv, uv);
    float distortion = 1.0 + 0.68 * r2 + 0.34 * r2 * r2;
    float zoom = 0.78;

    vec2 distortedUV = center + uv * distortion * zoom;

    // Сильная хроматическая аберрация по краям линзы
    float edge = clamp((r2 - 0.10) / 0.50, 0.0, 1.0);
    float edgeFactor = edge * edge * (3.0 - 2.0 * edge);
    vec2 caOffset = uv * (0.015 * edgeFactor);

    vec2 uvR = clamp(distortedUV + caOffset, 0.001, 0.999);
    vec2 uvG = clamp(distortedUV, 0.001, 0.999);
    vec2 uvB = clamp(distortedUV - caOffset, 0.001, 0.999);

    float r = texture(DiffuseSampler, uvR).r;
    float g = texture(DiffuseSampler, uvG).g;
    float b = texture(DiffuseSampler, uvB).b;

    // Лёгкое затемнение самых краёв оправы объектива
    float lensVig = 1.0 - clamp((r2 - 0.36) / 0.22, 0.0, 1.0) * 0.65;

    fragColor = vec4(vec3(r, g, b) * lensVig, 1.0);
}
