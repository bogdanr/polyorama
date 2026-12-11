# Polyorama Universal Brain encoder (:brain): ubm.c (EEG encoder of the Universal Brain Model; NEON
# kernels + a worker pool) behind a thin JNI. The host test builds the same ubm.c without NEON
# (src/test/native/run.sh); src/test/native/arm.sh runs it on a wall with these flags (variant "neon").
cmake_minimum_required(VERSION 3.22)
project(polybrain C)

add_library(polybrain SHARED ubm.c ubm_jni.c)
target_compile_options(polybrain PRIVATE -std=gnu11 -Wall -O3 -fvisibility=hidden)
if(ANDROID_ABI STREQUAL "armeabi-v7a")
  # VFPv4 for fused multiply-add (every wall is a Cortex-A53/A55; the loader refuses a CPU without it).
  # -ffast-math: measured on a wall 5 % faster with the same accuracy (arm.sh neon vs neon-exact).
  set_source_files_properties(ubm.c PROPERTIES COMPILE_OPTIONS "-mfpu=neon-vfpv4;-ffast-math")
endif()
target_link_libraries(polybrain m)
