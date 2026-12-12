#version 150

uniform sampler2D DiffuseSampler;
in vec2 texCoord;
out vec4 fragColor;

void main() {
    // Центр экрана в (0,0), диапазон от -1 до 1
    vec2 uv = texCoord * 2.0 - 1.0;

    // Учитываем соотношение сторон 16:9 для правильной сферической выпуклости
    vec2 aspectUV = vec2(uv.x * 1.25, uv.y);
    float r2 = dot(aspectUV, aspectUV);

    // Выраженный оптический изгиб («рыбий глаз» / выпуклая линза экшн-камеры)
    float strength = 0.22;
    float zoom = 1.0 - strength * 0.52;
    vec2 warped = uv * (zoom + strength * r2 * 0.65);

    vec2 finalUV = clamp(warped * 0.5 + 0.5, 0.001, 0.999);
    fragColor = texture(DiffuseSampler, finalUV);
}
