# Polyorama visualizer (:musicviz): projectM 4 (vendored, LGPL-2.1, android/third_party/projectm)
# and its playlist library, statically linked into libpolyviz.so with a thin JNI (pmv_jni.cpp).
# LGPL note: projectM stays replaceable because its exact sources and this build script ship in
# the repo; anyone can rebuild libpolyviz.so against a modified projectM.
cmake_minimum_required(VERSION 3.22)
project(polyviz C CXX)

set(TP ${CMAKE_CURRENT_LIST_DIR}/../../../../third_party)

set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(ENABLE_PLAYLIST ON CACHE BOOL "" FORCE)
set(ENABLE_SYSTEM_PROJECTM_EVAL OFF CACHE BOOL "" FORCE)
set(ENABLE_SYSTEM_GLM OFF CACHE BOOL "" FORCE)
set(ENABLE_INSTALL OFF CACHE BOOL "" FORCE)
set(ENABLE_SDL_UI OFF CACHE BOOL "" FORCE)
set(ENABLE_DEBUG_POSTFIX OFF CACHE BOOL "" FORCE)
set(BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(BUILD_DOCS OFF CACHE BOOL "" FORCE)
# projectM's version.h takes CMAKE_PROJECT_VERSION_* from the TOP-level project (ours, which has
# no version), so pin them to the vendored release (vendor_audio_libs.sh, PROJECTM_PIN = v4.1.8).
# Its VCS string is `git rev-parse HEAD` of our repo, not projectM's: ignore it.
set(CMAKE_PROJECT_VERSION_MAJOR 4)
set(CMAKE_PROJECT_VERSION_MINOR 1)
set(CMAKE_PROJECT_VERSION_PATCH 8)
# projectM's own sources are always optimised: per-pixel equations and the expression evaluator
# at -O0 cost several times the CPU on the projector's Cortex-A53.
set(CMAKE_BUILD_TYPE_SAVED ${CMAKE_BUILD_TYPE})
set(CMAKE_BUILD_TYPE Release)
add_subdirectory(${TP}/projectm ${CMAKE_CURRENT_BINARY_DIR}/projectm EXCLUDE_FROM_ALL)
set(CMAKE_BUILD_TYPE ${CMAKE_BUILD_TYPE_SAVED})

add_library(polyviz SHARED pmv_jni.cpp)
target_compile_features(polyviz PRIVATE cxx_std_17)
target_compile_options(polyviz PRIVATE -Wall -O2)
target_link_libraries(polyviz libprojectM::playlist libprojectM::projectM GLESv3 EGL log android)
# 16 KB pages (Android 15+ phones): the same flags as :synth's polysynth.
target_link_options(polyviz PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384")

# Headless benchmark (EGL pbuffer): built by src/test/native/bench.sh, not by Gradle.
option(PMV_BENCH "Build the pmv_bench executable" OFF)
if(PMV_BENCH)
    add_executable(pmv_bench ${CMAKE_CURRENT_LIST_DIR}/../../test/native/pmv_bench.cpp)
    target_compile_features(pmv_bench PRIVATE cxx_std_17)
    target_compile_options(pmv_bench PRIVATE -O2)
    target_link_libraries(pmv_bench libprojectM::projectM GLESv3 EGL log)
endif()
