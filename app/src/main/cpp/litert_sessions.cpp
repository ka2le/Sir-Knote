#include <jni.h>
#include <engine.h>
#include <conversation.h>
#include <condition_variable>
#include <atomic>
#include <mutex>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
std::atomic<int> engines{0};
void check(LiteRtLmStatusCode status) {
    if (status != kLiteRtLmStatusOk) {
        const auto* message = litert_lm_get_last_error_message();
        throw std::runtime_error(message ? message : "LiteRT operation failed");
    }
}
void fail(JNIEnv* env, const std::exception& e) {
    if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), e.what());
}
std::string bytes(JNIEnv* env, jbyteArray data) {
    std::string value(env->GetArrayLength(data), '\0');
    env->GetByteArrayRegion(data, 0, value.size(), reinterpret_cast<jbyte*>(value.data()));
    return value;
}
jbyteArray output(JNIEnv* env, const std::string& text) {
    auto data = env->NewByteArray(text.size());
    if (data) env->SetByteArrayRegion(data, 0, text.size(), reinterpret_cast<const jbyte*>(text.data()));
    return data;
}
template <typename T, void (*Delete)(T*)> struct Owned {
    T* value = nullptr;
    ~Owned() { Delete(value); }
    T** out() { return &value; }
};
using SessionConfig = Owned<LiteRtLmSessionConfig, litert_lm_session_config_delete>;
struct Stream {
    JavaVM* vm;
    jobject callback;
    jmethodID stopped, text;
    LiteRtLmSession* session;
    LiteRtLmConversation* conversation = nullptr;
    std::mutex mutex;
    std::condition_variable ready;
    std::string answer, error;
    bool done = false;
    static void receive(void* data, const LiteRtLmStreamChunk* chunk) {
        auto& self = *static_cast<Stream*>(data);
        JNIEnv* env = nullptr;
        const bool attach = self.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_EDETACHED;
        if (attach && self.vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return;
        bool final = false;
        const char *text = nullptr, *error = nullptr;
        litert_lm_stream_chunk_is_final(chunk, &final);
        litert_lm_stream_chunk_get_error(chunk, &error);
        litert_lm_stream_chunk_get_text(chunk, &text);
        if (!final && env->CallBooleanMethod(self.callback, self.stopped)) {
            if (self.conversation) litert_lm_conversation_cancel_process(self.conversation);
            else litert_lm_session_cancel_process(self.session);
        } else if (text && *text) {
            if (!self.conversation) self.answer += text;
            auto bytes = output(env, self.conversation ? std::string(text) : self.answer);
            if (bytes) { env->CallVoidMethod(self.callback, self.text, bytes); env->DeleteLocalRef(bytes); }
        }
        if (env->ExceptionCheck()) { env->ExceptionClear(); self.error = "Response callback failed"; }
        if (error) self.error = error;
        if (attach) self.vm->DetachCurrentThread();
        if (final) {
            std::lock_guard<std::mutex> lock(self.mutex);
            self.done = true;
            self.ready.notify_all();
        }
    }
};
}

extern "C" JNIEXPORT jlong JNICALL
Java_dev_kalle_aichat_LiteNative_open(JNIEnv* env, jobject, jbyteArray path, jboolean gpu, jint capacity, jint threads, jboolean mtp, jint vision, jbyteArray cache) {
    try {
        int major = 0, minor = 0, patch = 0;
        check(litert_lm_get_api_version(&major, &minor, &patch));
        if (major != 1) throw std::runtime_error("Incompatible LiteRT C API");
        Owned<LiteRtLmEngineSettings, litert_lm_engine_settings_delete> settings;
        check(litert_lm_engine_settings_create(bytes(env, path).c_str(), gpu ? "gpu" : "cpu",
            vision == 2 ? "gpu" : vision == 1 ? "cpu" : nullptr, nullptr, settings.out()));
        if (vision) check(litert_lm_engine_settings_set_max_num_images(settings.value, 8));
        check(litert_lm_engine_settings_set_max_num_tokens(settings.value, capacity));
        check(litert_lm_engine_settings_set_num_threads(settings.value, threads));
        const std::string cachePath = cache ? bytes(env, cache) : ":nocache";
        check(litert_lm_engine_settings_set_cache_dir(settings.value, cachePath.c_str()));
        check(litert_lm_engine_settings_enable_benchmark(settings.value));
        Owned<LiteRtLmSpeculativeDecodingConfig, litert_lm_speculative_decoding_config_delete> speculation;
        check(litert_lm_speculative_decoding_config_create(speculation.out()));
        check(litert_lm_speculative_decoding_config_set_mode(speculation.value, mtp ? kLiteRtLmSpeculativeDecodingModeOn : kLiteRtLmSpeculativeDecodingModeOff));
        check(litert_lm_engine_settings_set_speculative_decoding_config(settings.value, speculation.value));
        LiteRtLmEngine* engine = nullptr;
        check(litert_lm_engine_create(settings.value, &engine));
        ++engines;
        return reinterpret_cast<jlong>(engine);
    } catch (const std::exception& e) { fail(env, e); return 0; }
}
extern "C" JNIEXPORT void JNICALL
Java_dev_kalle_aichat_LiteNative_closeEngine(JNIEnv*, jobject, jlong engine) {
    if (engine) { litert_lm_engine_delete(reinterpret_cast<LiteRtLmEngine*>(engine)); --engines; }
}
extern "C" JNIEXPORT jint JNICALL
Java_dev_kalle_aichat_LiteNative_engineCount(JNIEnv*, jobject) { return engines.load(); }

