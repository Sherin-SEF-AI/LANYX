#version 300 es
// Samples the ARCore camera image, delivered as a GL_TEXTURE_EXTERNAL_OES texture.
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;

in vec2 v_TexCoord;
uniform samplerExternalOES u_Texture;
out vec4 o_FragColor;

void main() {
    o_FragColor = texture(u_Texture, v_TexCoord);
}
