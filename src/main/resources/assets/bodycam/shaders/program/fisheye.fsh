#version 150

uniform sampler2D DiffuseSampler;
in vec2 texCoord;
out vec4 fragColor;

void main() {
    vec2 uv = texCoord * 2.0 - 1.0;

    // Учитываем соотношение сторон экрана
    vec2 aspectUV = vec2(uv.x * 1.25, uv.y);
    float r2 = dot(aspectUV, aspectUV);

    // Выраженный изгиб камеры с правильным зумом, чтобы не тянулись полосы по краям
    float strength = 0.22;
    float zoom = 1.0 - strength * 0.68;
    vec2 warped = uv * (zoom + strength * r2 * 0.65);

    vec2 finalUV = warped * 0.5 + 0.5;

    // Убираем эффект «штрихкода»: плавно затемняем край линзы вместо растягивания пикселей
    float borderX = smoothstep(0.0, 0.015, finalUV.x) * (1.0 - smoothstep(0.985, 1.0, finalUV.x));
    float borderY = smoothstep(0.0, 0.015, finalUV.y) * (1.0 - smoothstep(0.985, 1.0, finalUV.y));
    float lensMask = borderX * borderY;

    vec3 col = texture(DiffuseSampler, clamp(finalUV, 0.001, 0.999)).rgb * lensMask;
    fragColor = vec4(col, 1.0);
}
