// LiteRT 2.4.2 C ABI subset. See third_party/PREFIX.md for the pinned headers.
#pragma once
#include <fcntl.h>
#include <jni.h>
#include <sentencepiece_processor.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>
extern "C" {
struct TfLiteModel;
struct TfLiteTensor;
struct TfLiteInterpreter;
struct TfLiteInterpreterOptions;
struct TfLiteSignatureRunner;
struct TfLiteDelegate;
struct XnnOptions {
    int32_t threads;
    uint32_t runtime_flags, flags;
    void* cache;
    bool variables;
    const char* path;
    int fd;
    void* provider;
    bool lock;
};
XnnOptions TfLiteXNNPackDelegateOptionsDefault();
bool TfLiteXNNPackDelegateCanUseInMemoryWeightCacheProvider();
const char* TfLiteXNNPackDelegateInMemoryFilePath();
TfLiteDelegate* TfLiteXNNPackDelegateCreate(const XnnOptions*);
void TfLiteInterpreterOptionsAddDelegate(TfLiteInterpreterOptions*, TfLiteDelegate*);
TfLiteModel* TfLiteModelCreate(const void*, size_t);
TfLiteInterpreterOptions* TfLiteInterpreterOptionsCreate();
void TfLiteInterpreterOptionsSetNumThreads(TfLiteInterpreterOptions*, int);
void TfLiteInterpreterOptionsSetErrorReporter(TfLiteInterpreterOptions*,
                                              void (*)(void*, const char*, va_list), void*);
TfLiteInterpreter* TfLiteInterpreterCreate(const TfLiteModel*, const TfLiteInterpreterOptions*);
TfLiteSignatureRunner* TfLiteInterpreterGetSignatureRunner(const TfLiteInterpreter*, const char*);
int TfLiteSignatureRunnerAllocateTensors(TfLiteSignatureRunner*);
size_t TfLiteSignatureRunnerGetInputCount(const TfLiteSignatureRunner*);
const char* TfLiteSignatureRunnerGetInputName(const TfLiteSignatureRunner*, int32_t);
TfLiteTensor* TfLiteSignatureRunnerGetInputTensor(TfLiteSignatureRunner*, const char*);
const TfLiteTensor* TfLiteSignatureRunnerGetOutputTensor(const TfLiteSignatureRunner*, const char*);
int TfLiteSignatureRunnerInvoke(TfLiteSignatureRunner*);
size_t TfLiteTensorByteSize(const TfLiteTensor*);
int TfLiteTensorDim(const TfLiteTensor*, int);
void* TfLiteTensorData(const TfLiteTensor*);
}
extern "C" {
void TfLiteModelDelete(TfLiteModel*);
void TfLiteInterpreterOptionsDelete(TfLiteInterpreterOptions*);
void TfLiteXNNPackDelegateDelete(TfLiteDelegate*);
void TfLiteInterpreterDelete(TfLiteInterpreter*);
void TfLiteSignatureRunnerDelete(TfLiteSignatureRunner*);
}
