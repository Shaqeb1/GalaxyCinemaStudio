#version 300 es
precision highp float;
uniform mat2 rotation;
uniform mat4 textureMatrix;
out vec2 uv;
out vec2 screenUv;

void main() {
    vec2 corner = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    gl_Position = vec4(corner * 2.0 - 1.0, 0.0, 1.0);
    screenUv = corner;
    vec2 sensor = rotation * (corner - 0.5) + 0.5;
    uv = (textureMatrix * vec4(sensor, 0.0, 1.0)).xy;
}
