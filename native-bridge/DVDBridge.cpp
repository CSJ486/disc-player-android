#include <jni.h>
#include <android/log.h>
#include <cstdint>
#include <string>

#define LOG_TAG "DVDBridge"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#ifdef HAVE_LIBDVD
extern "C" {
#include <dvdnav/dvdnav.h>
#include <dvdread/dvd_reader.h>
#include <dvdread/ifo_read.h>
}

struct DvdNavSession {
    dvdnav_t* nav = nullptr;
    ~DvdNavSession() {
        if (nav) {
            dvdnav_close(nav);
            nav = nullptr;
        }
    }
};

extern "C" {

JNIEXPORT jlong JNICALL
Java_com_example_nativebridge_DvdNativeBridge_nativeOpen(JNIEnv* env, jobject, jstring pathStr) {
    if (!pathStr) return 0;
    const char* path = env->GetStringUTFChars(pathStr, nullptr);
    auto* session = new DvdNavSession();
    if (dvdnav_open(&session->nav, path) != DVDNAV_STATUS_OK || !session->nav) {
        LOGE("dvdnav_open failed for %s", path);
        env->ReleaseStringUTFChars(pathStr, path);
        delete session;
        return 0;
    }
    env->ReleaseStringUTFChars(pathStr, path);
    dvdnav_set_readahead_flag(session->nav, 1);
    dvdnav_set_PGC_positioning_flag(session->nav, 1);
    return reinterpret_cast<jlong>(session);
}

JNIEXPORT jint JNICALL
Java_com_example_nativebridge_DvdNativeBridge_nativeGetTitleCount(JNIEnv*, jobject, jlong handle) {
    auto* session = reinterpret_cast<DvdNavSession*>(handle);
    if (!session || !session->nav) return 0;
    int32_t titles = 0;
    dvdnav_get_number_of_titles(session->nav, &titles);
    return titles;
}

JNIEXPORT jint JNICALL
Java_com_example_nativebridge_DvdNativeBridge_nativePlayTitle(JNIEnv*, jobject, jlong handle, jint title) {
    auto* session = reinterpret_cast<DvdNavSession*>(handle);
    if (!session || !session->nav) return -1;
    return dvdnav_title_play(session->nav, title) == DVDNAV_STATUS_OK ? 0 : -1;
}

JNIEXPORT jint JNICALL
Java_com_example_nativebridge_DvdNativeBridge_nativeButtonActivate(JNIEnv*, jobject, jlong handle) {
    auto* session = reinterpret_cast<DvdNavSession*>(handle);
    if (!session || !session->nav) return -1;
    pci_t* pci = dvdnav_get_current_nav_pci(session->nav);
    return (pci && dvdnav_button_activate(session->nav, pci) == DVDNAV_STATUS_OK) ? 0 : -1;
}

JNIEXPORT jint JNICALL
Java_com_example_nativebridge_DvdNativeBridge_nativeMenuCall(JNIEnv*, jobject, jlong handle, jint menuId) {
    auto* session = reinterpret_cast<DvdNavSession*>(handle);
    if (!session || !session->nav) return -1;
    return dvdnav_menu_call(session->nav, static_cast<DVDMenuID_t>(menuId)) == DVDNAV_STATUS_OK ? 0 : -1;
}

JNIEXPORT void JNICALL
Java_com_example_nativebridge_DvdNativeBridge_nativeClose(JNIEnv*, jobject, jlong handle) {
    delete reinterpret_cast<DvdNavSession*>(handle);
}

} // extern "C"
#endif // HAVE_LIBDVD
