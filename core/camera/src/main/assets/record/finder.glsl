#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision highp float;
precision highp int;
in vec2 uv;
out vec4 colour;
uniform highp samplerExternalOES cameraTexture;
uniform highp sampler3D lut;
uniform mat4 transform;
uniform vec2 pixels;
// Output-buffer pixels, top-left origin. Zero extent uses the complete stream.
uniform vec4 printArea;
uniform int printTurn;
uniform float seed;
uniform bool rec709;
uniform bool swatch;
uniform vec4 surfaceFx;  // detail, clarity, softness, bloom
uniform vec4 textureFx;  // grain, size, sensor noise, shading
uniform float halation;

vec3 fromVideo(vec3 x) {
    vec3 l=mix(pow((x+.099)/1.099,vec3(1./.45)),x/4.5,lessThan(x,vec3(.081)));
    return mix(1.055*pow(l,vec3(1./2.4))-.055,l*12.92,lessThanEqual(l,vec3(.0031308)));
}
vec3 toVideo(vec3 x) {
    vec3 l=mix(pow((x+.055)/1.055,vec3(2.4)),x/12.92,lessThanEqual(x,vec3(.04045)));
    return mix(1.099*pow(l,vec3(.45))-.099,l*4.5,lessThan(l,vec3(.018)));
}
vec3 samplePrint(vec2 p){
    vec2 coord=(transform*vec4(clamp(p,0.,1.),0.,1.)).xy;
    vec3 x=clamp(texture(cameraTexture,coord).rgb,0.,1.);
    if(rec709)x=fromVideo(x);
    return texture(lut,(x*32.+.5)/33.).rgb;
}
float luminance(vec3 c){return dot(c,vec3(.2126,.7152,.0722));}
float lattice(ivec2 p,int t){
    uint h=uint(p.x)*374761393u+uint(p.y)*668265263u+uint(t)*2256822519u;
    h=(h^(h>>13u))*1274126177u;
    return float((h^(h>>16u))&65535u)/65535.-.5;
}
float grain(vec2 p,int t){
    ivec2 i=ivec2(p);
    vec2 a=fract(p);
    return mix(mix(lattice(i,t),lattice(i+ivec2(1,0),t),a.x),
               mix(lattice(i+ivec2(0,1),t),lattice(i+ivec2(1),t),a.x),a.y);
}
vec3 neighbour(vec2 p){
    if(printArea.z>0.){
        vec2 origin=vec2(printArea.x,pixels.y-printArea.y-printArea.w);
        vec2 local=uv*pixels-origin;
        if(all(greaterThanEqual(local,vec2(0.))) && all(lessThan(local,printArea.zw)))
            p=clamp(p,(origin+.5)/pixels,(origin+printArea.zw-.5)/pixels);
    }
    return samplePrint(p);
}
vec3 crossMean(float r){
    vec2 d=r/pixels;
    return (neighbour(uv+vec2(d.x,0))+neighbour(uv-vec2(d.x,0))+
            neighbour(uv+vec2(0,d.y))+neighbour(uv-vec2(0,d.y)))*.25;
}
void main(){
    if(swatch){
        // Small, upright-in-memory centre square for the profile rail, before any grade.
        vec2 st=(vec2(uv.x,1.-uv.y)-.5)*min(pixels.x,pixels.y)/pixels+.5;
        vec3 rgb=texture(cameraTexture,(transform*vec4(st,0.,1.)).xy).rgb;
        colour=vec4(rec709?fromVideo(rgb):rgb,1.);
        return;
    }
    vec3 x=samplePrint(uv);
    float y=luminance(x);
    vec2 frame=printArea.z>0.?printArea.zw:pixels;
    vec2 xy=vec2(uv.x,1.-uv.y)*pixels-printArea.xy;
    if(printTurn==90)xy=vec2(frame.y-xy.y,xy.x);
    else if(printTurn==180)xy=frame-xy;
    else if(printTurn==270)xy=vec2(xy.y,frame.x-xy.x);
    if(printTurn==90 || printTurn==270)frame=frame.yx;
    float extent=max(frame.x,frame.y);
    if(surfaceFx.x+surfaceFx.z>0.){
        vec3 n=crossMean(1.);
        x=mix(x,n,.72*surfaceFx.z)+surfaceFx.x*clamp(y-luminance(n),-.045,.045);
    }
    if(surfaceFx.y+surfaceFx.w+halation>0.){
        float f=luminance(crossMean(max(2.,round(extent/410.))));
        float glow=max(0.,f-.5)*(1.-y);
        x+=surfaceFx.y*clamp(y-f,-.065,.065)+surfaceFx.w*glow*.68;
        x.r+=halation*glow;
    }
    vec2 pos=clamp(xy/frame,0.,1.)-.5;
    float radial=2.*dot(pos,pos);
    x-=textureFx.w*y*radial*radial*.78;
    // Interpolate adjacent time slices. No frame counter or wall clock dependence.
    float time=seed*18.;
    int t=int(time);
    float a=smoothstep(0.,1.,fract(time));
    if(textureFx.x>0.){
        vec2 p=xy*(1800./(extent*textureFx.y));
        x+=mix(grain(p,t),grain(p,t+1),a)*textureFx.x*.15*(.25+3.*y*(1.-y));
    }
    if(textureFx.z>0.){
        for(int k=0;k<3;++k){
            ivec2 p=ivec2(xy)+ivec2(543*k,0);
            x[k]+=textureFx.z*.085*(1.-y)*mix(lattice(p,t),lattice(p,t+1),a);
        }
    }
    x=clamp(x,0.,1.);
    colour=vec4(rec709?toVideo(x):x,1.);
}
