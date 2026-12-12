#version 150

uniform sampler2D DiffuseSampler;
in vec2 texCoord;
out vec4 fragColor;

void main() {
    // Переводим координаты в диапазон от -1 до 1 (центр экрана = 0,0)
    vec2 uv = texCoord * 2.0 - 1.0;

    // Сила выпуклости («рыбий глаз» / эффект старого телевизора).
    // Если захочешь еще сильнее — увеличь 0.16 до 0.22; если слабее — уменьши до 0.10.
    float strength = 0.16;
    float r2 = dot(uv, uv);

    // Бочкообразное искажение с легким зумом, чтобы не было черных дыр по углам
    vec2 distorted = uv * (1.0 - strength * 0.45 + strength * r2);

    // Хроматическая аберрация (легкое расслоение красного и синего по краям линзы)
    float aberration = 0.0025 * r2;
    vec2 uvR = (distorted * (1.0 + aberration)) * 0.5 + 0.5;
    vec2 uvG = distorted * 0.5 + 0.5;
    vec2 uvB = (distorted * (1.0 - aberration)) * 0.5 + 0.5;

    float r = texture(DiffuseSampler, clamp(uvR, 0.001, 0.999)).r;
    float g = texture(DiffuseSampler, clamp(uvG, 0.001, 0.999)).g;
    float b = texture(DiffuseSampler, clamp(uvB, 0.001, 0.999)).b;

    fragColor = vec4(r, g, b, 1.0);
}
