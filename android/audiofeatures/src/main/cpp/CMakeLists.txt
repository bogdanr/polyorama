# Polyorama audio features (:audiofeatures): aubio 0.4.9 (vendored, GPL-3.0,
# android/third_party/aubio; no I/O layer, built-in Ooura FFT) behind afx.c and a thin JNI.
cmake_minimum_required(VERSION 3.22)
project(polyafx C)

set(AUB ${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/aubio/src)
file(GLOB_RECURSE AUBIO_SRCS ${AUB}/*.c)
list(FILTER AUBIO_SRCS EXCLUDE REGEX ".*/synth/sampler\\.c$") # needs aubio's file I/O

# Same defines as the host test (src/test/native/run.sh reads this file too).
file(READ ${CMAKE_CURRENT_LIST_DIR}/aubio_defs.txt AUBIO_DEFS_RAW)
string(STRIP "${AUBIO_DEFS_RAW}" AUBIO_DEFS_RAW)
separate_arguments(AUBIO_DEFS UNIX_COMMAND "${AUBIO_DEFS_RAW}")

add_library(aubio STATIC ${AUBIO_SRCS})
target_include_directories(aubio PUBLIC ${AUB})
target_compile_options(aubio PRIVATE ${AUBIO_DEFS} -std=gnu11 -O2 -w -fvisibility=hidden)
target_link_libraries(aubio PUBLIC m)

add_library(polyafx SHARED afx.c afx_jni.c)
target_compile_options(polyafx PRIVATE -std=gnu11 -Wall -O2)
target_link_libraries(polyafx aubio m)
