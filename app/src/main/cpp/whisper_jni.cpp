#include <jni.h>

#include <algorithm>
#include <string>
#include <thread>
#include <vector>

#include "whisper.h"

extern "C" {

JNIEXPORT jlong JNICALL
Java_io_github_jpzh_asr_WhisperNative_nativeInit(JNIEnv *env, jobject /*thiz*/, jstring path) {
    if (path == nullptr) return 0;
    const char *p = env->GetStringUTFChars(path, nullptr);
    if (p == nullptr) return 0;

    whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;
    whisper_context *ctx = whisper_init_from_file_with_params(p, cparams);

    env->ReleaseStringUTFChars(path, p);
    return reinterpret_cast<jlong>(ctx);
}

JNIEXPORT jstring JNICALL
Java_io_github_jpzh_asr_WhisperNative_nativeTranscribe(JNIEnv *env, jobject /*thiz*/, jlong handle,
                                                       jfloatArray samples, jstring lang) {
    auto *ctx = reinterpret_cast<whisper_context *>(handle);
    if (ctx == nullptr || samples == nullptr) return nullptr;

    const jsize n = env->GetArrayLength(samples);
    if (n <= 0) return nullptr;

    std::vector<float> pcm(static_cast<size_t>(n));
    env->GetFloatArrayRegion(samples, 0, n, pcm.data());

    whisper_full_params params = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    params.print_realtime = false;
    params.print_progress = false;
    params.print_special = false;
    params.print_timestamps = false;
    params.translate = false;
    params.no_context = true;
    params.single_segment = false;
    params.suppress_blank = true;
    params.temperature = 0.0f;
    params.n_threads = std::max(2, static_cast<int>(std::thread::hardware_concurrency()) - 1);

    std::string language("ja");
    if (lang != nullptr) {
        const char *l = env->GetStringUTFChars(lang, nullptr);
        if (l != nullptr) {
            language = l;
            env->ReleaseStringUTFChars(lang, l);
        }
    }
    params.language = language.c_str();

    std::string out;
    if (whisper_full(ctx, params, pcm.data(), n) == 0) {
        const int segs = whisper_full_n_segments(ctx);
        for (int i = 0; i < segs; ++i) {
            const char *t = whisper_full_get_segment_text(ctx, i);
            if (t != nullptr) out += t;
        }
    }

    return env->NewStringUTF(out.c_str());
}

JNIEXPORT void JNICALL
Java_io_github_jpzh_asr_WhisperNative_nativeRelease(JNIEnv * /*env*/, jobject /*thiz*/, jlong handle) {
    auto *ctx = reinterpret_cast<whisper_context *>(handle);
    if (ctx != nullptr) whisper_free(ctx);
}

}  // extern "C"
