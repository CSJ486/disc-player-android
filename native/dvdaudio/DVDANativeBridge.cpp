#include <jni.h>
#include <cstdint>

#ifdef HAVE_FFMPEG
extern "C" {
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
}

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_example_nativebridge_DvdaNativeBridge_nativeHasMlpDecoder(JNIEnv*, jobject) {
    return avcodec_find_decoder(AV_CODEC_ID_MLP) != nullptr ? JNI_TRUE : JNI_FALSE;
}

} // extern "C"
#endif
