// Opt-in direct Gemma text inference. One mmap, one model, no concurrent
// access. The caller serializes access with the regular inference gate.
#include "prefix_api.h"
#include <sstream>
#include <unordered_map>
namespace {
using namespace std;
using Bytes = vector<unsigned char>;
using Clock = chrono::steady_clock;
constexpr int span_size = 32003;

void require(bool ok, const string& label) {
    if (!ok) throw runtime_error(label);
}
template <auto destroy>
struct Delete {
    template <class T>
    void operator()(T* ptr) const {
        destroy(ptr);
    }
};

struct Mapping {
    const char* data;
    size_t size;
    Mapping(int fd, size_t expected) : size(expected) {
        struct stat st {};
        require(fstat(fd, &st) == 0 && st.st_size == size && size > 2000000000ULL, "Model size");
        data = static_cast<const char*>(mmap(nullptr, size, PROT_READ, MAP_PRIVATE, fd, 0));
        require(data != MAP_FAILED, "Model mapping");
    }
    ~Mapping() { munmap(const_cast<char*>(data), size); }
};

struct Graph {
    unique_ptr<TfLiteModel, Delete<TfLiteModelDelete>> model;
    unique_ptr<TfLiteDelegate, Delete<TfLiteXNNPackDelegateDelete>> xnn;
    unique_ptr<TfLiteInterpreter, Delete<TfLiteInterpreterDelete>> runtime;
    Graph(const Mapping& file, size_t start, size_t end, bool accelerate = false,
          const char* weightPath = nullptr) {
        require(start < end && end <= file.size, "Graph range");
        model.reset(TfLiteModelCreate(file.data + start, end - start));
        require(bool(model), "Gemma graph");
        unique_ptr<TfLiteInterpreterOptions, Delete<TfLiteInterpreterOptionsDelete>> opts(
            TfLiteInterpreterOptionsCreate());
        require(bool(opts), "Interpreter options");
        TfLiteInterpreterOptionsSetNumThreads(opts.get(), 4);
        if (accelerate) {
            XnnOptions x = TfLiteXNNPackDelegateOptionsDefault();
            x.threads = 4;
            x.flags |= 0x48;  // dynamic fully connected + latest operators
            // Decode and prefill signatures refer to the same packed weights.
            require(weightPath || TfLiteXNNPackDelegateCanUseInMemoryWeightCacheProvider(), "No shared XNNPACK weights");
            x.path = weightPath ? weightPath : TfLiteXNNPackDelegateInMemoryFilePath();
            xnn.reset(TfLiteXNNPackDelegateCreate(&x));
            require(bool(xnn), "XNNPACK");
            TfLiteInterpreterOptionsAddDelegate(opts.get(), xnn.get());
        }
        runtime.reset(TfLiteInterpreterCreate(model.get(), opts.get()));
        require(bool(runtime), "Interpreter");
    }
};
struct Runner {
    unique_ptr<TfLiteSignatureRunner, Delete<TfLiteSignatureRunnerDelete>> r;
    Runner(Graph& graph, const char* key) : r(TfLiteInterpreterGetSignatureRunner(graph.runtime.get(), key)) {
        require(r && !TfLiteSignatureRunnerAllocateTensors(r.get()), string("Allocate ") + key);
    }
    TfLiteTensor* in(const string& key) {
        auto t = TfLiteSignatureRunnerGetInputTensor(r.get(), key.c_str());
        require(t && TfLiteTensorData(t), key);
        return t;
    }
    const TfLiteTensor* out(const string& key) {
        auto t = TfLiteSignatureRunnerGetOutputTensor(r.get(), key.c_str());
        require(t && TfLiteTensorData(t), key);
        return t;
    }
    void run() { require(!TfLiteSignatureRunnerInvoke(r.get()), "Gemma execution"); }
};

struct Request {
    JNIEnv* env;
    jobject callback;
    jmethodID stopped;
    Request(JNIEnv* env, jobject callback)
        : env(env),
          callback(callback),
          stopped(env->GetMethodID(env->GetObjectClass(callback), "isStopped", "()Z")) {}
    void check() {
        if (env->CallBooleanMethod(callback, stopped) || env->ExceptionCheck())
            throw runtime_error("Stopped");
    }
};

// Compact block layout per head: keys [tokens,width], values [width,tokens].
// Only active positions cross the JNI boundary. Inputs are never read from a
// previous request. Each chunk restores its own causal prefix.
struct Cache {
    int pos = 0;
    Bytes bytes;
    int heads, layers, perToken;
    explicit Cache(bool small)
        : heads(small ? 1 : 2), layers(small ? 15 : 24), perToken(small ? 9216 : 28672) {}
    void transfer(Runner& r, bool restore, bool draft = false) {
        require(pos > 0 && pos <= 4096, "prefix length");
        if (!restore) bytes.resize(pos * perToken);
        require(bytes.size() == pos * perToken, "cache length");
        // Gemma 4's drafter shares only the final local/global KV pair.
        const int first = draft ? layers - 2 : 0;
        size_t off = draft ? size_t(pos) * (perToken - heads * 2 * (256 + 512)) : 0;
        for (int i = first; i < layers; i++)
            for (char kv : {'k', 'v'}) {
                string key = string("kv_cache_") + kv + "_" + to_string(i);
                const auto* t = restore ? r.in(key) : r.out(key);
                int width = TfLiteTensorDim(t, kv == 'k' ? 3 : 2);
                require(
                    (width == 256 || width == 512) && TfLiteTensorByteSize(t) == span_size * width * heads,
                    "KV geometry");
                auto* p = (unsigned char*)TfLiteTensorData(t);
                const int rows = kv == 'k' ? 1 : width;
                const size_t n = kv == 'k' ? pos * width : pos;
                for (int head = 0; head < heads; head++)
                    for (int j = 0; j < rows; j++) {
                        require(off + n <= bytes.size(), "bounds");
                        auto* row = p + span_size * (head * width + j);
                        if (restore)
                            memcpy(row, bytes.data() + off, n);
                        else
                            memcpy(bytes.data() + off, row, n);
                        off += n;
                    }
            }
        require(off == bytes.size(), "KV coverage");
    }
};

struct Run {
    Mapping file;
    bool small;
    string cachePath;
    Graph embeddingGraph, layerGraph, text;
    Runner embed, layer, decode, prefill;
    size_t textEnd;
    unique_ptr<Graph> draftGraph;
    unique_ptr<Runner> draft, verify;
    sentencepiece::SentencePieceProcessor tokenizer;
    Run(int fd, size_t size, size_t end, bool e2, const string& weights)
        : file(fd, size),
          small(e2), cachePath(weights),
          embeddingGraph(file, 4734976, e2 ? 108546696 : 175655560),
          layerGraph(file, e2 ? 108560384 : 175669248, e2 ? 1393078776 : 1012447760),
          text(file, e2 ? 1725530112 : 1354334208, end, true, cachePath.empty() ? nullptr : cachePath.c_str()),
          embed(embeddingGraph, "embedder"),
          layer(layerGraph, "per_layer_embedder"),
          decode(text, "decode"),
          prefill(text, "prefill_128"), textEnd(end) {
        require(tokenizer.LoadFromSerializedProto(string(file.data + 32768, 4721781 - 32768)).ok() &&
                    tokenizer.GetPieceSize() == 262144 && tokenizer.bos_id() == 2 &&
                    tokenizer.IdToPiece(106) == "<turn|>",
                "Gemma tokenizer");
    }
    // The full package hash is checked against the application catalog before mapping.
    // Copy only the projections present in this signature (prefill uses fewer than decode).
    int activeAdapter = -1;
    void bind(int task, size_t start, size_t stride, size_t indexSize) {
        require(task >= 0 && task < 3 && start <= file.size && stride > 0 &&
                stride <= (file.size-start)/3 && indexSize <= file.size-start-3*stride, "Package bounds");
        if (activeAdapter == task) return;
        activeAdapter = -1;
        const auto* index = file.data + start + stride * 3;
        istringstream entries(string(index, indexSize));
        unordered_map<string,pair<size_t,size_t>> weights;
        string name;
        size_t pos, bytes;
        while (entries >> name >> pos >> bytes) {
            require(pos < stride && bytes > 0 && bytes <= stride-pos, "Adapter range");
            require(weights.emplace(name,make_pair(pos,bytes)).second, "Duplicate adapter input");
        }
        require(weights.size() == (small ? 200 : 264), "Adapter count");
        const auto* base = file.data + start + stride * task;
        for (auto* runner : {&prefill, &decode}) {
            auto* signature = runner->r.get();
            size_t bound = 0;
            for (size_t i = 0; i < TfLiteSignatureRunnerGetInputCount(signature); ++i) {
                const char* key = TfLiteSignatureRunnerGetInputName(signature, i);
                require(key != nullptr, "Missing input name");
                auto item = weights.find(key);
                if (item == weights.end()) continue;
                auto* t = runner->in(key);
                auto [offset,n] = item->second;
                require(TfLiteTensorByteSize(t) == n, "Adapter tensor size");
                memcpy(TfLiteTensorData(t), base + offset, n);
                ++bound;
            }
            require(bound == (runner == &decode ? weights.size() : (small ? 116 : 188)), "Adapter coverage");
        }
        activeAdapter = task;
    }
    void embedding(Runner& op, Runner& dst, const char* key, int row, int id) {
        *(int*)TfLiteTensorData(op.in("token_ids")) = id;
        op.run();
        auto src = op.out("embeddings");
        auto out = dst.in(key);
        size_t n = TfLiteTensorByteSize(src);
        require((row + 1) * n <= TfLiteTensorByteSize(out), "embedding bounds");
        memcpy((char*)TfLiteTensorData(out) + row * n, TfLiteTensorData(src), n);
    }
    void positions(Runner& r, int p, int count) {
        require(p >= 0 && count > 0 && p + count <= 4096, "chunk");
        for (auto key : {"mask", "input_pos", "param_tensor"}) {
            auto t = r.in(key);
            memset(TfLiteTensorData(t), 0, TfLiteTensorByteSize(t));
        }
        require(TfLiteTensorByteSize(r.in("param_tensor")) >= 3 * sizeof(int) &&
                    TfLiteTensorByteSize(r.in("input_pos")) >= count * sizeof(int) &&
                    TfLiteTensorByteSize(r.in("mask")) >= count * span_size,
                "Input geometry");
        auto params = (int*)TfLiteTensorData(r.in("param_tensor"));
        params[0] = p;
        params[1] = params[2] = p + count;
        for (int i = 0; i < count; i++) {
            ((int*)TfLiteTensorData(r.in("input_pos")))[i] = p + i;
            memset((char*)TfLiteTensorData(r.in("mask")) + span_size * i, 1, p + i + 1);
        }
    }
    void evaluate(Cache& state, Runner& r, const int* tokens, int count) {
        positions(r, state.pos, count);
        for (auto key : {"embeddings", "per_layer_embeddings"}) {
            auto t = r.in(key);
            memset(TfLiteTensorData(t), 0, TfLiteTensorByteSize(t));
        }
        for (int i = 0; i < count; ++i) {
            embedding(embed, r, "embeddings", i, tokens[i]);
            embedding(layer, r, "per_layer_embeddings", i, tokens[i]);
        }
        if (state.pos) state.transfer(r, true);
        r.run();
    }
    void step(Cache& state, const int* tokens, int count, bool single) {
        Runner& r = single ? decode : prefill;
        require(count > 0 && count <= (single ? 1 : 128), "chunk");
        evaluate(state, r, tokens, count);
        state.pos += count;
        state.transfer(r, false);
    }

