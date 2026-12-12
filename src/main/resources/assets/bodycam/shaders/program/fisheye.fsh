#version 150

uniform sampler2D DiffuseSampler;
in vec2 texCoord;
out vec4 fragColor;

void main() {
    // Центр экрана в (0,0), диапазон от -1 до 1
    vec2 uv = texCoord * 2.0 - 1.0;

    // Учитываем соотношение сторон экрана, чтобы линза была круглой, а не вытянутой
    vec2 aspectUV = vec2(uv.x * 1.15, uv.y);
    float r2 = dot(aspectUV, aspectUV);

    // Мягкая оптическая дисторсия реального объектива (центр ровный, плавный изгиб только к краям)
    float k1 = 0.062;
    float k2 = 0.014;
    float distortion = 1.0 - (k1 * 0.42) + (k1 * r2) + (k2 * r2 * r2);
    vec2 warped = uv * distortion;

    // Едва заметная микро-аберрация стекла только на самой периферии
    float edgeMask = smoothstep(0.35, 1.45, r2);
    float aberration = 0.00085 * edgeMask;

    vec2 uvR = (warped * (1.0 + aberration)) * 0.5 + 0.5;
    vec2 uvG = warped * 0.5 + 0.5;
    vec2 uvB = (warped * (1.0 - aberration)) * 0.5 + 0.5;

    vec3 col;
    col.r = texture(DiffuseSampler, clamp(uvR, 0.001, 0.999)).r;
    col.g = texture(DiffuseSampler, clamp(uvG, 0.001, 0.999)).g;
    col.b = texture(DiffuseSampler, clamp(uvB, 0.001, 0.999)).b;

    // Благородная цветокоррекция Bodycam: легкое приглушение кислотных цветов + кинематографичный контраст
    float luma = dot(col, vec3(0.299, 0.587, 0.114));
    col = mix(vec3(luma), col, 0.84); // Десатурация на 16%
    col = pow(max(col, vec3(0.0)), vec3(1.06)); // Чуть более глубокие тени
    col *= vec3(0.96, 0.99, 1.03); // Легкий холодный оттенок сенсора камеры

    // Естественная оптическая виньетка (затемнение по периметру объектива)
    float vignette = 1.0 - smoothstep(0.55, 1.65, r2) * 0.42;
    col *= vignette;

    fragColor = vec4(col, 1.0);
}
