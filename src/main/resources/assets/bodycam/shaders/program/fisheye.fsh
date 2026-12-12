#version 150

uniform sampler2D DiffuseSampler;
in vec2 texCoord;
out vec4 fragColor;

void main() {
    // Центр экрана в (0,0), диапазон от -1 до 1
    vec2 uv = texCoord * 2.0 - 1.0;

    // Учитываем соотношение сторон 16:9
    vec2 aspectUV = vec2(uv.x * 1.25, uv.y);
    float r2 = dot(aspectUV, aspectUV);

    // Выраженный изгиб камеры с точным подгоном масштаба под края экрана:
    // В самом дальнем углу (r2 = 2.5625) множитель равен ровно 1.0, поэтому нет ни черных рамок, ни штрихкода!
    float strength = 0.22;
    float k = strength * 0.65; // 0.143
    float zoom = 1.0 - (k * 2.5625); // 0.6335

    vec2 warped = uv * (zoom + k * r2);
    vec2 finalUV = warped * 0.5 + 0.5;

    fragColor = texture(DiffuseSampler, finalUV);
}
