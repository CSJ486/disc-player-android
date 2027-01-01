#include <jni.h>
#include <cmath>
#include <cstdint>

extern "C" {

/**
 * Native 1-bit DSD to signed 16-bit PCM decimation hook (64:1 boxcar/weighted averaging).
 * Compiled directly into libdiscplayer_native.so when NDK builds are enabled.
 */
JNIEXPORT jint JNICALL
Java_com_example_nativebridge_SacdNativeBridge_nativeDsd64ToPcm16(
    JNIEnv* env,
    jobject,
    jbyteArray dsdBytes,
    jint channels,
    jboolean lsbFirst,
    jshortArray pcmOut
) {
    if (!dsdBytes || !pcmOut || channels <= 0) return -1;
    const jsize dsdLen = env->GetArrayLength(dsdBytes);
    const jsize outLen = env->GetArrayLength(pcmOut);
    const int bytesPerFrame = channels * 8;
    const int frames = dsdLen / bytesPerFrame;
    if (frames * channels > outLen) return -2;

    jbyte* in = env->GetByteArrayElements(dsdBytes, nullptr);
    jshort* out = env->GetShortArrayElements(pcmOut, nullptr);
    for (int f = 0; f < frames; ++f) {
        for (int ch = 0; ch < channels; ++ch) {
            int acc = 0;
            const int base = (f * channels + ch) * 8;
            for (int b = 0; b < 8; ++b) {
                uint8_t byteVal = static_cast<uint8_t>(in[base + b]);
                for (int bit = 0; bit < 8; ++bit) {
                    int shift = lsbFirst ? bit : (7 - bit);
                    acc += ((byteVal >> shift) & 1) ? 1 : -1;
                }
            }
            int sample = (acc * 23170) / 64; // ~ -3 dB headroom
            out[f * channels + ch] = static_cast<jshort>(sample);
        }
    }
    env->ReleaseByteArrayElements(dsdBytes, in, JNI_ABORT);
    env->ReleaseShortArrayElements(pcmOut, out, 0);
    return frames;
}

} // extern "C"
