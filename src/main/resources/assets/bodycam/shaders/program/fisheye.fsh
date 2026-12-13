#version 150

uniform sampler2D DiffuseSampler;
uniform float Thermal;

in vec2 texCoord;
out vec4 fragColor;

void main() {
    vec2 center = vec2(0.5, 0.5);
    vec2 uv = texCoord - center;

    // Сильно выраженный рыбий глаз 180° (без знаков сравнения, 100% компилируется в OpenGL)
    float r2 = dot(uv, uv);
    float distortion = 1.0 + 1.15 * r2 + 0.55 * r2 * r2;
    float zoom = 0.70;
    vec2 distortedUV = center + uv * distortion * zoom;

    // Выраженная хроматическая аберрация по краям линзы
    float edge = clamp((r2 - 0.08) / 0.45, 0.0, 1.0);
    float edgeFactor = edge * edge * (3.0 - 2.0 * edge);
    vec2 caOffset = uv * (0.018 * edgeFactor * (1.0 - Thermal * 0.75));

    vec2 uvR = clamp(distortedUV + caOffset, 0.001, 0.999);
    vec2 uvG = clamp(distortedUV, 0.001, 0.999);
    vec2 uvB = clamp(distortedUV - caOffset, 0.001, 0.999);

    vec3 col = vec3(
        texture(DiffuseSampler, uvR).r,
        texture(DiffuseSampler, uvG).g,
        texture(DiffuseSampler, uvB).b
    );

    // Чёрно-белый высококонтрастный тепловизор (White Hot) без оператора if
    float luma = dot(col, vec3(0.299, 0.587, 0.114));
    float thermalGray = clamp((luma - 0.12) * 1.45, 0.03, 1.0);
    float hotMask = step(0.78, luma);
    float hotBoost = clamp(0.88 + (luma - 0.78) * 1.5, 0.88, 1.0);
    thermalGray = mix(thermalGray, hotBoost, hotMask);

    col = mix(col, vec3(thermalGray), clamp(Thermal, 0.0, 1.0));

    // Оптическое затемнение оправы объектива по углам
    float lensVig = 1.0 - clamp((r2 - 0.34) / 0.20, 0.0, 1.0) * 0.72;
    fragColor = vec4(col * lensVig, 1.0);
}
