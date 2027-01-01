#include <jni.h>
#include <cstdint>

#ifdef HAVE_LIBUDFREAD
extern "C" {
#include <udfread.h>
}

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_example_nativebridge_UdfNativeBridge_nativeOpen(JNIEnv* env, jobject, jstring pathStr) {
    if (!pathStr) return 0;
    const char* path = env->GetStringUTFChars(pathStr, nullptr);
    udfread* udf = udfread_init();
    int ret = udf ? udfread_open(udf, path) : -1;
    env->ReleaseStringUTFChars(pathStr, path);
    if (ret < 0) {
        if (udf) udfread_close(udf);
        return 0;
    }
    return reinterpret_cast<jlong>(udf);
}

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_UdfNativeBridge_nativeGetVolumeId(JNIEnv* env, jobject, jlong handle) {
    auto* udf = reinterpret_cast<udfread*>(handle);
    if (!udf) return nullptr;
    const char* volId = udfread_get_volume_id(udf);
    return volId ? env->NewStringUTF(volId) : nullptr;
}

JNIEXPORT void JNICALL
Java_com_example_nativebridge_UdfNativeBridge_nativeClose(JNIEnv*, jobject, jlong handle) {
    auto* udf = reinterpret_cast<udfread*>(handle);
    if (udf) udfread_close(udf);
}

} // extern "C"
#endif // HAVE_LIBUDFREAD
