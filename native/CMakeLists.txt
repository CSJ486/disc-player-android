cmake_minimum_required(VERSION 3.22.1)
project(discplayer_native LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

set(NATIVE_PREFIX "${CMAKE_CURRENT_SOURCE_DIR}/build/${ANDROID_ABI}")
set(BRIDGE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../native-bridge")

find_library(LOG_LIB log REQUIRED)
find_library(ANDROID_LIB android REQUIRED)

# Optional feature flags enabled automatically when upstream headers & libraries are present
function(import_prebuilt_lib TARGET_NAME LIB_PATH INCLUDE_DIR)
    if(EXISTS "${LIB_PATH}" AND EXISTS "${INCLUDE_DIR}")
        add_library(${TARGET_NAME} SHARED IMPORTED GLOBAL)
        set_target_properties(${TARGET_NAME} PROPERTIES
            IMPORTED_LOCATION "${LIB_PATH}"
            INTERFACE_INCLUDE_DIRECTORIES "${INCLUDE_DIR}"
        )
        set(${TARGET_NAME}_FOUND TRUE PARENT_SCOPE)
    else()
        set(${TARGET_NAME}_FOUND FALSE PARENT_SCOPE)
    endif()
endfunction()

# FFmpeg 9.1 "Gauss" components
import_prebuilt_lib(avcodec     "${NATIVE_PREFIX}/lib/libavcodec.so"     "${NATIVE_PREFIX}/include")
import_prebuilt_lib(avformat    "${NATIVE_PREFIX}/lib/libavformat.so"    "${NATIVE_PREFIX}/include")
import_prebuilt_lib(avutil      "${NATIVE_PREFIX}/lib/libavutil.so"      "${NATIVE_PREFIX}/include")
import_prebuilt_lib(avfilter    "${NATIVE_PREFIX}/lib/libavfilter.so"    "${NATIVE_PREFIX}/include")
import_prebuilt_lib(swscale     "${NATIVE_PREFIX}/lib/libswscale.so"     "${NATIVE_PREFIX}/include")
import_prebuilt_lib(swresample  "${NATIVE_PREFIX}/lib/libswresample.so"  "${NATIVE_PREFIX}/include")

# Disc navigation & filesystem libraries
import_prebuilt_lib(dvdread     "${NATIVE_PREFIX}/lib/libdvdread.so"     "${NATIVE_PREFIX}/include")
import_prebuilt_lib(dvdnav      "${NATIVE_PREFIX}/lib/libdvdnav.so"      "${NATIVE_PREFIX}/include")
import_prebuilt_lib(bluray      "${NATIVE_PREFIX}/lib/libbluray.so"      "${NATIVE_PREFIX}/include")
import_prebuilt_lib(cdio        "${NATIVE_PREFIX}/lib/libcdio.so"        "${NATIVE_PREFIX}/include")
import_prebuilt_lib(iso9660     "${NATIVE_PREFIX}/lib/libiso9660.so"     "${NATIVE_PREFIX}/include")
import_prebuilt_lib(udfread     "${NATIVE_PREFIX}/lib/libudfread.so"     "${NATIVE_PREFIX}/include")
import_prebuilt_lib(ass         "${NATIVE_PREFIX}/lib/libass.so"         "${NATIVE_PREFIX}/include")

add_library(discplayer_native SHARED
    "${BRIDGE_DIR}/FFmpegBridge.cpp"
    "${BRIDGE_DIR}/DVDBridge.cpp"
    "${BRIDGE_DIR}/BluRayBridge.cpp"
    "${BRIDGE_DIR}/CDIOBridge.cpp"
    "${BRIDGE_DIR}/UDFBridge.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/dvdaudio/DVDANativeBridge.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/sacd/SACDNativeBridge.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/sacd/DSDNativeDecoder.cpp"
    "${CMAKE_CURRENT_SOURCE_DIR}/sacd/DSTNativeDecoder.cpp"
)

target_include_directories(discplayer_native PRIVATE
    "${BRIDGE_DIR}"
    "${NATIVE_PREFIX}/include"
)

target_link_libraries(discplayer_native PRIVATE
    ${LOG_LIB}
    ${ANDROID_LIB}
)

if(avcodec_FOUND AND avformat_FOUND AND avutil_FOUND AND swscale_FOUND AND swresample_FOUND)
    message(STATUS "Enabling FFmpeg 9.1 native bridge for ABI ${ANDROID_ABI}")
    target_compile_definitions(discplayer_native PRIVATE HAVE_FFMPEG=1)
    target_link_libraries(discplayer_native PRIVATE avformat avcodec avfilter swscale swresample avutil)
else()
    message(FATAL_ERROR "FFmpeg libraries missing under ${NATIVE_PREFIX}/lib. Run native/scripts/build_native_deps.sh before enabling -PenableNativeBuild=true.")
endif()

if(dvdread_FOUND AND dvdnav_FOUND)
    message(STATUS "Enabling libdvdread + libdvdnav bridge for ABI ${ANDROID_ABI}")
    target_compile_definitions(discplayer_native PRIVATE HAVE_LIBDVD=1)
    target_link_libraries(discplayer_native PRIVATE dvdnav dvdread)
endif()

if(bluray_FOUND)
    message(STATUS "Enabling libbluray bridge for ABI ${ANDROID_ABI}")
    target_compile_definitions(discplayer_native PRIVATE HAVE_LIBBLURAY=1)
    target_link_libraries(discplayer_native PRIVATE bluray)
endif()

if(cdio_FOUND AND iso9660_FOUND)
    message(STATUS "Enabling libcdio + libiso9660 bridge for ABI ${ANDROID_ABI}")
    target_compile_definitions(discplayer_native PRIVATE HAVE_LIBCDIO=1)
    target_link_libraries(discplayer_native PRIVATE iso9660 cdio)
endif()

if(udfread_FOUND)
    message(STATUS "Enabling libudfread bridge for ABI ${ANDROID_ABI}")
    target_compile_definitions(discplayer_native PRIVATE HAVE_LIBUDFREAD=1)
    target_link_libraries(discplayer_native PRIVATE udfread)
endif()

if(ass_FOUND)
    message(STATUS "Enabling libass subtitle bridge for ABI ${ANDROID_ABI}")
    target_compile_definitions(discplayer_native PRIVATE HAVE_LIBASS=1)
    target_link_libraries(discplayer_native PRIVATE ass)
endif()
