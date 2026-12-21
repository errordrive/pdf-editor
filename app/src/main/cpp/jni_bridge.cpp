// C++ JNI bridge: Java shell <-> Rust core (fontpdf_core.h) and the
// C++ color analysis (color_sample.h). String conversion goes through
// explicit UTF-8 byte arrays so Bangla text survives intact (JNI's
// modified UTF-8 would corrupt characters outside the BMP / surrogates).

#include <jni.h>

#include <string>
#include <vector>

#include "color_sample.h"
#include "fontpdf_core.h"

namespace {

// RAII wrapper for a Rust-allocated string.
struct RustString {
    char* ptr;
    explicit RustString(char* p) : ptr(p) {}
    ~RustString() { fontpdf_free_string(ptr); }
    RustString(const RustString&) = delete;
    RustString& operator=(const RustString&) = delete;
};

std::string jstring_to_utf8(JNIEnv* env, jstring s) {
    if (s == nullptr) return std::string();
    jclass string_class = env->FindClass("java/lang/String");
    jmethodID get_bytes = env->GetMethodID(string_class, "getBytes", "(Ljava/lang/String;)[B");
    jstring charset = env->NewStringUTF("UTF-8");
    auto bytes = static_cast<jbyteArray>(env->CallObjectMethod(s, get_bytes, charset));
    env->DeleteLocalRef(charset);
    env->DeleteLocalRef(string_class);
    if (bytes == nullptr) return std::string();
    jsize len = env->GetArrayLength(bytes);
    std::string out(static_cast<size_t>(len), '\0');
    if (len > 0) {
        env->GetByteArrayRegion(bytes, 0, len, reinterpret_cast<jbyte*>(&out[0]));
    }
    env->DeleteLocalRef(bytes);
    return out;
}

jstring utf8_to_jstring(JNIEnv* env, const char* utf8) {
    if (utf8 == nullptr) return env->NewStringUTF("");
    jclass string_class = env->FindClass("java/lang/String");
    jmethodID ctor = env->GetMethodID(string_class, "<init>", "([BLjava/lang/String;)V");
    size_t len = std::char_traits<char>::length(utf8);
    jbyteArray bytes = env->NewByteArray(static_cast<jsize>(len));
    if (len > 0) {
        env->SetByteArrayRegion(bytes, 0, static_cast<jsize>(len),
                                reinterpret_cast<const jbyte*>(utf8));
    }
    jstring charset = env->NewStringUTF("UTF-8");
    auto result = static_cast<jstring>(env->NewObject(string_class, ctor, bytes, charset));
    env->DeleteLocalRef(bytes);
    env->DeleteLocalRef(charset);
    env->DeleteLocalRef(string_class);
    return result;
}

}  // namespace

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_nayem_pdfeditor_NativeBridge_nativeExtract(JNIEnv* env, jclass, jstring path) {
    std::string p = jstring_to_utf8(env, path);
    RustString json(fontpdf_extract(p.c_str()));
    return utf8_to_jstring(env, json.ptr);
}

JNIEXPORT jstring JNICALL
Java_com_nayem_pdfeditor_NativeBridge_nativeApply(JNIEnv* env, jclass, jstring in_path,
                                                  jstring out_path, jstring edits_json) {
    std::string inp = jstring_to_utf8(env, in_path);
    std::string outp = jstring_to_utf8(env, out_path);
    std::string json = jstring_to_utf8(env, edits_json);
    RustString result(fontpdf_apply(inp.c_str(), outp.c_str(), json.c_str()));
    return utf8_to_jstring(env, result.ptr);
}

JNIEXPORT jstring JNICALL
Java_com_nayem_pdfeditor_NativeBridge_nativeMakeSample(JNIEnv* env, jclass, jstring out_path) {
    std::string outp = jstring_to_utf8(env, out_path);
    RustString result(fontpdf_make_sample(outp.c_str()));
    return utf8_to_jstring(env, result.ptr);
}

JNIEXPORT jstring JNICALL
Java_com_nayem_pdfeditor_NativeBridge_nativeVersion(JNIEnv* env, jclass) {
    RustString version(fontpdf_version());
    return utf8_to_jstring(env, version.ptr);
}

// Returns int[4]: {bgArgb, textArgb, bgUniform ? 1 : 0, bgSpread}
JNIEXPORT jintArray JNICALL
Java_com_nayem_pdfeditor_NativeBridge_nativeSampleColors(
        JNIEnv* env, jclass, jintArray pixels, jint width, jint height,
        jint x0, jint y0, jint x1, jint y1) {
    jintArray result = env->NewIntArray(4);
    jint values[4] = {static_cast<jint>(0xFFFFFFFF), static_cast<jint>(0xFF000000), 1, 0};
    if (pixels != nullptr && width > 0 && height > 0) {
        jsize len = env->GetArrayLength(pixels);
        if (len >= width * height) {
            std::vector<int32_t> buf(static_cast<size_t>(width) * height);
            env->GetIntArrayRegion(pixels, 0, width * height,
                                   reinterpret_cast<jint*>(buf.data()));
            ColorSample s = sample_colors(buf.data(), width, height, x0, y0, x1, y1);
            values[0] = s.bg_argb;
            values[1] = s.text_argb;
            values[2] = s.bg_uniform ? 1 : 0;
            values[3] = s.bg_spread;
        }
    }
    env->SetIntArrayRegion(result, 0, 4, values);
    return result;
}

}  // extern "C"
