cmake_minimum_required(VERSION 3.5.0)
project(carlive_capture)

set(NATIVERENDER_ROOT_PATH ${CMAKE_CURRENT_SOURCE_DIR})

if(DEFINED PACKAGE_FIND_FILE)
    include(${PACKAGE_FIND_FILE})
endif()

include_directories(${NATIVERENDER_ROOT_PATH})

add_library(carlive_capture SHARED
    screen_capture_napi.cpp
)

target_link_libraries(carlive_capture PUBLIC
    libace_napi.z.so
    libhilog_ndk.z.so
    libnative_avscreen_capture.so
    libnative_media_core.so
    libnative_buffer.so
    libpixelmap.so
    libimage_packer.so
)
