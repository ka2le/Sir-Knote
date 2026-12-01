#include <chat.h>
#include <llama-cpp.h>
#include <speculative.h>
#include <jni.h>
#include <android/log.h>
#include <algorithm>
#include <array>
#include <chrono>
#include <limits>
#include <mutex>
#include <stdexcept>

namespace {
using Clock = std::chrono::steady_clock;
using namespace std::chrono_literals;
constexpr int batch_size = 256;
constexpr int follow_up_slot = 7; // PromptMode.FOLLOW_UP; append modes without renumbering existing slots.

struct Runtime {
    struct Prefix {
        std::string system;
        std::vector<llama_token> tokens;
        std::vector<uint8_t> state;
    };
    llama_model_ptr model;
    llama_context_ptr context;
    llama_model_ptr draft_model;
    llama_context_ptr draft_context;
    common_params_speculative spec_params;
    common_speculative_ptr spec;
    common_chat_templates_ptr templates;
    std::vector<llama_token> cached;
    std::vector<llama_logit_bias> text_only;
    std::array<Prefix, 8> prefixes;
    llama_context_params context_params;
    llama_context_ptr follow_up_context;
    std::vector<llama_token> follow_up_cached;
    std::array<Prefix, 8> follow_up_prefixes;
};

// Two live KV contexts share the same model weights. The auxiliary context never
// borrows or clears the main conversation (or its coupled MTP drafter).
class FollowUpLane {
    Runtime &rt;
    common_speculative_ptr main_spec;
public:
    explicit FollowUpLane(Runtime &runtime) : rt(runtime) {
        if (!rt.follow_up_context) {
            auto cp = rt.context_params;
            cp.n_ctx = llama_n_ctx(rt.context.get());
            cp.n_rs_seq = 0;
            rt.follow_up_context.reset(llama_init_from_model(rt.model.get(), cp));
            if (!rt.follow_up_context) throw std::runtime_error("Could not allocate the follow-up context.");
        }
        rt.context.swap(rt.follow_up_context);
        rt.cached.swap(rt.follow_up_cached);
        rt.prefixes.swap(rt.follow_up_prefixes);
        main_spec.swap(rt.spec); // Short suggestions use ordinary decoding.
    }
    ~FollowUpLane() {
        rt.context.swap(rt.follow_up_context);
        rt.cached.swap(rt.follow_up_cached);
        rt.prefixes.swap(rt.follow_up_prefixes);
        main_spec.swap(rt.spec);
        __android_log_print(ANDROID_LOG_DEBUG, "AIChatCache", "Leaving follow-up context; main KV context preserved");
    }
};

std::string bytes(JNIEnv *env, jbyteArray value) {
    std::string out(env->GetArrayLength(value), '\0');
    env->GetByteArrayRegion(value, 0, out.size(), reinterpret_cast<jbyte *>(out.data()));
    return out;
}

void fail(JNIEnv *env, const std::exception &error) {
    if (!env->ExceptionCheck()) env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), error.what());
}

class Listener {
    JNIEnv *env;
    jobject target;
    jmethodID stopped, publish;
public:
    Listener(JNIEnv *env, jobject target) : env(env), target(target) {
        auto type = env->GetObjectClass(target);
        stopped = env->GetMethodID(type, "isStopped", "()Z");
        publish = env->GetMethodID(type, "onText", "([B)V");
        if (!stopped || !publish) throw std::runtime_error("Could not start the response stream.");
    }
    void check() {
        if (env->CallBooleanMethod(target, stopped) || env->ExceptionCheck()) throw std::runtime_error("Stopped");
    }
    void show(const std::string &text) {
        auto data = env->NewByteArray(text.size());
        if (!data) throw std::runtime_error("Out of memory streaming reply.");
        env->SetByteArrayRegion(data, 0, text.size(), reinterpret_cast<const jbyte *>(text.data()));
        env->CallVoidMethod(target, publish, data);
        env->DeleteLocalRef(data);
        if (env->ExceptionCheck()) throw std::runtime_error("Response stream closed.");
    }
};

std::vector<llama_token> tokenize(const llama_vocab *vocab, const common_chat_prompt &prompt) {
    std::vector<llama_token> tokens;
    if (llama_vocab_get_add_bos(vocab)) tokens.push_back(llama_vocab_bos(vocab));
    for (const auto &part : prompt.parts) {
        auto next = common_tokenize(vocab, part.text, false, !part.is_input);
        tokens.insert(tokens.end(), next.begin(), next.end());
    }
    return tokens;
}

