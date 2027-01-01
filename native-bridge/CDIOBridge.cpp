#include <jni.h>
#include <cstdint>

#ifdef HAVE_LIBCDIO
extern "C" {
#include <cdio/cdio.h>
#include <cdio/iso9660.h>
}

extern "C" {

JNIEXPORT jint JNICALL
Java_com_example_nativebridge_CdioNativeBridge_nativeGetTrackCount(JNIEnv* env, jobject, jstring pathStr) {
    if (!pathStr) return 0;
    const char* path = env->GetStringUTFChars(pathStr, nullptr);
    CdIo_t* cdio = cdio_open(path, DRIVER_UNKNOWN);
    env->ReleaseStringUTFChars(pathStr, path);
    if (!cdio) return 0;
    track_t tracks = cdio_get_num_tracks(cdio);
    cdio_destroy(cdio);
    return static_cast<jint>(tracks);
}

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_CdioNativeBridge_nativeReadIsoVolumeId(JNIEnv* env, jobject, jstring pathStr) {
    if (!pathStr) return nullptr;
    const char* path = env->GetStringUTFChars(pathStr, nullptr);
    iso9660_t* iso = iso9660_open(path);
    env->ReleaseStringUTFChars(pathStr, path);
    if (!iso) return nullptr;
    char volId[ISO_MAX_VOLUME_ID + 1] = {0};
    bool ok = iso9660_ifs_get_volume_id(iso, volId);
    iso9660_close(iso);
    return ok ? env->NewStringUTF(volId) : nullptr;
}

} // extern "C"
#endif // HAVE_LIBCDIO
