#include <windows.h>
#include <cuda_runtime.h>
#include <cstdio>
#include <cstdint>
#include <cstring>
#include <new>
#include "onnxruntime_c_api.h"

// Grid expansion is integer data movement. Never cast, interpolate or recompute a float.
static constexpr int N=256*256, LAT=4*32*32, PACKED=LAT+1+N, PAD=63;
__global__ void expand(const uint32_t* packed,uint32_t* x){
    int i=blockIdx.x*blockDim.x+threadIdx.x;
    int src=(i>>16)*1024+((i>>11)&31)*32+((i>>3)&31);
    x[N+i]=packed[src];
}

#define CUDA(expr) do{cudaError_t e=(expr);if(e!=cudaSuccess){fprintf(stderr,"[TD decoder] CUDA %s at %i\n",cudaGetErrorString(e),__LINE__);return -1000-(int)e;}}while(0)
#define ORT(expr) do{OrtStatus* error=(expr);if(error){fprintf(stderr,"[TD decoder] ORT %s at %i\n",api->GetErrorMessage(error),__LINE__);api->ReleaseStatus(error);return -2;}}while(0)

struct Binding {
    const OrtApi* api=nullptr;
    OrtSession* session=nullptr; // borrowed from the current Java ModelSession under GPU_SLOT_LOCK
    OrtMemoryInfo* memory=nullptr;
    OrtIoBinding* binding=nullptr;
    OrtRunOptions* runOptions=nullptr;
    OrtValue *image=nullptr,*label=nullptr,*output=nullptr;
    char* outputName=nullptr;
    OrtAllocator* allocator=nullptr;
    uint32_t* storage=nullptr;
    int init(OrtSession* active) {
        session=active;
        HMODULE dll=GetModuleHandleW(L"onnxruntime.dll");
        if(!dll)return -3;
        auto entry=(decltype(&OrtGetApiBase))GetProcAddress(dll,"OrtGetApiBase");
        if(!entry)return -4;
        auto base=entry();
        if(strcmp(base->GetVersionString(),"1.20.0")!=0)return -5;
        api=base->GetApi(ORT_API_VERSION);
        if(!api)return -6;
        CUDA(cudaSetDevice(0));
        CUDA(cudaMalloc((void**)&storage,(PAD+LAT+1+6*N)*sizeof(uint32_t)));
        ORT(api->CreateMemoryInfo("Cuda",OrtDeviceAllocator,0,OrtMemTypeDefault,&memory));
        ORT(api->GetAllocatorWithDefaultOptions(&allocator));
        ORT(api->SessionGetOutputName(session,0,allocator,&outputName));
        int64_t inputShape[]={1,5,256,256}, labelShape[]={1}, outShape[]={1,1,256,256};
        auto x=storage+PAD+LAT+1;
        ORT(api->CreateTensorWithDataAsOrtValue(memory,x,5*N*4,inputShape,4,ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT,&image));
        ORT(api->CreateTensorWithDataAsOrtValue(memory,storage+PAD+LAT,4,labelShape,1,ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT,&label));
        ORT(api->CreateTensorWithDataAsOrtValue(memory,x+5*N,N*4,outShape,4,ONNX_TENSOR_ELEMENT_DATA_TYPE_FLOAT,&output));
        ORT(api->CreateIoBinding(session,&binding));
        ORT(api->CreateRunOptions(&runOptions));
        ORT(api->BindInput(binding,"x",image));
        ORT(api->BindInput(binding,"noise_labels",label));
        ORT(api->BindOutput(binding,outputName,output));
        return 0;
    }
    int run(const void* host,void* result,void* verify){
        CUDA(cudaSetDevice(0));
        CUDA(cudaMemcpy(storage+PAD,host,PACKED*4,cudaMemcpyHostToDevice));
        uint32_t* x=storage+PAD+LAT+1;
        expand<<<4*N/256,256>>>(storage+PAD,x);
        CUDA(cudaGetLastError());
        CUDA(cudaStreamSynchronize(nullptr));
        if(verify)CUDA(cudaMemcpy(verify,x,5*N*4,cudaMemcpyDeviceToHost));
        ORT(api->RunWithBinding(session,runOptions,binding));
        ORT(api->SynchronizeBoundOutputs(binding));
        CUDA(cudaMemcpy(result,x+5*N,N*4,cudaMemcpyDeviceToHost));
        return 0;
    }
    ~Binding(){
        if(binding)api->ReleaseIoBinding(binding);
        if(runOptions)api->ReleaseRunOptions(runOptions);
        if(output)api->ReleaseValue(output);
        if(label)api->ReleaseValue(label);
        if(image)api->ReleaseValue(image);
        if(outputName)allocator->Free(allocator,outputName);
        if(memory)api->ReleaseMemoryInfo(memory);
        if(storage){cudaSetDevice(0);cudaFree(storage);}
    }
};

#define PREFIX(name) extern "C" __declspec(dllexport) int64_t __stdcall Java_com_github_xandergos_terraindiffusionmc_pipeline_CompactDecoder_##name
PREFIX(open)(void*,void*,int64_t session){
    auto b=new(std::nothrow) Binding();
    if(!b)return -7;
    int status=b->init((OrtSession*)session);
    if(status){delete b;return status;}
    return (int64_t)b;
}
PREFIX(infer)(void*,void*,int64_t handle,int64_t host,int64_t result,int64_t verify){
    if(!handle||!host||!result)return -8;
    return ((Binding*)handle)->run((void*)host,(void*)result,(void*)verify);
}
PREFIX(release)(void*,void*,int64_t handle){
    delete (Binding*)handle;
    return 0;
}
