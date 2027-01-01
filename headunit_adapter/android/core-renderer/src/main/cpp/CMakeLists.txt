cmake_minimum_required(VERSION 3.18.1)
project(cluster_yuv)

add_library(cluster_yuv SHARED native_yuv_encoder.cpp priority_jpeg.cpp wallpaper_yuv.cpp)

find_library(jnigraphics-lib jnigraphics)
find_library(log-lib log)

target_link_libraries(cluster_yuv ${jnigraphics-lib} ${log-lib})

if(CLUSTER_JPEG MATCHES "^(restart|rgba|yuv)$")
    target_sources(cluster_yuv PRIVATE turbo_encoder.cpp)
    if(CLUSTER_JPEG STREQUAL "restart")
        target_sources(cluster_yuv PRIVATE restart_encoder.cpp restart_jni.cpp)
        target_compile_definitions(cluster_yuv PRIVATE CLUSTER_RESTART=1)
    endif()
    target_include_directories(cluster_yuv PRIVATE "${CLUSTER_TURBO_DIR}")
    target_link_libraries(cluster_yuv "${CLUSTER_TURBO_DIR}/${ANDROID_ABI}/libturbojpeg.a")
    target_compile_definitions(cluster_yuv PRIVATE CLUSTER_TURBO=1)
    if(CLUSTER_JPEG STREQUAL "rgba")
        target_compile_definitions(cluster_yuv PRIVATE CLUSTER_RGBA=1)
    endif()
endif()
