cmake_minimum_required(VERSION 3.22.1)
project(tinyasr_jni C)

set(TINYASR_ROOT "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/tinyasr")
set(TINYASR_LIB "${CMAKE_CURRENT_SOURCE_DIR}/prebuilt/${ANDROID_ABI}/libtinyasr.a")

add_library(tinyasr_static STATIC IMPORTED)
set_target_properties(tinyasr_static PROPERTIES
    IMPORTED_LOCATION "${TINYASR_LIB}"
)

add_library(tinyasr_jni SHARED
    tinyasr_jni.c
)

target_include_directories(tinyasr_jni PRIVATE
    "${TINYASR_ROOT}/include"
)

find_library(log-lib log)

target_link_options(tinyasr_jni PRIVATE
    -Wl,--gc-sections
    -Wl,-z,max-page-size=16384
)

target_link_libraries(tinyasr_jni
    tinyasr_static
    ${log-lib}
    m
    dl
)
