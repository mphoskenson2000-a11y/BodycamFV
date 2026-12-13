#version 150

uniform sampler2D DiffuseSampler;
uniform float Thermal;

in vec2 texCoord;
out vec4 fragColor;

void main() {
    vec2 center = vec2(0.5, 0.5);
    vec2 uv = texCoord - center;

    // Сильно выраженный, сразу заметный рыбий глаз (сверхширокоугольный объектив 180°)
    float r2 = dot(uv, uv);
    float distortion = 1.0 + 1.35 * r2 + 0.65 * r2 * r2;
    float zoom = 0.67;
    vec2 distortedUV = center + uv * distortion * zoom;

    // Хроматическая аберрация по краям линзы
    float edge = clamp((r2 - 0.06) / 0.44, 0.0, 1.0);
    float edgeFactor = edge * edge * (3.0 - 2.0 * edge);
    vec2 caOffset = uv * (0.020 * edgeFactor * (1.0 - Thermal * 0.8));

    vec2 uvR = clamp(distortedUV + caOffset, 0.001, 0.999);
    vec2 uvG = clamp(distortedUV, 0.001, 0.999);
    vec2 uvB = clamp(distortedUV - caOffset, 0.001, 0.999);

    vec3 col = vec3(
        texture(DiffuseSampler, uvR).r,
        texture(DiffuseSampler, uvG).g,
        texture(DiffuseSampler, uvB).b
    );

    // Чёрно-белый высококонтрастный тепловизор (White Hot)
    float luma = dot(col, vec3(0.299, 0.587, 0.114));
    float thermalGray = clamp((luma - 0.10) * 1.40, 0.04, 1.0);
    float hotMask = step(0.80, luma);
    float hotBoost = clamp(0.90 + (luma - 0.80) * 1.5, 0.90, 1.0);
    thermalGray = mix(thermalGray, hotBoost, hotMask);

    col = mix(col, vec3(thermalGray), clamp(Thermal, 0.0, 1.0));

    // Затемнение оправы широкоугольной линзы по углам
    float lensVig = 1.0 - clamp((r2 - 0.35) / 0.22, 0.0, 1.0) * 0.75;
    fragColor = vec4(col * lensVig, 1.0);
}
