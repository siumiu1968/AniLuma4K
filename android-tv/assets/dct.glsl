uniform highp float Q[128];
uniform highp float coef[64];
const int zz[64]=int[64](
0,1,8,16,9,2,3,10,17,24,32,25,18,11,4,5,12,19,26,33,40,48,41,34,
27,20,13,6,7,14,21,28,35,42,49,56,57,50,43,36,29,22,15,23,30,37,
44,51,58,59,52,45,38,31,39,46,53,60,61,54,47,55,62,63);
shared vec4 sampleY[64];
shared vec2 sampleC[64];
shared vec4 gridY[64];
shared vec2 gridC[64];
shared ivec4 qY[64];
shared ivec2 qC[64];
shared uint masks[12];
void pairWrite(int base,int b,int k,int first,int second) {
   uint bits=(first!=0?1u:0u)|(second!=0?2u:0u);
   if(bits!=0u) {
      planes[583200+(base+b)*32+k]= (uint(first)&65535u)|(uint(second)<<16);
      atomicOr(masks[b*2+(k>>4)],bits<<((k&15)*2));
   }
}
void main(){
    int x=int(gl_LocalInvocationID.x),y=int(gl_LocalInvocationID.y);
    int i=int(gl_GlobalInvocationID.x),j=int(gl_GlobalInvocationID.y);
    int idx=8*y+x,base=int(gl_WorkGroupID.y*240u+gl_WorkGroupID.x)*6;
    ivec3 rows=ivec3(max(j-1,0),j,min(j+1,1079));
    vec3 a=column(max(i-1,0),rows),b=column(i,rows),c=column(min(i+1,1919),rows);
    vec4 sr=fine(a,b,c);
    if(idx<12)masks[idx]=0u;
    sampleY[idx]=sr*255.-128.;
    sampleC[idx]=texelFetch(src,ivec2(i,j),0).gb*255.-128.;
    barrier();
    int t=(y>>1)*8+(x>>1),s=(y&1)*2+(x&1);
    gridY[idx]=vec4(sampleY[t][s],sampleY[t+4][s],sampleY[t+32][s],sampleY[t+36][s]);
    barrier();
    vec4 h=vec4(0.);
    vec2 hc=vec2(0.);
    for(int k=0;k<8;k++){
       float f=coef[8*x+k];
       h+=gridY[8*y+k]*f;hc+=sampleC[8*y+k]*f;
    }
    barrier();
    sampleY[idx]=h;gridC[idx]=hc;
    barrier();
    vec4 v=vec4(0.);vec2 vc=vec2(0.);
    for(int k=0;k<8;k++){
        float f=coef[8*y+k];
        v+=sampleY[8*k+x]*f;vc+=gridC[8*k+x]*f;
    }
    qY[idx]=ivec4(round(clamp(v*Q[idx],-1023.,1023.)));
    qC[idx]=ivec2(round(clamp(vc*Q[64+idx],-1023.,1023.)));
    barrier();
    if(idx==0){
       ivec4 d=qY[0];ivec2 dc=qC[0];
       for(int k=0;k<4;k++)planes[3*(base+k)]=uint(d[k]);
       planes[3*(base+4)]=uint(dc.x);planes[3*(base+5)]=uint(dc.y);
    }
    int k=idx&31,aa=zz[k*2],bb=zz[k*2+1];
    ivec4 p0=aa==0?ivec4(0):qY[aa],p1=qY[bb];
    ivec2 r0=aa==0?ivec2(0):qC[aa],r1=qC[bb];
    int o=idx>>5;
    pairWrite(base,o*2,k,p0[o*2],p1[o*2]);
    pairWrite(base,o*2+1,k,p0[o*2+1],p1[o*2+1]);
    pairWrite(base,4+o,k,r0[o],r1[o]);
    barrier();
    if(idx<12)planes[3*(base+(idx>>1))+1+(idx&1)]=masks[idx];
}