// Re-evaluate the final prompt token for logits. Recurrent models can reject a
// partial rewind, in which case rebuilding the cache also handles edited history.
size_t rewind(Runtime &rt, const std::vector<llama_token> &tokens) {
    auto end = tokens.end() - 1;
    auto common = std::mismatch(tokens.begin(), end, rt.cached.begin(), rt.cached.end());
    size_t keep = common.first - tokens.begin();
    auto memory = llama_get_memory(rt.context.get());
    const Runtime::Prefix *best = nullptr;
    for (const auto &prefix : rt.prefixes) {
        if (!prefix.state.empty() && prefix.tokens.size() <= tokens.size() - 1 &&
            (!best || prefix.tokens.size() > best->tokens.size()) &&
            std::equal(prefix.tokens.begin(), prefix.tokens.end(), tokens.begin())) best = &prefix;
    }
    // Switching tabs can leave a short shared role marker in the current KV
    // cache. Prefer the longer saved system prefix before attempting a rewind.
    if (best && best->tokens.size() > keep) {
        llama_memory_clear(memory, true);
        const auto restored = llama_state_seq_set_data(rt.context.get(), best->state.data(), best->state.size(), 0);
        __android_log_print(ANDROID_LOG_DEBUG, "AIChatCache", "Restore %zu tokens, %zu bytes", best->tokens.size(), restored);
        if (restored > 0) {
            rt.cached = best->tokens;
            return rt.cached.size();
        }
        llama_memory_clear(memory, true);
        rt.cached.clear();
        return 0;
    }
    if (!keep || (keep < rt.cached.size() && !llama_memory_seq_rm(memory, 0, keep, -1))) {
        llama_memory_clear(memory, true);
        keep = 0;
        // A recurrent model may not support rewinding. Restore the warmed
        // system state instead of evaluating the whole catalog again.
        if (best && llama_state_seq_set_data(rt.context.get(), best->state.data(), best->state.size(), 0) > 0) {
            rt.cached = best->tokens;
            keep = best->tokens.size();
        } else {
            llama_memory_clear(memory, true);
        }
    }
    rt.cached.resize(keep);
    return keep;
}

void decode(Runtime &rt, llama_token *begin, int count) {
    if (llama_decode(rt.context.get(), llama_batch_get_one(begin, count)) != 0)
        throw std::runtime_error("The model could not evaluate this input.");
    rt.cached.insert(rt.cached.end(), begin, begin + count);
}

std::string architecture(llama_model *model) {
    char name[128] = {};
    llama_model_meta_val_str(model, "general.architecture", name, sizeof(name));
    return name;
}

