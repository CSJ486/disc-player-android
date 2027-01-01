#include <jni.h>

#ifdef HAVE_FFMPEG
extern "C" {
#include <libavcodec/avcodec.h>
}

extern "C" {

/**
 * Probes FFmpeg's libavcodec DST decoder (AV_CODEC_ID_DST) for compressed SACD streams.
 */
JNIEXPORT jboolean JNICALL
Java_com_example_nativebridge_SacdNativeBridge_nativeIsDstSupported(JNIEnv*, jobject) {
    return avcodec_find_decoder(AV_CODEC_ID_DST) != nullptr ? JNI_TRUE : JNI_FALSE;
}

} // extern "C"
#endif
