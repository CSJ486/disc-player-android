#include <jni.h>
#include <android/log.h>
#include <cstdint>

#define LOG_TAG "BluRayBridge"

#ifdef HAVE_LIBBLURAY
extern "C" {
#include <libbluray/bluray.h>
}

struct BluRaySession {
    BLURAY* bd = nullptr;
    ~BluRaySession() {
        if (bd) {
            bd_close(bd);
            bd = nullptr;
        }
    }
};

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_example_nativebridge_BluRayNativeBridge_nativeOpen(JNIEnv* env, jobject, jstring pathStr) {
    if (!pathStr) return 0;
    const char* path = env->GetStringUTFChars(pathStr, nullptr);
    BLURAY* bd = bd_open(path, nullptr);
    env->ReleaseStringUTFChars(pathStr, path);
    if (!bd) return 0;
    auto* session = new BluRaySession();
    session->bd = bd;
    return reinterpret_cast<jlong>(session);
}

JNIEXPORT jint JNICALL
Java_com_example_nativebridge_BluRayNativeBridge_nativeGetTitleCount(JNIEnv*, jobject, jlong handle) {
    auto* session = reinterpret_cast<BluRaySession*>(handle);
    if (!session || !session->bd) return 0;
    return static_cast<jint>(bd_get_titles(session->bd, TITLES_RELEVANT, 0));
}

JNIEXPORT jint JNICALL
Java_com_example_nativebridge_BluRayNativeBridge_nativeSelectTitle(JNIEnv*, jobject, jlong handle, jint idx) {
    auto* session = reinterpret_cast<BluRaySession*>(handle);
    if (!session || !session->bd) return -1;
    return bd_select_title(session->bd, static_cast<uint32_t>(idx)) ? 0 : -1;
}

JNIEXPORT void JNICALL
Java_com_example_nativebridge_BluRayNativeBridge_nativeClose(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<BluRaySession*>(handle);
}

} // extern "C"
#endif // HAVE_LIBBLURAY