// Gemma's MTP shares the target KV cache. Rebuild it for each request so edits,
// cancellations and tab changes cannot restore a target prefix without its drafter state.
std::array<double, 5> generate_mtp(Runtime &rt, const llama_tokens &tokens, int reserve,
                                 llama_sampler *sampler, common_chat_session &session, Listener &listener) {
    auto *ctx = rt.context.get();
    auto *dft = rt.draft_context.get();
    auto *vocab = llama_model_get_vocab(rt.model.get());
    rt.spec.reset();
    llama_memory_clear(llama_get_memory(ctx), true);
    llama_memory_clear(llama_get_memory(dft), true);
    rt.cached.clear();
    rt.spec.reset(common_speculative_init(rt.spec_params, 1));
    if (!rt.spec) throw std::runtime_error("Could not initialize MTP. Turn MTP off to use the main model.");
    const auto prefill_start = Clock::now();
    for (size_t cursor = 0; cursor + 1 < tokens.size();) {
        listener.check();
        common_batch batch(ctx);
        const size_t end = std::min(tokens.size() - 1, cursor + batch_size);
        for (size_t i = cursor; i < end; ++i) batch.add(tokens[i], i, 0, false);
        if (llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0 || !common_speculative_process(rt.spec.get(), batch))
            throw std::runtime_error("Could not evaluate the MTP prompt.");
        cursor = end;
    }
    llama_synchronize(ctx);
    const double prefill = std::chrono::duration<double>(Clock::now() - prefill_start).count();
    llama_tokens prompt(tokens.begin(), tokens.end() - 1);
    llama_token last = tokens.back();
    common_speculative_begin(rt.spec.get(), 0, prompt);
    int generated = 0;
    double seconds = 0;
    bool ended = false;
    std::string shown, raw;
    common_chat_input pending;
    auto next_update = Clock::now();
    while (generated < reserve && !ended) {
        listener.check();
        const auto started = Clock::now();
        llama_tokens draft;
        auto &dp = common_speculative_get_draft_params(rt.spec.get(), 0);
        dp = {};
        dp.drafting = true;
        dp.n_max = std::max(0, std::min({rt.spec_params.draft.n_max, reserve - generated - 1, int(llama_n_ctx(ctx) - prompt.size()) - 2}));
        dp.pos0 = prompt.size();
        dp.id_last = last;
        dp.prompt = &prompt;
        dp.result = &draft;
        common_speculative_draft(rt.spec.get());
        listener.check();
        // Gemma supports partial sequence removal; no recurrent checkpoint fallback.
        if (!llama_memory_seq_rm(llama_get_memory(dft), 0, prompt.size(), -1))
            throw std::runtime_error("This MTP companion cannot rewind. Turn MTP off.");
        common_batch batch(ctx);
        batch.add(last, prompt.size(), 0, true);
        for (size_t i = 0; i < draft.size(); ++i) batch.add(draft[i], prompt.size() + i + 1, 0, true);
        if (llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get()) != 0 || !common_speculative_process(rt.spec.get(), batch))
            throw std::runtime_error("Could not verify the MTP draft.");
        // Each token is sampled from the target distribution with the same grammar
        // and sampler as ordinary decoding. Stop at the first disagreement.
        llama_tokens accepted;
        for (size_t i = 0; i <= draft.size(); ++i) {
            const auto token = llama_sampler_sample(sampler, ctx, i);
            accepted.push_back(token);
            if (i == draft.size() || token != draft[i] || llama_vocab_is_eog(vocab, token)) break;
        }
        common_speculative_accept(rt.spec.get(), 0, accepted.size() - 1);
        for (const auto token : accepted) {
            prompt.push_back(last);
            last = token;
            if (llama_vocab_is_eog(vocab, token)) { ended = true; break; }
            const auto piece = common_token_to_piece(vocab, token, true);
            pending.append(piece, token);
            raw += piece;
            ++generated;
            for (const auto &stop : session.additional_stops()) {
                if (!stop.empty() && raw.size() >= stop.size() && raw.compare(raw.size() - stop.size(), stop.size(), stop) == 0) {
                    ended = true;
                    break;
                }
            }
            if (ended || generated >= reserve) break;
        }
        if (!llama_memory_seq_rm(llama_get_memory(ctx), 0, prompt.size(), -1) ||
            !llama_memory_seq_rm(llama_get_memory(dft), 0, prompt.size(), -1))
            throw std::runtime_error("This model cannot roll back an MTP draft. Turn MTP off.");
        llama_synchronize(ctx);
        seconds += std::chrono::duration<double>(Clock::now() - started).count();
        if (Clock::now() >= next_update) {
            const auto &msg = session.feed(pending);
            if (shown != msg.content) { shown = msg.content; listener.show(shown); }
            pending = {};
            next_update = Clock::now() + 45ms;
        }
    }
    auto reply = session.finish(pending).content;
    for (const auto &stop : session.additional_stops()) {
        if (!stop.empty() && reply.size() >= stop.size() && reply.compare(reply.size() - stop.size(), stop.size(), stop) == 0)
            reply.resize(reply.size() - stop.size());
    }
    if (reply != shown) listener.show(reply);
    return {double(tokens.size()), double(generated), prefill > 0 ? (tokens.size() - 1) / prefill : 0,
            seconds > 0 ? generated / seconds : 0, ended ? 0.0 : 1.0};
}

