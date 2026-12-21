cmake_minimum_required(VERSION 3.22.1)
project(fontpdf CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Rust core static library, built by CI (cargo) per ABI before Gradle runs:
#   app/src/main/cpp/rust-libs/<abi>/libfontpdf_core.a
add_library(fontpdf_core STATIC IMPORTED)
set_target_properties(fontpdf_core PROPERTIES
    IMPORTED_LOCATION ${CMAKE_CURRENT_SOURCE_DIR}/rust-libs/${ANDROID_ABI}/libfontpdf_core.a)

add_library(fontpdf SHARED
    jni_bridge.cpp
    color_sample.cpp)

target_include_directories(fontpdf PRIVATE ${CMAKE_CURRENT_SOURCE_DIR})

find_library(log-lib log)

target_link_libraries(fontpdf
    fontpdf_core
    ${log-lib}
    android
    dl
    m)
