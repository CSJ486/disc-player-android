#include <jni.h>

#ifdef HAVE_FFMPEG
extern "C" {
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
}

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_example_nativebridge_SacdNativeBridge_nativeHasDsdDecoders(JNIEnv*, jobject) {
    const AVCodec* dsdLsbf = avcodec_find_decoder(AV_CODEC_ID_DSD_LSBF);
    const AVCodec* dsdMsbf = avcodec_find_decoder(AV_CODEC_ID_DSD_MSBF);
    const AVCodec* dst = avcodec_find_decoder(AV_CODEC_ID_DST);
    return (dsdLsbf != nullptr || dsdMsbf != nullptr || dst != nullptr) ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_example_nativebridge_SacdNativeBridge_nativeHasSacdDemuxer(JNIEnv*, jobject) {
    return av_find_input_format("sacd") != nullptr ? JNI_TRUE : JNI_FALSE;
}

} // extern "C"
#endif