std::once_flag init_flag;
} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_dev_kalle_aichat_GgufNative_open(JNIEnv *env, jobject, jbyteArray path, jint threads, jint window, jbyteArray draft_path, jint draft_tokens) {
    try {
        if (draft_tokens < 1 || draft_tokens > 16) throw std::runtime_error("Choose 1–16 draft tokens.");
        std::call_once(init_flag, [] { llama_backend_init(); });
        auto rt = std::make_unique<Runtime>();
        auto mp = llama_model_default_params();
        mp.n_gpu_layers = 0;
        rt->model.reset(llama_model_load_from_file(bytes(env, path).c_str(), mp));
        if (!rt->model) throw std::runtime_error("Cannot load this GGUF. Choose a complete, supported language model.");
        if (!llama_model_has_decoder(rt->model.get())) throw std::runtime_error("Choose a generative GGUF model.");
        if (architecture(rt->model.get()).find("assistant") != std::string::npos)
            throw std::runtime_error("Choose the main model, not an MTP companion.");
        if (draft_path && architecture(rt->model.get()) != "gemma4")
            throw std::runtime_error("MTP companions are supported for Gemma 4 models.");
        rt->templates = common_chat_templates_init(rt->model.get(), "");
        auto *vocab = llama_model_get_vocab(rt->model.get());
        // Omni models can select an audio reply even for a text-only prompt.
        for (const std::string marker : {"<|audio_start|>", "<|mixed_start|>"}) {
            auto ids = common_tokenize(vocab, marker, false, true);
            if (ids.size() == 1 && common_token_to_piece(vocab, ids.front(), true) == marker)
                rt->text_only.push_back({ids.front(), -std::numeric_limits<float>::infinity()});
        }
        auto cp = llama_context_default_params();
        cp.n_ctx = std::min(static_cast<int>(window), llama_model_n_ctx_train(rt->model.get()));
        cp.n_batch = batch_size;
        cp.n_ubatch = batch_size;
        cp.n_threads = cp.n_threads_batch = threads;
        cp.pooling_type = LLAMA_POOLING_TYPE_NONE;
        if (draft_path) cp.n_rs_seq = draft_tokens;
        rt->context.reset(llama_init_from_model(rt->model.get(), cp));
        if (!rt->context && cp.n_ctx > 4096) {
            cp.n_ctx = 4096;
            rt->context.reset(llama_init_from_model(rt->model.get(), cp));
        }
        if (!rt->context) throw std::runtime_error("Could not allocate the model context. Try a smaller model.");
        rt->context_params = cp;
        if (draft_path) {
            const auto draft = bytes(env, draft_path);
            rt->draft_model.reset(llama_model_load_from_file(draft.c_str(), mp));
            if (!rt->draft_model || architecture(rt->draft_model.get()) != "gemma4-assistant" ||
                llama_model_n_layer_nextn(rt->draft_model.get()) <= 0 ||
                llama_model_n_embd_out(rt->draft_model.get()) != llama_model_n_embd_out(rt->model.get()))
                throw std::runtime_error("The MTP companion does not match this model.");
            auto dc = cp;
            dc.n_ctx = llama_n_ctx(rt->context.get());
            dc.n_rs_seq = 0;
            dc.ctx_type = LLAMA_CONTEXT_TYPE_MTP;
            dc.ctx_other = rt->context.get();
            rt->draft_context.reset(llama_init_from_model(rt->draft_model.get(), dc));
            if (!rt->draft_context) throw std::runtime_error("Cannot load the MTP companion. Turn MTP off to use the main model.");
            rt->spec_params.types = {COMMON_SPECULATIVE_TYPE_DRAFT_MTP};
            rt->spec_params.draft.ctx_tgt = rt->context.get();
            rt->spec_params.draft.ctx_dft = rt->draft_context.get();
            rt->spec_params.draft.n_max = draft_tokens;
            rt->spec_params.draft.backend_sampling = false;
            rt->spec.reset(common_speculative_init(rt->spec_params, 1));
            if (!rt->spec) throw std::runtime_error("Cannot initialize MTP.");
        }
        return reinterpret_cast<jlong>(rt.release());
    } catch (const std::exception &error) { fail(env, error); return 0; }
}

extern "C" JNIEXPORT void JNICALL
Java_dev_kalle_aichat_GgufNative_close(JNIEnv *, jobject, jlong handle) {
    delete reinterpret_cast<Runtime *>(handle);
}

