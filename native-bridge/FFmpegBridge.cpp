#include <jni.h>
#include <android/log.h>
#include <android/native_window_jni.h>
#include <atomic>
#include <cstdint>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <unistd.h>
#include <vector>

#define LOG_TAG "FFmpegBridge"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#ifdef HAVE_FFMPEG
extern "C" {
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/avutil.h>
#include <libavutil/imgutils.h>
#include <libswresample/swresample.h>
#include <libswscale/swscale.h>
}

struct FdIoContext {
    int fd;
    explicit FdIoContext(int rawFd) : fd(rawFd) {}
    ~FdIoContext() {
        if (fd >= 0) {
            close(fd);
            fd = -1;
        }
    }
};

static int readFdPacket(void* opaque, uint8_t* buf, int bufSize) {
    auto* ctx = static_cast<FdIoContext*>(opaque);
    if (!ctx || ctx->fd < 0) return AVERROR_EOF;
    ssize_t n = read(ctx->fd, buf, static_cast<size_t>(bufSize));
    if (n <= 0) return AVERROR_EOF;
    return static_cast<int>(n);
}

static int64_t seekFdPacket(void* opaque, int64_t offset, int whence) {
    auto* ctx = static_cast<FdIoContext*>(opaque);
    if (!ctx || ctx->fd < 0) return -1;
    if (whence == AVSEEK_SIZE) {
        return lseek64(ctx->fd, 0, SEEK_END);
    }
    return lseek64(ctx->fd, offset, whence);
}

struct FFmpegSession {
    std::mutex mutex;
    std::atomic<bool> stopRequested{false};
    std::atomic<bool> paused{false};
    std::atomic<double> speed{1.0};

    std::unique_ptr<FdIoContext> ioOwner;
    AVIOContext* avioCtx = nullptr;
    AVFormatContext* formatCtx = nullptr;
    AVCodecContext* videoCodecCtx = nullptr;
    AVCodecContext* audioCodecCtx = nullptr;
    SwsContext* swsCtx = nullptr;
    SwrContext* swrCtx = nullptr;
    ANativeWindow* window = nullptr;

    int videoStreamIndex = -1;
    int audioStreamIndex = -1;
    std::thread workerThread;

    ~FFmpegSession() {
        stopRequested.store(true);
        if (workerThread.joinable()) {
            workerThread.join();
        }
        if (swsCtx) sws_freeContext(swsCtx);
        if (swrCtx) swr_free(&swrCtx);
        if (videoCodecCtx) avcodec_free_context(&videoCodecCtx);
        if (audioCodecCtx) avcodec_free_context(&audioCodecCtx);
        if (formatCtx) avformat_close_input(&formatCtx);
        if (avioCtx) {
            av_freep(&avioCtx->buffer);
            avio_context_free(&avioCtx);
        }
        if (window) ANativeWindow_release(window);
    }

    int openFromFd(int dupFd) {
        ioOwner = std::make_unique<FdIoContext>(dupFd);
        constexpr int kIoBufSize = 64 * 1024;
        auto* ioBuffer = static_cast<uint8_t*>(av_malloc(kIoBufSize));
        if (!ioBuffer) return AVERROR(ENOMEM);

        avioCtx = avio_alloc_context(
            ioBuffer,
            kIoBufSize,
            0,
            ioOwner.get(),
            readFdPacket,
            nullptr,
            seekFdPacket
        );
        if (!avioCtx) {
            av_free(ioBuffer);
            return AVERROR(ENOMEM);
        }

        formatCtx = avformat_alloc_context();
        if (!formatCtx) return AVERROR(ENOMEM);
        formatCtx->pb = avioCtx;
        formatCtx->flags |= AVFMT_FLAG_CUSTOM_IO;

        int ret = avformat_open_input(&formatCtx, nullptr, nullptr, nullptr);
        if (ret < 0) {
            LOGE("avformat_open_input failed: %d", ret);
            return ret;
        }
        ret = avformat_find_stream_info(formatCtx, nullptr);
        if (ret < 0) {
            LOGE("avformat_find_stream_info failed: %d", ret);
            return ret;
        }

        videoStreamIndex = av_find_best_stream(formatCtx, AVMEDIA_TYPE_VIDEO, -1, -1, nullptr, 0);
        audioStreamIndex = av_find_best_stream(formatCtx, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);

        if (videoStreamIndex >= 0) {
            auto* par = formatCtx->streams[videoStreamIndex]->codecpar;
            const AVCodec* decoder = avcodec_find_decoder(par->codec_id);
            if (decoder) {
                videoCodecCtx = avcodec_alloc_context3(decoder);
                avcodec_parameters_to_context(videoCodecCtx, par);
                avcodec_open2(videoCodecCtx, decoder, nullptr);
            }
        }
        if (audioStreamIndex >= 0) {
            auto* par = formatCtx->streams[audioStreamIndex]->codecpar;
            const AVCodec* decoder = avcodec_find_decoder(par->codec_id);
            if (decoder) {
                audioCodecCtx = avcodec_alloc_context3(decoder);
                avcodec_parameters_to_context(audioCodecCtx, par);
                avcodec_open2(audioCodecCtx, decoder, nullptr);
            }
        }
        return 0;
    }