extern "C" JNIEXPORT jlong JNICALL
Java_dev_kalle_aichat_LiteNative_renderer(JNIEnv* env, jobject, jlong engine, jbyteArray systemJson, jbyteArray historyJson, jboolean thinking, jint limit) {
    try {
        Owned<LiteRtLmConversationConfig, litert_lm_conversation_config_delete> config;
        check(litert_lm_conversation_config_create(config.out()));
        if (limit > 0) {
            SessionConfig session;
            check(litert_lm_session_config_create(session.out()));
            check(litert_lm_session_config_set_max_output_tokens(session.value, limit));
            check(litert_lm_conversation_config_set_session_config(config.value, session.value));
        }
        check(litert_lm_conversation_config_set_system_message(config.value, bytes(env, systemJson).c_str()));
        check(litert_lm_conversation_config_set_messages(config.value, bytes(env, historyJson).c_str()));
        Owned<LiteRtLmThinkingConfig, litert_lm_thinking_config_delete> tc;
        check(litert_lm_thinking_config_create(tc.out()));
        check(litert_lm_thinking_config_set_enable_thinking(tc.value, false));
        if (thinking) check(litert_lm_conversation_config_set_thinking_config(config.value, tc.value));
        LiteRtLmConversation* conversation = nullptr;
        check(litert_lm_conversation_create(reinterpret_cast<LiteRtLmEngine*>(engine), config.value, &conversation));
        return reinterpret_cast<jlong>(conversation);
    } catch (const std::exception& e) { fail(env, e); return 0; }
}
extern "C" JNIEXPORT jbyteArray JNICALL
Java_dev_kalle_aichat_LiteNative_render(JNIEnv* env, jobject, jlong renderer, jbyteArray questionJson) {
    try {
        const char* text = nullptr;
        check(litert_lm_conversation_render_message_to_string(reinterpret_cast<LiteRtLmConversation*>(renderer), bytes(env, questionJson).c_str(), &text));
        return output(env, text ? text : "");
    } catch (const std::exception& e) { fail(env, e); return nullptr; }
}
extern "C" JNIEXPORT void JNICALL
Java_dev_kalle_aichat_LiteNative_checkpoint(JNIEnv* env, jobject, jlong session, jboolean save) {
    auto* s = reinterpret_cast<LiteRtLmSession*>(session);
    try {
        check(save ? litert_lm_session_save_checkpoint(s, "prefix") :
                     litert_lm_session_rewind_to_checkpoint(s, "prefix"));
    } catch (const std::exception& e) { fail(env, e); }
}
extern "C" JNIEXPORT void JNICALL
Java_dev_kalle_aichat_LiteNative_closeRenderer(JNIEnv*, jobject, jlong renderer) { litert_lm_conversation_delete(reinterpret_cast<LiteRtLmConversation*>(renderer)); }

