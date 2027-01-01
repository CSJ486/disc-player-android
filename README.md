# Disc Player for Android

An offline-first native Android optical disc image, disc folder, and multimedia player built with **Kotlin**, **Jetpack Compose**, **Material Design 3**, **AndroidX Media3 1.11.1**, **Room**, **DataStore**, **Storage Access Framework (SAF)**, and a modular **CMake + JNI C++17** native bridge layer for **FFmpeg 9.1 "Gauss"** and optical disc libraries.

- **Application ID:** `com.csj486.discplayer`
- **Shared Playback Architecture:** `PlaybackEngine` interface implemented by `DiscPlayerEngine` (Media3) and `FFmpegPlayer` (native JNI), coordinated by `PlaybackController` so two playback pipelines never run simultaneously.

## Dependency & Build Status Report

| Component | Verified Version | License | Upstream Source | Build Status | Purpose |
| --- | --- | --- | --- | --- | --- |
| AndroidX Media3 | `1.11.1` | Apache-2.0 | https://github.com/androidx/media | **Compiled & Active** | Primary playback engine (ExoPlayer, UI, Session, Common) |
| FFmpeg (Gauss) | `9.1` | LGPL-2.1+ (GPL/nonfree off) | https://ffmpeg.org/releases/ | **JNI/CMake Ready (NDK required)** | `libavcodec`, `libavformat`, `libavutil`, `libavfilter`, `libswscale`, `libswresample`, custom SAF `AVIOContext` |
| libdvdread | `7.1.1` | GPL-2.0+ | https://code.videolan.org/videolan/libdvdread | **JNI/CMake Ready (NDK required)** | DVD IFO/VOB filesystem reader (Kotlin IFO parser active fallback) |
| libdvdnav | `7.0.0` | GPL-2.0+ | https://code.videolan.org/videolan/libdvdnav | **JNI/CMake Ready (NDK required)** | Interactive DVD menu VM & navigation (no fake menus) |
| libbluray | `1.5.0` | LGPL-2.1+ | https://code.videolan.org/videolan/libbluray | **JNI/CMake Ready (NDK required)** | Blu-ray BDMV/MPLS/CLPI reader (Kotlin MPLS parser active fallback; no BD-J/AACS) |
| GNU libcdio / libiso9660 | `2.4.0` | GPL-3.0+ | https://github.com/libcdio/libcdio-C | **JNI/CMake Ready (NDK required)** | CD-ROM BIN/CUE & ISO-9660/Joliet reading (Kotlin ISO/CUE parser active fallback) |
| libudfread | `1.3.0` | LGPL-2.1+ | https://code.videolan.org/videolan/libudfread | **JNI/CMake Ready (NDK required)** | Seekable UDF filesystem reader |
| libass | `0.17.5` | ISC | https://github.com/libass/libass | **Optional CMake hook** | ASS/SSA subtitle rendering (requires FreeType/HarfBuzz/FriBidi) |

See `native/dependencies.json` for pinned metadata and `.github/workflows/build.yml` for automated per-ABI NDK compilation.

## Enabling Native NDK Builds

This project disables `externalNativeBuild` unless `-PenableNativeBuild=true` (or `ENABLE_NATIVE_BUILD=true`) is passed so environments without Android NDK/CMake/Ninja can still compile and test the Kotlin/Media3 APK cleanly.

On a Linux workstation or CI runner with NDK, CMake, and Ninja:

```bash
export ANDROID_NDK_HOME=$ANDROID_SDK_ROOT/ndk/27.2.12479018
chmod +x native/scripts/build_native_deps.sh
./native/scripts/build_native_deps.sh arm64-v8a
./gradlew :app:assembleDebug -PenableNativeBuild=true
```

No placeholder `.so` files or fake JNI stubs are packaged. When native libraries are absent, `NativeLibraryRegistry` and `FFmpegPlayer` accurately report `NOT BUNDLED`.

## DVD-Audio & Super Audio CD (SACD)

| Format | Implemented | Native / Honest Limitations |
| --- | --- | --- |
| DVD-Audio (`AUDIO_TS`, `.AOB`, `.MLP`, hybrid DVD-A/V) | Real `AMGI`/`SAMG`/`ATSI` binary IFO parsers, hybrid detection, group/track filtering, MPEG-2 PS `private_stream_1` LPCM demuxer & BE-to-LE WAV wrapper up to 192 kHz. | **MLP/PPCM** decoding requires FFmpeg's `AV_CODEC_ID_MLP` via `-PenableNativeBuild=true`. **CPPM** DRM is not circumvented. |
| Super Audio CD (`SACD ISO`, `.DSF`, `.DFF`) | `SACDMTOC` auto-detection (2048-byte & 2064-byte sectors), `TWOCHTOC`/`MULCHTOC` Area TOC & `SACDTRL1` parsers, `.DSF`/`.DFF` header parsers, real 64-tap windowed-sinc FIR DSD-to-PCM decimator (`DSD64/128/256` -> PCM), Android `AudioManager` output capability telemetry. | **DST**-compressed streams require FFmpeg's `AV_CODEC_ID_DST` via `-PenableNativeBuild=true`. **Scarlet Book** encryption is not circumvented. True bit-perfect **DoP** is unverified on stock Android `AudioTrack`. |
