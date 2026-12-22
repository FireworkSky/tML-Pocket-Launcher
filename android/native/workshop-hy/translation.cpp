#include <jni.h>
#include "llama.h"

#include <algorithm>
#include <memory>
#include <mutex>
#include <stdexcept>
#include <string>
#include <vector>

#ifdef __ANDROID__
#include <asm/hwcap.h>
#include <sys/auxv.h>
#endif

namespace {
constexpr int ContextSize = 2048;
constexpr int BatchSize = 128;
constexpr int MaxPromptTokens = 1250;
constexpr llama_token Bos = 120000;
constexpr llama_token User = 120006;
constexpr llama_token Assistant = 120007;
constexpr llama_token Eos = 120020;

using Model = std::unique_ptr<llama_model, decltype(&llama_model_free)>;
using Context = std::unique_ptr<llama_context, decltype(&llama_free)>;
using Sampler = std::unique_ptr<llama_sampler, decltype(&llama_sampler_free)>;

// A handle belongs to one worker, including all inference and close calls.
class Translator {
    Model model{nullptr, llama_model_free};
    Context context{nullptr, llama_free};
    const llama_vocab *vocab;
    std::vector<llama_token> previousPrompt;

    int reusePrefix(const std::vector<llama_token> &ids) {
        // Decode the final token even for identical requests to refresh the logits.
        int shared = 0;
        while (shared + 1 < static_cast<int>(ids.size()) &&
               shared < static_cast<int>(previousPrompt.size()) && previousPrompt[shared] == ids[shared]) {
            ++shared;
        }
        previousPrompt.clear(); // A cancelled prefill must never be reused.
        auto memory = llama_get_memory(context.get());
        if (shared && llama_memory_seq_rm(memory, 0, shared, -1) &&
            llama_memory_seq_pos_min(memory, 0) == 0 && llama_memory_seq_pos_max(memory, 0) == shared - 1) {
            return shared;
        }
        llama_memory_clear(memory, false);
        return 0;
    }

    Sampler makeSampler() const {
        Sampler sampler(llama_sampler_chain_init(llama_sampler_chain_default_params()), llama_sampler_free);
        if (!sampler) throw std::runtime_error("sampler");
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_penalties(llama_vocab_n_tokens(vocab), 64, 1.05f, 0, 0));
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_k(20));
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_top_p(0.6f, 1));
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_temp(0.7f));
        llama_sampler_chain_add(sampler.get(), llama_sampler_init_dist(2026));
        return sampler;
    }

