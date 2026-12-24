uniform vec2 frameLimit;
uniform int falseColor;
uniform int guides;
uniform int splitLook;
uniform int zebra;
uniform int peaking;
uniform float zebraLevel;
uniform int clipWarning;

void main() {
    vec3 source=sourceAt(uv);
    float y=dot(source,vec3(0.2126,0.7152,0.0722));
    float gradient=fwidth(y);
    vec3 c=(splitLook!=0 && screenUv.x<0.5) ? source : transformColor(source);
    if(peaking!=0 && gradient>0.12) c=vec3(0.10,1.0,0.60);
    if(zebra!=0 && y>=(zebraLevel>0.0?zebraLevel:0.95) && mod(gl_FragCoord.x+gl_FragCoord.y,18.0)<8.0) c=vec3(1.0,0.68,0.10);
    // Display-referred SDR luma zones, independent of the monitor look.
    if(falseColor!=0) {
        c = y<0.05 ? vec3(0.36,0.08,0.65) :
            y<0.15 ? vec3(0.10,0.36,0.95) :
            y>=0.97 ? vec3(1.0,0.08,0.08) :
            y>=0.90 ? vec3(1.0,0.76,0.10) :
            abs(y-0.45)<0.04 ? vec3(0.16,0.88,0.48) : vec3(y);
    }
    if(clipWarning!=0) {
        if(max(max(source.r,source.g),source.b)>=0.995)c=vec3(1.0,0.16,0.08);
        if(y<=0.01)c=vec3(0.1,0.26,1.0);
    }
    float spacing=guides==2 ? 0.118034 : 1.0/6.0;
    vec2 grid=abs(abs(screenUv-0.5)-spacing);
    if(guides==3)grid=abs(screenUv-0.5);
    if(guides==4)grid=vec2(abs(screenUv.x-screenUv.y),abs(1.0-screenUv.x-screenUv.y));
    if(guides!=0 && min(grid.x,grid.y)<0.0012) c=mix(c,vec3(1.0),0.58);
    if(splitLook!=0 && abs(screenUv.x-0.5)<0.0015) c=vec3(1.0);
    if(frameLimit.x>0.0 && frameLimit.y>0.0) {
        vec2 d=frameLimit-abs(screenUv-0.5);
        float edge=min(d.x,d.y);
        if(edge<0.0)c*=0.22;
        else if(edge<0.0016)c=mix(c,vec3(1.0),0.68);
    }
#ifndef CAMERA_INPUT
    // The desktop verifier and the phone pattern test both sample this preview-only patch.
    if(abs(screenUv.x-0.5625)<0.024 && abs(screenUv.y-0.50)<0.035) c=vec3(1.0,0.0,1.0);
#endif
    pixel=vec4(c,1.0);
}