extern "C" JNIEXPORT void JNICALL
Java_dev_kalle_aichat_GgufNative_warm(JNIEnv *env, jobject, jlong handle, jbyteArray system, jint slot, jint limit, jobject callback) {
    auto &rt = *reinterpret_cast<Runtime *>(handle);
    std::unique_ptr<FollowUpLane> lane;
    try {
        Listener listener(env, callback);
        listener.check();
        if (slot == follow_up_slot) lane = std::make_unique<FollowUpLane>(rt);
        if (rt.spec) return; // MTP rebuilds the complete request with its coupled drafter state.
        auto &prefix = rt.prefixes.at(slot);
        const auto instruction = bytes(env, system);
        if (prefix.system == instruction && !prefix.state.empty()) return;
        prefix = {};
        auto *vocab = llama_model_get_vocab(rt.model.get());
        common_chat_templates_inputs input;
        input.enable_thinking = false;
        input.messages = {{"system", instruction}, {"user", "A"}};
        common_chat_session first(rt.templates.get(), vocab, input);
        auto tokens = tokenize(vocab, first.prompt());
        input.messages.back().content = "Z";
        common_chat_session second(rt.templates.get(), vocab, input);
        auto other = tokenize(vocab, second.prompt());
        // Warm only the stable prefix before user content. Comparing two
        // renders also supports templates that fold system text into user text.
        // Compare text as well as tokens: small vocabularies can map both
        // probe letters to the same unknown token, hiding the user boundary.
        const auto first_text = first.prompt().str();
        const auto second_text = second.prompt().str();
        auto text_shared = std::mismatch(first_text.begin(), first_text.end(), second_text.begin(), second_text.end());
        size_t remaining = text_shared.first - first_text.begin();
        common_chat_prompt before_user;
        for (const auto &part : first.prompt().parts) {
            const auto count = std::min(remaining, part.text.size());
            if (count) before_user.parts.push_back({part.text.substr(0, count), part.is_input});
            remaining -= count;
            if (!remaining) break;
        }
        const auto boundary = tokenize(vocab, before_user);
        auto bounded = std::mismatch(tokens.begin(), tokens.end(), boundary.begin(), boundary.end());
        tokens.resize(bounded.first - tokens.begin());
        auto shared = std::mismatch(tokens.begin(), tokens.end(), other.begin(), other.end());
        tokens.resize(shared.first - tokens.begin());
        if (tokens.empty()) throw std::runtime_error("This model has no reusable system prompt prefix.");
        const int reserve = std::min(static_cast<int>(limit), static_cast<int>(llama_n_ctx(rt.context.get())) / 4);
        if (tokens.size() + reserve >= llama_n_ctx(rt.context.get()))
            throw std::runtime_error("The system prompt is too long for this model.");
        // rewind() leaves the last token to be evaluated again for logits.
        auto cursor = rewind(rt, tokens);
        while (cursor < tokens.size()) {
            listener.check();
            const int count = std::min<size_t>(batch_size, tokens.size() - cursor);
            decode(rt, tokens.data() + cursor, count);
            cursor += count;
        }
        llama_synchronize(rt.context.get());
        listener.check();
        Runtime::Prefix prepared;
        prepared.system = instruction;
        prepared.tokens = std::move(tokens);
        prepared.state.resize(llama_state_seq_get_size(rt.context.get(), 0));
        const auto size = llama_state_seq_get_data(rt.context.get(), prepared.state.data(), prepared.state.size(), 0);
        if (!size) throw std::runtime_error("Could not save the system prompt cache.");
        prepared.state.resize(size);
        prefix = std::move(prepared);
        __android_log_print(ANDROID_LOG_DEBUG, "AIChatCache", "Warmed tab %d: %zu tokens", slot, prefix.tokens.size());
    } catch (const std::exception &error) {
        if (slot != follow_up_slot || lane) {
            llama_memory_clear(llama_get_memory(rt.context.get()), true);
            rt.cached.clear();
        }
        fail(env, error);
    }
}