    int seekToMs(int64_t positionMs) {
        std::lock_guard<std::mutex> lock(mutex);
        if (!formatCtx) return -1;
        int64_t targetTs = (positionMs * AV_TIME_BASE) / 1000;
        int ret = av_seek_frame(formatCtx, -1, targetTs, AVSEEK_FLAG_BACKWARD);
        if (ret >= 0) {
            if (videoCodecCtx) avcodec_flush_buffers(videoCodecCtx);
            if (audioCodecCtx) avcodec_flush_buffers(audioCodecCtx);
        }
        return ret;
    }

    int64_t durationMs() const {
        if (!formatCtx || formatCtx->duration == AV_NOPTS_VALUE) return 0;
        return (formatCtx->duration * 1000) / AV_TIME_BASE;
    }
};

extern "C" {

JNIEXPORT jstring JNICALL
Java_com_example_nativebridge_FFmpegNativeBridge_nativeGetVersion(JNIEnv* env, jobject) {
    return env->NewStringUTF(av_version_info());
}

JNIEXPORT jlong JNICALL
Java_com_example_nativebridge_FFmpegNativeBridge_nativeOpenFd(JNIEnv*, jobject, jint fd) {
    int dupFd = dup(fd);
    if (dupFd < 0) return 0;
    auto session = std::make_unique<FFmpegSession>();
    if (session->openFromFd(dupFd) < 0) {
        return 0;
    }
    return reinterpret_cast<jlong>(session.release());
}

JNIEXPORT void JNICALL
Java_com_example_nativebridge_FFmpegNativeBridge_nativeSetSurface(JNIEnv* env, jobject, jlong handle, jobject surface) {
    auto* session = reinterpret_cast<FFmpegSession*>(handle);
    if (!session) return;
    std::lock_guard<std::mutex> lock(session->mutex);
    if (session->window) {
        ANativeWindow_release(session->window);
        session->window = nullptr;
    }
    if (surface) {
        session->window = ANativeWindow_fromSurface(env, surface);
    }
}

JNIEXPORT jint JNICALL
Java_com_example_nativebridge_FFmpegNativeBridge_nativeSeekMs(JNIEnv*, jobject, jlong handle, jlong posMs) {
    auto* session = reinterpret_cast<FFmpegSession*>(handle);
    return session ? session->seekToMs(posMs) : -1;
}

JNIEXPORT jlong JNICALL
Java_com_example_nativebridge_FFmpegNativeBridge_nativeGetDurationMs(JNIEnv*, jobject, jlong handle) {
    auto* session = reinterpret_cast<FFmpegSession*>(handle);
    return session ? session->durationMs() : 0;
}

JNIEXPORT void JNICALL
Java_com_example_nativebridge_FFmpegNativeBridge_nativeSetPaused(JNIEnv*, jobject, jlong handle, jboolean paused) {
    auto* session = reinterpret_cast<FFmpegSession*>(handle);
    if (session) session->paused.store(paused == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_example_nativebridge_FFmpegNativeBridge_nativeSetSpeed(JNIEnv*, jobject, jlong handle, jfloat speed) {
    auto* session = reinterpret_cast<FFmpegSession*>(handle);
    if (session) session->speed.store(static_cast<double>(speed));
}

JNIEXPORT void JNICALL
Java_com_example_nativebridge_FFmpegNativeBridge_nativeRelease(JNIEnv*, jobject, jlong handle) {
    auto* session = reinterpret_cast<FFmpegSession*>(handle);
    delete session;
}

} // extern "C"
#endif // HAVE_FFMPEG
