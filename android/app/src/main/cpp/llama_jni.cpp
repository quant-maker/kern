#include <jni.h>
#include <android/log.h>

#include <algorithm>
#include <atomic>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <vector>

#include "llama.h"

#define LOG_TAG "QingyuLlama"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

namespace {

struct Session {
    llama_model * model = nullptr;
    llama_context * ctx = nullptr;
    const llama_vocab * vocab = nullptr;
    llama_context_params params{};
    std::atomic<bool> cancel{false};
};

std::once_flag g_backend_once;

void log_callback(enum ggml_log_level level, const char * text, void * /*user_data*/) {
    if (level >= GGML_LOG_LEVEL_WARN) {
        __android_log_print(ANDROID_LOG_WARN, LOG_TAG, "%s", text);
    }
}

void ensure_backend() {
    std::call_once(g_backend_once, []() {
        llama_log_set(log_callback, nullptr);
        llama_backend_init();
    });
}

jstring utf8_to_jstring(JNIEnv * env, const std::string & s) {
    std::vector<jchar> out;
    out.reserve(s.size());
    size_t i = 0;
    const size_t n = s.size();
    while (i < n) {
        unsigned char c = static_cast<unsigned char>(s[i]);
        uint32_t cp;
        if (c < 0x80) {
            cp = c;
            i += 1;
        } else if ((c >> 5) == 0x6 && i + 1 < n) {
            cp = ((c & 0x1F) << 6) | (static_cast<unsigned char>(s[i + 1]) & 0x3F);
            i += 2;
        } else if ((c >> 4) == 0xE && i + 2 < n) {
            cp = ((c & 0x0F) << 12) | ((static_cast<unsigned char>(s[i + 1]) & 0x3F) << 6)
                 | (static_cast<unsigned char>(s[i + 2]) & 0x3F);
            i += 3;
        } else if ((c >> 3) == 0x1E && i + 3 < n) {
            cp = ((c & 0x07) << 18) | ((static_cast<unsigned char>(s[i + 1]) & 0x3F) << 12)
                 | ((static_cast<unsigned char>(s[i + 2]) & 0x3F) << 6)
                 | (static_cast<unsigned char>(s[i + 3]) & 0x3F);
            i += 4;
        } else {
            cp = 0xFFFD;
            i += 1;
        }
        if (cp <= 0xFFFF) {
            out.push_back(static_cast<jchar>(cp));
        } else {
            cp -= 0x10000;
            out.push_back(static_cast<jchar>(0xD800 + (cp >> 10)));
            out.push_back(static_cast<jchar>(0xDC00 + (cp & 0x3FF)));
        }
    }
    return env->NewString(out.data(), static_cast<jsize>(out.size()));
}

// number of leading bytes that form complete UTF-8 characters
size_t utf8_complete_len(const std::string & s) {
    size_t complete = 0;
    size_t i = 0;
    const size_t n = s.size();
    while (i < n) {
        unsigned char c = static_cast<unsigned char>(s[i]);
        size_t len;
        if (c < 0x80) len = 1;
        else if ((c >> 5) == 0x6) len = 2;
        else if ((c >> 4) == 0xE) len = 3;
        else if ((c >> 3) == 0x1E) len = 4;
        else {
            complete = i + 1;
            i += 1;
            continue;
        }
        if (i + len > n) break;
        complete = i + len;
        i += len;
    }
    return complete;
}

bool emit_token(JNIEnv * env, jobject callback, jmethodID onToken, const std::string & text) {
    jstring js = utf8_to_jstring(env, text);
    if (js == nullptr) return false;
    jboolean cont = env->CallBooleanMethod(callback, onToken, js);
    env->DeleteLocalRef(js);
    if (env->ExceptionCheck()) {
        env->ExceptionClear();
        return false;
    }
    return cont == JNI_TRUE;
}

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_qingyu_ime_LlamaBridge_nativeInit(JNIEnv * env, jclass, jstring modelPath, jint nCtx, jint nThreads) {
    ensure_backend();
    if (modelPath == nullptr) return 0;
    const char * path = env->GetStringUTFChars(modelPath, nullptr);
    if (path == nullptr) return 0;
    std::string model_path(path);
    env->ReleaseStringUTFChars(modelPath, path);

    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    mp.load_mode = LLAMA_LOAD_MODE_MMAP;

    llama_model * model = llama_model_load_from_file(model_path.c_str(), mp);
    if (model == nullptr) {
        LOGE("failed to load model: %s", model_path.c_str());
        return 0;
    }
    const llama_vocab * vocab = llama_model_get_vocab(model);

    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = static_cast<uint32_t>(nCtx > 256 ? nCtx : 2048);
    cp.n_batch = 512;
    cp.n_ubatch = 512;
    cp.n_threads = nThreads > 0 ? nThreads : 4;
    cp.n_threads_batch = nThreads > 0 ? nThreads : 4;
    cp.no_perf = true;

    llama_context * ctx = llama_init_from_model(model, cp);
    if (ctx == nullptr) {
        LOGE("failed to create context");
        llama_model_free(model);
        return 0;
    }

    Session * s = new Session();
    s->model = model;
    s->ctx = ctx;
    s->vocab = vocab;
    s->params = cp;
    LOGI("model loaded: %s (n_ctx=%u, threads=%d)", model_path.c_str(), cp.n_ctx, cp.n_threads);
    return reinterpret_cast<jlong>(s);
}

extern "C" JNIEXPORT void JNICALL
Java_com_qingyu_ime_LlamaBridge_nativeFree(JNIEnv *, jclass, jlong handle) {
    Session * s = reinterpret_cast<Session *>(handle);
    if (s == nullptr) return;
    if (s->ctx != nullptr) llama_free(s->ctx);
    if (s->model != nullptr) llama_model_free(s->model);
    delete s;
}

extern "C" JNIEXPORT void JNICALL
Java_com_qingyu_ime_LlamaBridge_nativeCancel(JNIEnv *, jclass, jlong handle) {
    Session * s = reinterpret_cast<Session *>(handle);
    if (s != nullptr) s->cancel.store(true);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_qingyu_ime_LlamaBridge_nativeGenerate(JNIEnv * env, jclass, jlong handle,
                                              jstring promptStr, jint maxTokens,
                                              jfloat temp, jfloat topP, jint topK,
                                              jfloat repeatPenalty, jint seed, jobject callback) {
    Session * s = reinterpret_cast<Session *>(handle);
    if (s == nullptr || s->ctx == nullptr || s->vocab == nullptr) return -1;
    if (promptStr == nullptr || callback == nullptr) return -1;
    s->cancel.store(false);

    const char * prompt_c = env->GetStringUTFChars(promptStr, nullptr);
    if (prompt_c == nullptr) return -1;
    std::string prompt(prompt_c);
    env->ReleaseStringUTFChars(promptStr, prompt_c);

    const int32_t n_ctx = static_cast<int32_t>(s->params.n_ctx);
    int32_t n_tokens = -llama_tokenize(s->vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()),
                                       nullptr, 0, true, true);
    if (n_tokens <= 0) {
        LOGE("tokenize failed");
        return -1;
    }
    if (n_tokens >= n_ctx - 16) {
        LOGW("prompt too long: %d tokens (ctx %d)", n_tokens, n_ctx);
        return -2;
    }
    std::vector<llama_token> tokens(n_tokens);
    if (llama_tokenize(s->vocab, prompt.c_str(), static_cast<int32_t>(prompt.size()),
                       tokens.data(), n_tokens, true, true) < 0) {
        LOGE("tokenize failed (2)");
        return -1;
    }

    int32_t max_new = maxTokens;
    if (max_new > n_ctx - n_tokens - 1) max_new = n_ctx - n_tokens - 1;
    if (max_new <= 0) return -2;

    jclass cbClass = env->GetObjectClass(callback);
    if (cbClass == nullptr) return -1;
    jmethodID onToken = env->GetMethodID(cbClass, "onToken", "(Ljava/lang/String;)Z");
    if (onToken == nullptr) {
        env->DeleteLocalRef(cbClass);
        return -1;
    }

    llama_sampler * smpl = nullptr;
    llama_batch_ext * batch = llama_batch_ext_init(s->ctx);
    if (batch == nullptr) {
        env->DeleteLocalRef(cbClass);
        return -1;
    }

    int code = 0;
    llama_memory_clear(llama_get_memory(s->ctx), true);

    auto sparams = llama_sampler_chain_default_params();
    sparams.no_perf = true;
    smpl = llama_sampler_chain_init(sparams);
    const int32_t n_vocab = llama_vocab_n_tokens(s->vocab);
    llama_sampler_chain_add(smpl, llama_sampler_init_penalties(n_vocab, 64, repeatPenalty, 0.0f, 0.0f));
    if (topK > 0) llama_sampler_chain_add(smpl, llama_sampler_init_top_k(topK));
    llama_sampler_chain_add(smpl, llama_sampler_init_top_p(topP > 0.0f ? topP : 0.9f, 1));
    llama_sampler_chain_add(smpl, llama_sampler_init_temp(temp > 0.0f ? temp : 0.8f));
    llama_sampler_chain_add(smpl, llama_sampler_init_dist(static_cast<uint32_t>(seed)));

    // ---- process the prompt in chunks ----
    const int32_t chunk_max = 512;
    int32_t processed = 0;
    int32_t pos = 0;
    while (processed < n_tokens) {
        if (s->cancel.load()) {
            code = -3;
            break;
        }
        const int32_t chunk = std::min(chunk_max, n_tokens - processed);
        llama_batch_ext_clear(batch);
        for (int32_t i = 0; i < chunk; ++i) {
            const int32_t idx = llama_batch_ext_add_token(batch, 0, tokens[processed + i]);
            if (idx < 0) {
                code = -1;
                break;
            }
            llama_pos p = pos + i;
            llama_batch_ext_set_pos(batch, idx, &p);
        }
        if (code != 0) break;
        if (processed + chunk == n_tokens) {
            llama_batch_ext_set_output_logits(batch, chunk - 1, true);
        }
        if (llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) {
            LOGE("prompt decode failed");
            code = -1;
            break;
        }
        processed += chunk;
        pos += chunk;
    }

    // ---- generate ----
    std::string pending;
    if (code == 0) {
        for (int32_t i = 0; i < max_new; ++i) {
            if (s->cancel.load()) {
                code = -3;
                break;
            }
            const llama_token id = llama_sampler_sample(smpl, s->ctx, -1);
            if (llama_vocab_is_eog(s->vocab, id)) break;
            llama_sampler_accept(smpl, id);

            char buf[256];
            int32_t nb = llama_token_to_piece(s->vocab, id, buf, static_cast<int32_t>(sizeof(buf)), 0, true);
            if (nb < 0) {
                code = -1;
                break;
            }
            pending.append(buf, static_cast<size_t>(nb));

            const size_t ready = utf8_complete_len(pending);
            if (ready > 0) {
                std::string piece = pending.substr(0, ready);
                pending.erase(0, ready);
                if (!emit_token(env, callback, onToken, piece)) {
                    code = -3;
                    break;
                }
            }

            // feed the sampled token back, at the next position
            llama_batch_ext_clear(batch);
            const int32_t idx = llama_batch_ext_add_token(batch, 0, id);
            if (idx < 0) {
                code = -1;
                break;
            }
            llama_pos p = pos;
            llama_batch_ext_set_pos(batch, idx, &p);
            llama_batch_ext_set_output_logits(batch, idx, true);
            if (llama_process(s->ctx, LLAMA_PROCESS_TYPE_DECODE, batch) != 0) {
                LOGE("decode failed at token %d", i);
                code = -1;
                break;
            }
            pos += 1;
        }
        if (code == 0 && !pending.empty()) {
            if (!emit_token(env, callback, onToken, pending)) code = -3;
        }
    }

    if (batch != nullptr) llama_batch_ext_free(batch);
    if (smpl != nullptr) llama_sampler_free(smpl);
    env->DeleteLocalRef(cbClass);
    return code;
}