    static int greedy(Runner& r, int row = 0) {
        auto* logits = r.out("logits");
        constexpr size_t vocab = 262144;
        require(TfLiteTensorByteSize(logits) >= (row + 1) * vocab * sizeof(float), "Logit size");
        auto* z = static_cast<float*>(TfLiteTensorData(logits)) + row * vocab;
        int id = int(max_element(z, z + vocab) - z);
        require(isfinite(z[id]), "Nonfinite logit");
        return id;
    }

    void initMtp() {
        if (draft) return;
        // Only called for full-hash-pinned layouts with this exact pair of signatures.
        const size_t start = (textEnd + 16383) & ~size_t(16383);
        const size_t length = small ? 44325712 : 45126160;
        auto graph = make_unique<Graph>(file, start, start + length, true);
        auto proposer = make_unique<Runner>(*graph, "mtp_drafter");
        auto verifier = make_unique<Runner>(text, "verify");
        require(TfLiteTensorByteSize(verifier->in("input_pos")) == 4 * sizeof(int), "Verifier depth");
        draftGraph = std::move(graph);
        draft = std::move(proposer);
        verify = std::move(verifier);
    }

    // One ordinary decode primes the active LoRA resources and yields the first
    // hidden state. Verify the current token and three proposals in a single pass.
    int speculate(Request& request, Cache& state, int token, int* result, int previousRow) {
        initMtp();
        const size_t width = (small ? 1536 : 2560) * sizeof(float);
        const auto* hidden = previousRow < 0 ? decode.out("activations") : verify->out("activations");
        int row = max(0, previousRow);
        positions(*draft, state.pos - 1, 1);
        state.transfer(*draft, true, true);
        int ids[4] = {token};
        for (int i = 1; i < 4; ++i) {
            request.check();
            auto* input = draft->in("activations");
            require(TfLiteTensorByteSize(input) == 2 * width &&
                    TfLiteTensorByteSize(hidden) >= (row + 1) * width, "Drafter width");
            embedding(embed, *draft, "activations", 0, ids[i - 1]);
            memcpy(static_cast<char*>(TfLiteTensorData(input)) + width,
                   static_cast<const char*>(TfLiteTensorData(hidden)) + row * width, width);
            draft->run();
            ids[i] = greedy(*draft);
            hidden = draft->out("projected_activations");
            row = 0;
        }
        request.check();
        evaluate(state, *verify, ids, 4);
        int accepted = 0;
        for (;;) {
            result[accepted] = greedy(*verify, accepted);
            if (accepted == 3 || result[accepted] != ids[accepted + 1]) break;
            ++accepted;
        }
        // Never export rejected KV rows. The last output token has yet to be processed.
        state.pos += accepted + 1;
        state.transfer(*verify, false);
        return accepted + 1;
    }
    void process(Request& request, Cache& state, const vector<int>& tokens, int length) {
        for (int i = 0; i < length; i += 128) {
            request.check();
            step(state, &tokens[i], min(length - i, 128), false);
        }
        request.check();
    }
};

vector<int> input(JNIEnv* env, jintArray data) {
    int n = env->GetArrayLength(data);
    require(n > 0 && n <= 4096, "Token count");
    vector<int> ids(n);
    env->GetIntArrayRegion(data, 0, n, ids.data());
    for (int id : ids) require(id >= 0 && id < 262144, "Token id");
    return ids;
}
void fail(JNIEnv* env, const exception& error) {
    if (!env->ExceptionCheck())
        env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), error.what());
}
}  // namespace

