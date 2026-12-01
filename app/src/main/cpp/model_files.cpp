#include <jni.h>
#include <dlfcn.h>
#include <fcntl.h>
#include <unistd.h>
#include <atomic>
#include <cerrno>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>
#include <utility>

// ByteHook 1.1.1 public C ABI (MIT). Dynamically bound to the pinned AAR to avoid
// pulling its optional ARM-only Prefab dependencies into x86 emulator builds.
using HookCallback = void (*)(void*, int, const char*, const char*, void*, void*, void*);
using HookSingle = void* (*)(const char*, const char*, const char*, void*, HookCallback, void*);
static JavaVM* vm = nullptr;
static jclass bridge = nullptr;
static jmethodID open_method = nullptr;
static HookSingle hook_single = nullptr;
static std::atomic<long> read_opens{0};
static std::vector<void*> hooks;
static std::mutex diagnostics_mutex;
static std::string last_io;

static void note_io(const char* operation, const char* path, int value, int fd) {
    std::lock_guard<std::mutex> lock(diagnostics_mutex);
    last_io = std::string(operation) + " result=" + std::to_string(fd) + " flags=" + std::to_string(value) + " " + (path ? path : "(null)");
    if (last_io.size() > 512) last_io.resize(512);
}

static int model_fd(const char* path) {
    if (!path) return -2;
    JNIEnv* env = nullptr;
    bool attached = false;
    if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) {
        if (vm->AttachCurrentThread(&env, nullptr) != JNI_OK) { errno = EACCES; return -1; }
        attached = true;
    }
    jstring name = env->NewStringUTF(path);
    int fd = name ? env->CallStaticIntMethod(bridge, open_method, name) : -1;
    if (env->ExceptionCheck()) { env->ExceptionClear(); fd = -1; }
    if (name) env->DeleteLocalRef(name);
    if (attached) vm->DetachCurrentThread();
    if (fd == -1) errno = EACCES;
    return fd;
}

static bool read_only(int flags) {
    return (flags & O_ACCMODE) == O_RDONLY && !(flags & (O_CREAT | O_TRUNC | O_APPEND));
}

static int routed_open(const char* path, int flags, ...) {
    const int fd = model_fd(path);
    note_io("open", path, flags, fd);
    if (fd != -2) {
        if (fd >= 0 && !read_only(flags)) { close(fd); errno = EACCES; return -1; }
        if (fd >= 0) ++read_opens;
        return fd;
    }
    mode_t mode = 0;
    if ((flags & O_CREAT) || ((flags & O_TMPFILE) == O_TMPFILE)) {
        va_list args; va_start(args, flags); mode = static_cast<mode_t>(va_arg(args, int)); va_end(args);
    }
    // This helper's libc imports are not hooked. Non-model paths retain normal OS access checks.
    return ::open(path, flags, mode);
}

static int routed_open2(const char* path, int flags) {
    if ((flags & O_CREAT) || ((flags & O_TMPFILE) == O_TMPFILE)) { errno = EINVAL; return -1; }
    return routed_open(path, flags);
}

static FILE* routed_fopen(const char* path, const char* mode) {
    const int fd = model_fd(path);
    note_io("fopen", path, mode ? mode[0] : 0, fd);
    if (fd == -2) return ::fopen(path, mode);
    if (fd < 0) return nullptr;
    if (!mode || mode[0] != 'r' || strchr(mode, '+')) { close(fd); errno = EACCES; return nullptr; }
    FILE* stream = fdopen(fd, mode);
    if (!stream) close(fd); else ++read_opens;
    return stream;
}

static int routed_access(const char* path, int mode) {
    const int fd = model_fd(path);
    if (fd == -2) return ::access(path, mode);
    if (fd < 0) return -1;
    close(fd);
    if (mode & (W_OK | X_OK)) { errno = EACCES; return -1; }
    return 0;
}

struct HookResult { std::atomic<int> successes{0}; std::atomic<int> error{0}; };
static void hooked(void*, int status, const char*, const char*, void*, void*, void* arg) {
    auto* result = static_cast<HookResult*>(arg);
    if (status == 0) ++result->successes;
    else if (status != 13 && status != 23) result->error = status; // Missing variant / original-address notification.
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_kalle_aichat_NativeModelFiles_initialize(JNIEnv* env, jobject object) {
    env->GetJavaVM(&vm);
    bridge = reinterpret_cast<jclass>(env->NewGlobalRef(env->GetObjectClass(object)));
    open_method = env->GetStaticMethodID(bridge, "openForNative", "(Ljava/lang/String;)I");
    void* library = dlopen("libbytehook.so", RTLD_NOW);
    hook_single = library ? reinterpret_cast<HookSingle>(dlsym(library, "bytehook_hook_single")) : nullptr;
    return bridge && open_method && hook_single ? 0 : -1;
}

extern "C" JNIEXPORT jint JNICALL
Java_dev_kalle_aichat_NativeModelFiles_attach(JNIEnv* env, jobject, jstring module) {
    const char* name = env->GetStringUTFChars(module, nullptr);
    const bool allowed = !strcmp(name,"liblitertlm_jni.so") || !strcmp(name,"libaichat.so") || !strcmp(name,"liblitert-lm.so");
    if (!allowed) { env->ReleaseStringUTFChars(module, name); return -1; }
    // Keep callback results alive: ByteHook may report a later reload of a library too.
    auto* result = new HookResult();
    for (auto entry : {std::pair{"open", reinterpret_cast<void*>(routed_open)},
                       {"open64", reinterpret_cast<void*>(routed_open)},
                       {"__open_2", reinterpret_cast<void*>(routed_open2)},
                       {"fopen", reinterpret_cast<void*>(routed_fopen)},
                       {"fopen64", reinterpret_cast<void*>(routed_fopen)},
                       {"access", reinterpret_cast<void*>(routed_access)}}) {
        auto* stub = hook_single(name, nullptr, entry.first, entry.second, hooked, result);
        if (stub) hooks.push_back(stub);
    }
    env->ReleaseStringUTFChars(module, name);
    return result->error.load() ? result->error.load() : result->successes.load() ? 0 : -1;
}

extern "C" JNIEXPORT jlong JNICALL
Java_dev_kalle_aichat_NativeModelFiles_readOpens(JNIEnv*, jobject) { return read_opens.load(); }

extern "C" JNIEXPORT jstring JNICALL
Java_dev_kalle_aichat_NativeModelFiles_diagnostics(JNIEnv* env, jobject) {
    std::lock_guard<std::mutex> lock(diagnostics_mutex);
    return env->NewStringUTF(last_io.c_str());
}
