precision highp float;
precision highp int;
in vec2 uv;
in vec2 screenUv;
uniform highp sampler3D lut;
uniform float amount;
out vec4 pixel;

#ifdef CAMERA_INPUT
uniform highp samplerExternalOES cameraTexture;
vec3 sourceAt(vec2 point) {
    return texture(cameraTexture,point).rgb;
}
#else
uniform float phase;
const vec3 bars[8] = vec3[8](
    vec3(48,48,48), vec3(192,64,32), vec3(64,160,80), vec3(32,32,224),
    vec3(128,128,128), vec3(24,184,204), vec3(192,176,40), vec3(250,250,250)
);
vec3 sourceAt(vec2 point) {
    if (point.y < 0.12) return vec3(fract(point.x + phase));
    return bars[clamp(int(floor(point.x*8.0)),0,7)] / 255.0;
}
#endif

uniform vec4 primary;
uniform float tint;
uniform float grainSize;
uniform vec4 optics; // grain, bloom, halation, vignette
uniform vec2 texel;
uniform float frameSeed;
#ifdef CLIP_RENDER
uniform vec2 clipPixels;
uniform mat2 rotation;
#endif
vec3 bright(vec2 p) {
    vec3 c=sourceAt(clamp(p,0.0,1.0));
    return c*smoothstep(0.55,0.98,dot(c,vec3(0.2126,0.7152,0.0722)));
}
vec3 transformColor(vec3 c) {
    if (amount > 0.0) {
        float edge=float(textureSize(lut,0).x);
        vec3 coord=(clamp(c,0.0,1.0)*(edge-1.0)+0.5)/edge;
        c=mix(c,texture(lut,coord).rgb,amount);
    }
    if(tint!=0.0 || any(notEqual(primary,vec4(0.0)))) {
        c=(c-0.45)*(1.0+0.65*primary.x)+0.45;
        c*=vec3(1.0+0.16*primary.z+0.06*tint,1.0-0.12*tint,1.0-0.16*primary.z+0.06*tint);
        float l=dot(c,vec3(0.2126,0.7152,0.0722));
        c=clamp(mix(vec3(l),c,1.0+primary.y),0.0,1.0);
        c=mix(c,vec3(0.18)+c*0.73,primary.w);
    }
    if(optics.y+optics.z>0.0) {
        vec2 d=texel*3.0;
        vec2 f=texel*7.0;
        vec3 glow=(bright(uv+d)+bright(uv-d)+bright(uv+vec2(-d.x,d.y))+bright(uv+vec2(d.x,-d.y))+
            bright(uv+vec2(f.x,0))+bright(uv-vec2(f.x,0))+bright(uv+vec2(0,f.y))+bright(uv-vec2(0,f.y)))*0.125;
        vec3 light=optics.y*glow*0.38+optics.z*vec3(0.65,0.15,0.03)*dot(glow,vec3(0.25,0.65,0.10));
        c+=(1.0-c)*light;
    }
#ifdef CLIP_RENDER
    vec2 stored=rotation*(screenUv-0.5)+0.5;
    vec2 local=vec2(stored.x,1.0-stored.y);
    vec2 pixelPos=local*clipPixels;
#else
    vec2 local=uv;
    vec2 pixelPos=uv/texel;
#endif
    if(optics.w>0.0)c*=1.0-optics.w*0.68*smoothstep(0.12,0.72,length(local-0.5));
    if(optics.x>0.0) {
        vec3 h=fract(vec3(floor(pixelPos/max(1.0,grainSize)),frameSeed)*vec3(0.1031,0.1030,0.0973));
        h+=dot(h,h.yzx+33.33);
        float noise=fract((h.x+h.y)*h.z)-0.5;
        float y=dot(c,vec3(0.2126,0.7152,0.0722));
        c+=noise*optics.x*0.16*(0.2+3.2*y*(1.0-y));
    }
    return clamp(c,0.0,1.0);
}