extern "C" JNIEXPORT jdoubleArray JNICALL
Java_dev_kalle_aichat_GgufNative_generate(JNIEnv *env, jobject, jlong handle, jobjectArray messages, jint limit, jboolean classify, jobject callback, jbyteArray grammar, jboolean follow_up) {
    auto &rt = *reinterpret_cast<Runtime *>(handle);
    std::unique_ptr<FollowUpLane> lane;
    try {
        Listener listener(env, callback);
        listener.check();
        if (follow_up) lane = std::make_unique<FollowUpLane>(rt);
        auto *vocab = llama_model_get_vocab(rt.model.get());
        common_chat_templates_inputs input;
        input.enable_thinking = false;
        for (int i = 0; i < env->GetArrayLength(messages); ++i) {
            auto data = static_cast<jbyteArray>(env->GetObjectArrayElement(messages, i));
            input.messages.push_back({i == 0 ? "system" : (i % 2 ? "user" : "assistant"), bytes(env, data)});
            env->DeleteLocalRef(data);
        }
        const int capacity = llama_n_ctx(rt.context.get());
        const int reserve = std::min(static_cast<int>(limit), capacity / 4);
        std::unique_ptr<common_chat_session> session;
        std::vector<llama_token> tokens;
        while (true) {
            listener.check();
            session = std::make_unique<common_chat_session>(rt.templates.get(), vocab, input);
            tokens = tokenize(vocab, session->prompt());
            if (!tokens.empty() && tokens.size() + reserve <= static_cast<size_t>(capacity)) break;
            if (input.messages.size() <= 2) throw std::runtime_error("This message is too long for the model context.");
            input.messages.erase(input.messages.begin() + 1, input.messages.begin() + 3);
        }
        auto cursor = rt.spec ? tokens.size() : rewind(rt, tokens);
        const size_t fresh = tokens.size() - cursor;
        auto prefill_start = Clock::now();
        while (cursor < tokens.size()) {
            listener.check();
            int count = std::min<size_t>(batch_size, tokens.size() - cursor);
            decode(rt, tokens.data() + cursor, count);
            cursor += count;
        }
        llama_synchronize(rt.context.get());
        const auto prefill = std::chrono::duration<double>(Clock::now() - prefill_start).count();
        llama_sampler_ptr sampler(llama_sampler_chain_init(llama_sampler_chain_default_params()));
        if (!rt.text_only.empty()) {
            llama_sampler_chain_add(sampler.get(), llama_sampler_init_logit_bias(llama_vocab_n_tokens(vocab),
                                    rt.text_only.size(), rt.text_only.data()));
        }
        if (grammar != nullptr) {
            auto rule = llama_sampler_init_grammar(vocab, bytes(env, grammar).c_str(), "root");
            if (!rule) throw std::runtime_error("Could not prepare the experiment output format.");
            llama_sampler_chain_add(sampler.get(), rule);
        }
        if (classify) {
            llama_sampler_chain_add(sampler.get(), llama_sampler_init_greedy());
        } else {
            llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_k(40));
            llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_p(0.9f, 1));
            llama_sampler_chain_add(sampler.get(), llama_sampler_init_temp(0.7f));
            llama_sampler_chain_add(sampler.get(), llama_sampler_init_dist(LLAMA_DEFAULT_SEED));
        }
        if (rt.spec) {
            const auto metrics = generate_mtp(rt, tokens, reserve, sampler.get(), *session, listener);
            auto out = env->NewDoubleArray(metrics.size());
            if (out) env->SetDoubleArrayRegion(out, 0, metrics.size(), metrics.data());
            return out;
        }
        int generated = 0, decode_steps = 0;
        double decode_seconds = 0;
        common_chat_input pending;
        auto next_update = Clock::now();
        std::string shown, raw;
        bool ended = false;
        for (; generated < reserve;) {
            listener.check();
            auto token = llama_sampler_sample(sampler.get(), rt.context.get(), -1);
            if (llama_vocab_is_eog(vocab, token)) { ended = true; break; }
            auto piece = common_token_to_piece(vocab, token, true);
            pending.append(piece, token);
            raw += piece;
            ++generated;
            for (const auto &stop : session->additional_stops()) {
                if (!stop.empty() && raw.size() >= stop.size() && raw.compare(raw.size()-stop.size(), stop.size(), stop) == 0) {
                    ended = true;
                    break;
                }
            }
            if (ended) break;
            if (Clock::now() >= next_update) {
                const auto &msg = session->feed(pending);
                if (shown != msg.content) { shown = msg.content; listener.show(shown); }
                pending = {};
                next_update = Clock::now() + 45ms;
            }
            auto began = Clock::now();
            decode(rt, &token, 1);
            llama_synchronize(rt.context.get());
            decode_seconds += std::chrono::duration<double>(Clock::now() - began).count();
            ++decode_steps;
        }
        auto reply = session->finish(pending).content;
        for (const auto &stop : session->additional_stops()) {
            if (!stop.empty() && reply.size() >= stop.size() && reply.compare(reply.size()-stop.size(), stop.size(), stop) == 0)
                reply.resize(reply.size()-stop.size());
        }
        if (reply != shown) listener.show(reply);
        double metrics[] = {double(fresh), double(generated), prefill > 0 ? fresh/prefill : 0,
                            decode_seconds > 0 ? decode_steps/decode_seconds : 0, ended ? 0.0 : 1.0};
        auto out = env->NewDoubleArray(5);
        if (out) env->SetDoubleArrayRegion(out, 0, 5, metrics);
        return out;
    } catch (const std::exception &error) {
        if (!follow_up || lane) {
            llama_memory_clear(llama_get_memory(rt.context.get()), true);
            rt.cached.clear();
        }
        fail(env, error);
        return nullptr;
    }
}