#define PREFIX(name) Java_dev_kalle_aichat_PrefixNative_##name
extern "C" JNIEXPORT jlong JNICALL PREFIX(open)(JNIEnv* env, jobject, jint fd, jlong size, jlong end,
                                                jboolean small, jbyteArray weights) {
    try {
        string path;
        if (weights) {
            path.resize(env->GetArrayLength(weights));
            env->GetByteArrayRegion(weights, 0, path.size(), reinterpret_cast<jbyte*>(path.data()));
        }
        return reinterpret_cast<jlong>(new Run(fd, size, end, small, path));
    } catch (const exception& e) {
        fail(env, e);
        return 0;
    }
}
extern "C" JNIEXPORT void JNICALL PREFIX(bind)(JNIEnv* env, jobject, jlong handle, jint task,
                                               jlong start, jint stride, jint indexSize) {
    try {
        reinterpret_cast<Run*>(handle)->bind(task, start, stride, indexSize);
    } catch (const exception& e) { fail(env, e); }
}
extern "C" JNIEXPORT void JNICALL PREFIX(close)(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<Run*>(handle);
}
extern "C" JNIEXPORT jintArray JNICALL PREFIX(encode)(JNIEnv* env, jobject, jlong handle, jbyteArray data) {
    try {
        string s(env->GetArrayLength(data), '\0');
        env->GetByteArrayRegion(data, 0, s.size(), reinterpret_cast<jbyte*>(s.data()));
        vector<int> ids;
        require(reinterpret_cast<Run*>(handle)->tokenizer.Encode(s, &ids).ok(), "Tokenization");
        auto result = env->NewIntArray(ids.size());
        if (result) env->SetIntArrayRegion(result, 0, ids.size(), ids.data());
        return result;
    } catch (const exception& e) {
        fail(env, e);
        return nullptr;
    }
}
extern "C" JNIEXPORT jbyteArray JNICALL PREFIX(prepare)(JNIEnv* env, jobject, jlong handle, jintArray tokens,
                                                        jobject stop) {
    try {
        auto& run = *reinterpret_cast<Run*>(handle);
        auto ids = input(env, tokens);
        Cache state(run.small);
        Request request(env, stop);
        run.process(request, state, ids, ids.size());
        auto result = env->NewByteArray(state.bytes.size());
        if (result) env->SetByteArrayRegion(result, 0, state.bytes.size(), (jbyte*)state.bytes.data());
        return result;
    } catch (const exception& e) {
        fail(env, e);
        return nullptr;
    }
}
extern "C" JNIEXPORT jdoubleArray JNICALL PREFIX(generate)(JNIEnv* env, jobject, jlong handle,
                                                           jbyteArray cache, jintArray remaining, jint limit, jboolean mtp,
                                                           jobject callback) {
    try {
        auto& run = *reinterpret_cast<Run*>(handle);
        auto ids = input(env, remaining);
        Request request(env, callback);
        Cache state(run.small);
        int n = env->GetArrayLength(cache);
        require(n > 0 && n % state.perToken == 0, "Invalid snapshot");
        state.pos = n / state.perToken;
        require(limit > 0 && limit <= 1024 && state.pos + ids.size() + limit <= 4096, "Context limit");
        state.bytes.resize(n);
        env->GetByteArrayRegion(cache, 0, n, (jbyte*)state.bytes.data());
        run.process(request, state, ids, ids.size() - 1);
        auto start = Clock::now();
        auto emit = env->GetMethodID(env->GetObjectClass(callback), "onText", "([B)V");
        vector<int> reply;
        int x = ids.back();
        int previous = -1, rounds = 0, accepted = 0;
        bool finished = false;
        while (!finished && reply.size() < size_t(limit)) {
            request.check();
            int next[4], count = 1;
            if (mtp && !reply.empty() && state.pos + 4 <= 4096 && reply.size() + 4 <= size_t(limit)) {
                count = run.speculate(request, state, x, next, previous);
                previous = count - 1;
                ++rounds;
                accepted += previous;
            } else {
                run.step(state, &x, 1, true);
                next[0] = Run::greedy(run.decode);
                previous = -1;
            }
            for (int i = 0; i < count; ++i) {
                x = next[i];
                if (x == 106 || x == 1 || x == 50) { finished = true; break; }
                reply.push_back(x);
            }
            if (finished && count == 1) break;
            string text;
            require(run.tokenizer.Decode(reply, &text).ok(), "Detokenization");
            auto bytes = env->NewByteArray(text.size());
            if (!bytes) return nullptr;
            env->SetByteArrayRegion(bytes, 0, text.size(), (jbyte*)text.data());
            env->CallVoidMethod(callback, emit, bytes);
            env->DeleteLocalRef(bytes);
            if (env->ExceptionCheck()) return nullptr;
        }
        auto duration = chrono::duration<double>(Clock::now() - start).count();
        double metrics[] = {double(reply.size()), duration, double(rounds), double(accepted)};
        auto result = env->NewDoubleArray(4);
        if (result) env->SetDoubleArrayRegion(result, 0, 4, metrics);
        return result;
    } catch (const exception& e) {
        fail(env, e);
        return nullptr;
    }
}