extern "C" JNIEXPORT jlong JNICALL
Java_dev_kalle_aichat_LiteNative_session(JNIEnv* env, jobject, jlong engine, jint limit, jboolean greedy, jboolean cpu, jbyteArray adapter, jboolean disableMtp) {
    try {
        SessionConfig config;
        check(litert_lm_session_config_create(config.out()));
        check(litert_lm_session_config_set_max_output_tokens(config.value, limit));
        check(litert_lm_session_config_set_apply_prompt_template(config.value, false));
        if (adapter) check(litert_lm_session_config_set_lora_path(config.value, bytes(env, adapter).c_str()));
        if (disableMtp) {
            Owned<LiteRtLmSpeculativeDecodingConfig, litert_lm_speculative_decoding_config_delete> off;
            check(litert_lm_speculative_decoding_config_create(off.out()));
            check(litert_lm_speculative_decoding_config_set_mode(off.value, kLiteRtLmSpeculativeDecodingModeOff));
            check(litert_lm_session_config_set_speculative_decoding_config(config.value, off.value));
        }
        if (greedy) {
            Owned<LiteRtLmSamplerParams, litert_lm_sampler_params_delete> sampler;
            // The CPU sampler in 0.19.1 only accepts TopP. k=1 is deterministic.
            check(litert_lm_sampler_params_create(cpu ? kLiteRtLmSamplerTypeTopP : kLiteRtLmSamplerTypeGreedy, sampler.out()));
            check(litert_lm_sampler_params_set_top_k(sampler.value, 1));
            check(litert_lm_sampler_params_set_top_p(sampler.value, 1));
            check(litert_lm_sampler_params_set_temperature(sampler.value, cpu ? 1 : 0));
            check(litert_lm_session_config_set_sampler_params(config.value, sampler.value));
        }
        LiteRtLmSession* session = nullptr;
        check(litert_lm_engine_create_session(reinterpret_cast<LiteRtLmEngine*>(engine), config.value, &session));
        return reinterpret_cast<jlong>(session);
    } catch (const std::exception& e) { fail(env, e); return 0; }
}
extern "C" JNIEXPORT jlong JNICALL
Java_dev_kalle_aichat_LiteNative_cloneSession(JNIEnv* env, jobject, jlong handle) {
    try {
        LiteRtLmSession* result = nullptr;
        check(litert_lm_session_clone(reinterpret_cast<LiteRtLmSession*>(handle), &result));
        return reinterpret_cast<jlong>(result);
    } catch (const std::exception& e) { fail(env, e); return 0; }
}
extern "C" JNIEXPORT void JNICALL
Java_dev_kalle_aichat_LiteNative_closeSession(JNIEnv*, jobject, jlong session) { litert_lm_session_delete(reinterpret_cast<LiteRtLmSession*>(session)); }

extern "C" JNIEXPORT jint JNICALL
Java_dev_kalle_aichat_LiteNative_prefill(JNIEnv* env, jobject, jlong handle, jbyteArray text) {
    try {
        const auto data = bytes(env, text);
        if (data.empty()) return 0;
        Owned<LiteRtLmInputData, litert_lm_input_data_delete> input;
        check(litert_lm_input_data_create(kLiteRtLmInputDataTypeText, data.data(), data.size(), input.out()));
        const LiteRtLmInputData* inputs[] = {input.value};
        auto* session = reinterpret_cast<LiteRtLmSession*>(handle);
        check(litert_lm_session_run_prefill(session, inputs, 1));
        Owned<LiteRtLmBenchmarkInfo, litert_lm_benchmark_info_delete> info;
        size_t turns = 0, tokens = 0;
        check(litert_lm_session_get_benchmark_info(session, info.out()));
        check(litert_lm_benchmark_info_get_num_prefill_turns(info.value, &turns));
        if (turns) check(litert_lm_benchmark_info_get_prefill_token_count_at(info.value, turns - 1, &tokens));
        return tokens;
    } catch (const std::exception& e) { fail(env, e); return 0; }
}
extern "C" JNIEXPORT void JNICALL
Java_dev_kalle_aichat_LiteNative_decode(JNIEnv* env, jobject, jlong handle, jobject callback) {
    auto* session = reinterpret_cast<LiteRtLmSession*>(handle);
    Stream stream{};
    env->GetJavaVM(&stream.vm);
    stream.callback = env->NewGlobalRef(callback);
    stream.session = session;
    auto cls = env->GetObjectClass(callback);
    stream.stopped = env->GetMethodID(cls, "isStopped", "()Z");
    stream.text = env->GetMethodID(cls, "onText", "([B)V");
    try {
        if (env->CallBooleanMethod(callback, stream.stopped)) throw std::runtime_error("Stopped");
        check(litert_lm_session_run_decode_async(session, Stream::receive, &stream));
        std::unique_lock<std::mutex> lock(stream.mutex);
        stream.ready.wait(lock, [&] { return stream.done; });
        if (!stream.error.empty()) throw std::runtime_error(stream.error);
    } catch (const std::exception& e) { fail(env, e); }
    env->DeleteGlobalRef(stream.callback);
}
extern "C" JNIEXPORT jdoubleArray JNICALL
Java_dev_kalle_aichat_LiteNative_metrics(JNIEnv* env, jobject, jlong handle) {
    try {
        Owned<LiteRtLmBenchmarkInfo, litert_lm_benchmark_info_delete> info;
        check(litert_lm_session_get_benchmark_info(reinterpret_cast<LiteRtLmSession*>(handle), info.out()));
        size_t p = 0, d = 0, input = 0, output = 0;
        double pp = 0, gen = 0;
        int capacity = 0;
        check(litert_lm_benchmark_info_get_num_prefill_turns(info.value, &p));
        check(litert_lm_benchmark_info_get_num_decode_turns(info.value, &d));
        if (p) { check(litert_lm_benchmark_info_get_prefill_token_count_at(info.value, p - 1, &input)); check(litert_lm_benchmark_info_get_prefill_tokens_per_sec_at(info.value, p - 1, &pp)); }
        if (d) { check(litert_lm_benchmark_info_get_decode_token_count_at(info.value, d - 1, &output)); check(litert_lm_benchmark_info_get_decode_tokens_per_sec_at(info.value, d - 1, &gen)); }
        check(litert_lm_benchmark_info_get_max_num_tokens(info.value, &capacity));
        const double values[] = {double(input), double(output), pp, gen, double(capacity)};
        auto result = env->NewDoubleArray(5);
        if (result) env->SetDoubleArrayRegion(result, 0, 5, values);
        return result;
    } catch (const std::exception& e) { fail(env, e); return nullptr; }
}
extern "C" JNIEXPORT jintArray JNICALL
Java_dev_kalle_aichat_LiteNative_tokenize(JNIEnv* env, jobject, jlong handle, jbyteArray text) {
    try {
        Owned<LiteRtLmTokenizeResult, litert_lm_tokenize_result_delete> tokens;
        check(litert_lm_engine_tokenize(reinterpret_cast<LiteRtLmEngine*>(handle), bytes(env, text).c_str(), tokens.out()));
        size_t count = 0;
        const int* ids = nullptr;
        check(litert_lm_tokenize_result_get_num_tokens(tokens.value, &count));
        check(litert_lm_tokenize_result_get_tokens(tokens.value, &ids));
        auto result = env->NewIntArray(count);
        if (result && count) env->SetIntArrayRegion(result, 0, count, ids);
        return result;
    } catch (const std::exception& e) { fail(env, e); return nullptr; }
}

