#include <metal_stdlib>
using namespace metal;

inline uint2 coordinate(uint2 p,int k){
    return uint2(clamp(int2(p)+int2(k%3-1,k/3-1),int2(0),int2(1919,1079)));
}
inline half4 activate(half4 a){return max(a,0.1h*a);}

kernel void lift(texture2d<half,access::read> y [[texture(0)]],
                 texture2d_array<half,access::write> result [[texture(1)]],
                 constant half4 *params [[buffer(0)]],
                 uint2 p [[thread_position_in_grid]]){
    half4 sum[4]={params[0],params[1],params[2],params[3]};
    for(int k=0;k<9;k++){
        float a=y.read(coordinate(p,k)).r;
        half v=half((a*255.f-16.f)/219.f-.5f);
        for(int j=0;j<4;j++)sum[j]+=v*params[4+k*4+j];
    }
    for(int j=0;j<4;j++)result.write(activate(sum[j]),p,j);
}

template<int channels>
inline void filterLayer(texture2d_array<half,access::read> src,
                        texture2d_array<half,access::write> result,
                        constant half4 *params,uint2 p){
    half4 sum[4]={params[0],params[1],params[2],params[3]};
    constant half4x4 *weights=reinterpret_cast<constant half4x4 *>(params+4);
    for(int k=0;k<9;k++){
        uint2 q=coordinate(p,k);
        for(int i=0;i<4;i++){
            half4 z=src.read(q,i);
            for(int j=0;j<channels;j++)
                sum[j]+=weights[(k*4+i)*channels+j]*z;
        }
    }
    for(int j=0;j<channels;j++)result.write(channels==1?sum[j]:activate(sum[j]),p,j);
}
kernel void edges(texture2d_array<half,access::read> src [[texture(0)]],
                  texture2d_array<half,access::write> result [[texture(1)]],
                  constant half4 *params [[buffer(0)]],
                  uint2 p [[thread_position_in_grid]]){
    filterLayer<4>(src,result,params,p);
}
kernel void residual(texture2d_array<half,access::read> src [[texture(0)]],
                     texture2d_array<half,access::write> result [[texture(1)]],
                     constant half4 *params [[buffer(0)]],
                     uint2 p [[thread_position_in_grid]]){
    filterLayer<1>(src,result,params,p);
}
