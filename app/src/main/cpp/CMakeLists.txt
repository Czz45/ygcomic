cmake_minimum_required(VERSION 3.22.1)
project(mihon_superresolution LANGUAGES C CXX)

set(CMAKE_C_STANDARD 11)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_CXX_STANDARD 17)

# ncnn 超分静态库只随 arm64 提供；x86_64 模拟器构建跳过超分模块（短剧解密已改为 Kotlin 流式代理）。
if(ANDROID_ABI STREQUAL "arm64-v8a")
add_library(realesrgan-ncnn-vulkan SHARED
    realesrgan_jni.cpp
    realesrgan_wrapper.cpp
    manga_bw_postprocessor.cpp
)

# Align this Android shared library for both 4 KiB and 16 KiB page sizes.
target_link_options(realesrgan-ncnn-vulkan PRIVATE
    "-Wl,-z,max-page-size=16384"
    "-Wl,-z,common-page-size=16384"
)

target_include_directories(realesrgan-ncnn-vulkan PRIVATE
    ${CMAKE_SOURCE_DIR}/ncnn/include
)

find_library(ANDROID_LOG log)
find_library(ANDROID_JNIGRAPHICS jnigraphics)

set(NCNN_BASE_DIR ${CMAKE_SOURCE_DIR}/ncnn)
set(NCNN_LIB_DIR ${NCNN_BASE_DIR}/${ANDROID_ABI}/lib)

target_link_libraries(realesrgan-ncnn-vulkan
    ${NCNN_LIB_DIR}/libncnn.a
    ${NCNN_LIB_DIR}/libglslang.a
    ${NCNN_LIB_DIR}/libOSDependent.a
    ${NCNN_LIB_DIR}/libSPIRV.a
    ${NCNN_LIB_DIR}/libGenericCodeGen.a
    ${NCNN_LIB_DIR}/libMachineIndependent.a
    ${NCNN_LIB_DIR}/libglslang-default-resource-limits.a
    android
    log
    jnigraphics
    vulkan
    -static-openmp
)
endif()