extern "C" JNIEXPORT void JNICALL
Java_dev_kalle_aichat_LiteNative_cancelConversation(JNIEnv*, jobject, jlong handle) {
    litert_lm_conversation_cancel_process(reinterpret_cast<LiteRtLmConversation*>(handle));
}

extern "C" JNIEXPORT jdoubleArray JNICALL
Java_dev_kalle_aichat_LiteNative_sendImages(JNIEnv* env, jobject, jlong handle, jbyteArray message, jobject callback) {
    auto* conversation = reinterpret_cast<LiteRtLmConversation*>(handle);
    Stream stream{};
    env->GetJavaVM(&stream.vm);
    stream.callback = env->NewGlobalRef(callback);
    stream.conversation = conversation;
    auto cls = env->GetObjectClass(callback);
    stream.stopped = env->GetMethodID(cls, "isStopped", "()Z");
    stream.text = env->GetMethodID(cls, "onText", "([B)V");
    jdoubleArray result = nullptr;
    try {
        if (env->CallBooleanMethod(callback, stream.stopped)) throw std::runtime_error("Stopped");
        check(litert_lm_conversation_send_message_stream(conversation, bytes(env, message).c_str(), nullptr, nullptr, Stream::receive, &stream));
        {
            std::unique_lock<std::mutex> lock(stream.mutex);
            stream.ready.wait(lock, [&] { return stream.done; });
        }
        check(litert_lm_conversation_wait_until_done(conversation));
        if (!stream.error.empty()) throw std::runtime_error(stream.error);
        Owned<LiteRtLmBenchmarkInfo, litert_lm_benchmark_info_delete> info;
        check(litert_lm_conversation_get_benchmark_info(conversation, info.out()));
        size_t p = 0, d = 0, input = 0, generated = 0;
        double pp = 0, gen = 0;
        check(litert_lm_benchmark_info_get_num_prefill_turns(info.value, &p));
        check(litert_lm_benchmark_info_get_num_decode_turns(info.value, &d));
        for (size_t i = 0; i < p; ++i) {
            size_t tokens = 0;
            check(litert_lm_benchmark_info_get_prefill_token_count_at(info.value, i, &tokens));
            input += tokens;
        }
        if (p) check(litert_lm_benchmark_info_get_prefill_tokens_per_sec_at(info.value, p - 1, &pp));
        if (d) {
            check(litert_lm_benchmark_info_get_decode_token_count_at(info.value, d - 1, &generated));
            check(litert_lm_benchmark_info_get_decode_tokens_per_sec_at(info.value, d - 1, &gen));
        }
        const double values[] = {double(input), double(generated), pp, gen};
        result = env->NewDoubleArray(4);
        if (result) env->SetDoubleArrayRegion(result, 0, 4, values);
    } catch (const std::exception& e) { fail(env, e); }
    env->DeleteGlobalRef(stream.callback);
    return result;
}
