#version 300 es
// Tints detected marking pixels, colour-coded by class (white vs yellow), alpha-blended over camera.
precision mediump float;

in vec2 v_TexCoord;
uniform sampler2D u_Mask;       // R8: 0 = bg, 1/255 = white marking, 2/255 = yellow marking
uniform vec3 u_ColorWhite;      // colour for white-class pixels
uniform vec3 u_ColorYellow;     // colour for yellow-class pixels
uniform float u_Alpha;          // overlay opacity
out vec4 o_FragColor;

void main() {
    float v = texture(u_Mask, v_TexCoord).r * 255.0;
    if (v < 0.5) discard;                 // background
    vec3 c = (v < 1.5) ? u_ColorWhite : u_ColorYellow;
    o_FragColor = vec4(c, u_Alpha);
}