public:
    explicit Translator(const std::string &path) {
        static std::once_flag started;
        std::call_once(started, [] {
            llama_log_set([](ggml_log_level, const char *, void *) {}, nullptr);
            llama_backend_init();
        });
        auto args = llama_model_default_params();
        args.n_gpu_layers = 0;
        args.load_mode = LLAMA_LOAD_MODE_MMAP;
        args.use_extra_bufts = true;
        model.reset(llama_model_load_from_file(path.c_str(), args));
        if (!model) throw std::runtime_error("model");
        vocab = llama_model_get_vocab(model.get());
        if (!vocab || llama_vocab_bos(vocab) != Bos || llama_vocab_eos(vocab) != Eos) {
            throw std::runtime_error("vocabulary");
        }
        auto params = llama_context_default_params();
        params.n_ctx = ContextSize;
        params.n_batch = BatchSize;
        params.n_ubatch = BatchSize;
        params.n_threads = 4;
        params.n_threads_batch = 4;
        context.reset(llama_init_from_model(model.get(), params));
        if (!context || !llama_get_memory(context.get())) throw std::runtime_error("context");
    }

    std::string translate(JNIEnv *env, const std::string &prompt, jobject cancel) {
        auto clazz = env->GetObjectClass(cancel);
        if (!clazz) return {};
        jmethodID check = env->GetMethodID(clazz, "getAsBoolean", "()Z");
        if (!check) return {};
        auto cancelled = [&] {
            auto stop = env->CallBooleanMethod(cancel, check);
            return env->ExceptionCheck() || stop;
        };
        if (cancelled()) return {};

        // The worker supplies the instruction and text. Only the template adds control tokens.
        std::vector<llama_token> ids(MaxPromptTokens + 3);
        int count = llama_tokenize(vocab, prompt.data(), static_cast<int>(prompt.size()),
                                   ids.data() + 2, MaxPromptTokens, false, false);
        if (count < 1 || count > MaxPromptTokens) return {};
        ids[0] = Bos;
        ids[1] = User;
        ids[count + 2] = Assistant;
        count += 3;
        ids.resize(count);

        auto ctx = context.get();
        for (int i = reusePrefix(ids); i < count; i += BatchSize) {
            if (cancelled()) return {};
            if (llama_decode(ctx, llama_batch_get_one(ids.data() + i, std::min(count - i, BatchSize)))) {
                throw std::runtime_error("prompt");
            }
        }
        previousPrompt.swap(ids);
        auto sampler = makeSampler();
        std::string result;
        const int limit = std::min({ContextSize - 1 - count, 768, std::max(36, (count - 45) * 3 + 16)});
        for (int i = 0; i < limit; ++i) {
            if (cancelled()) return {};
            llama_token token = llama_sampler_sample(sampler.get(), ctx, -1);
            if (token == Eos || llama_vocab_is_eog(vocab, token)) return result;
            char piece[1024];
            int length = llama_token_to_piece(vocab, token, piece, sizeof piece, 0, false);
            if (length < 0 || result.size() + length > 16384) return {};
            result.append(piece, length);
            if (llama_decode(ctx, llama_batch_get_one(&token, 1))) throw std::runtime_error("decode");
        }
        return {}; // The caller falls back to the original rather than a partial translation.
    }
};

std::string bytes(JNIEnv *env, jbyteArray input) {
    if (!input) throw std::invalid_argument("input");
    jsize length = env->GetArrayLength(input);
    std::string data(length, '\0');
    env->GetByteArrayRegion(input, 0, length, reinterpret_cast<jbyte *>(data.data()));
    if (env->ExceptionCheck()) throw std::runtime_error("input");
    return data;
}

void failure(JNIEnv *env, const char *message) {
    if (env->ExceptionCheck()) return;
    jclass type = env->FindClass("java/lang/IllegalStateException");
    if (type) env->ThrowNew(type, message);
}
} // namespace

#define API(name) Java_app_com_tmlpocket_feature_launcher_ui_WorkshopModel_##name

extern "C" JNIEXPORT jlong JNICALL API(openNative)(JNIEnv *env, jclass, jbyteArray path) {
    try {
#ifdef __ANDROID__
        const auto hw = getauxval(AT_HWCAP);
        if (!(hw & HWCAP_ASIMDDP) || !(hw & HWCAP_ASIMDHP)) {
            failure(env, "cpu");
            return 0;
        }
#endif
        return reinterpret_cast<jlong>(new Translator(bytes(env, path)));
    } catch (const std::exception &e) {
        failure(env, e.what());
    } catch (...) {
        failure(env, "init");
    }
    return 0;
}

extern "C" JNIEXPORT jbyteArray JNICALL API(inferNative)(JNIEnv *env, jclass, jlong handle,
                                                        jbyteArray text, jobject cancel) {
    try {
        if (!handle || !cancel) throw std::invalid_argument("inference");
        auto result = reinterpret_cast<Translator *>(handle)->translate(env, bytes(env, text), cancel);
        if (env->ExceptionCheck() || result.empty()) return nullptr;
        auto length = static_cast<jsize>(result.size());
        auto output = env->NewByteArray(length);
        if (output) env->SetByteArrayRegion(output, 0, length, reinterpret_cast<const jbyte *>(result.data()));
        return output;
    } catch (const std::exception &e) {
        failure(env, e.what());
    } catch (...) {
        failure(env, "inference");
    }
    return nullptr;
}

extern "C" JNIEXPORT void JNICALL API(closeNative)(JNIEnv *, jclass, jlong handle) {
    delete reinterpret_cast<Translator *>(handle);
}
