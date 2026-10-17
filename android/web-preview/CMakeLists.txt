# Polyorama web preview (plan kinect-instruments-v5, Phase MW): the SAME engine C code as the
# Android modules, built with Emscripten for a browser page. Not a Gradle module; build with
# ./build.sh (emcmake), output goes to the DATA partition, never into the source tree.
#
#   polysynth.{js,wasm}  :synth's pse.c + AMY, run inside an AudioWorklet (block = 128 frames)
#   polymedia.{js,wasm}  :musicviz's projectM (WebGL2, HY300 patches included) + :audiofeatures'
#                        afx.c + aubio, on the page's main thread
cmake_minimum_required(VERSION 3.22)
project(polyweb C CXX)

if(NOT EMSCRIPTEN)
    message(FATAL_ERROR "Configure with emcmake (see build.sh).")
endif()

set(A ${CMAKE_CURRENT_LIST_DIR}/..)
set(TP ${A}/third_party)
set(SYNTH_CPP ${A}/synth/src/main/cpp)
set(AFX_CPP ${A}/audiofeatures/src/main/cpp)

# ---- synth: identical defines to synth/src/main/cpp/CMakeLists.txt (48 kHz, 128-frame blocks) ----
set(AMY ${TP}/amy/src)
set(AMY_SRCS)
foreach(f algorithms amy api custom cv_trigger note_output delay envelope examples filters
          instrument interp_partials log2_exp2 midi_mappings oscillators parse patches pcm
          sequencer transfer amy_midi)
    list(APPEND AMY_SRCS ${AMY}/${f}.c)
endforeach()
add_library(amy STATIC ${AMY_SRCS})
target_include_directories(amy PUBLIC ${AMY})
target_compile_definitions(amy PUBLIC AMY_SAMPLE_RATE=48000 BLOCK_SIZE_BITS=7 AMY_NO_MINIAUDIO)
target_compile_options(amy PRIVATE -std=gnu11 -O2 -w)

add_executable(polysynth src/synth_web.c ${SYNTH_CPP}/pse.c ${SYNTH_CPP}/pse_platform.c)
target_include_directories(polysynth PRIVATE ${SYNTH_CPP})
target_compile_options(polysynth PRIVATE -std=gnu11 -Wall -O2)
target_link_libraries(polysynth amy)
# AudioWorkletGlobalScope: no fetch, no atob, no TextDecoder, no performance (web/worklet-prelude.js
# fills the gaps). The page fetches the .wasm and hands the bytes over (wasmBinary); compile
# synchronously inside the worklet.
target_link_options(polysynth PRIVATE -O2
    "SHELL:-s ENVIRONMENT=shell"
    "SHELL:-s MODULARIZE=1"
    "SHELL:-s EXPORT_NAME=createPolySynth"
    "SHELL:-s WASM_ASYNC_COMPILATION=0"
    "SHELL:-s FILESYSTEM=0"
    "SHELL:-s INITIAL_MEMORY=33554432"
    "SHELL:-s EXPORTED_RUNTIME_METHODS=['HEAPF32','HEAPF64','HEAPU8','stringToUTF8','lengthBytesUTF8']"
    "SHELL:-s EXPORTED_FUNCTIONS=['_malloc','_free']")

# ---- aubio: same sources and defines as audiofeatures/src/main/cpp/CMakeLists.txt ----
set(AUB ${TP}/aubio/src)
file(GLOB_RECURSE AUBIO_SRCS ${AUB}/*.c)
list(FILTER AUBIO_SRCS EXCLUDE REGEX ".*/synth/sampler\\.c$")
file(READ ${AFX_CPP}/aubio_defs.txt AUBIO_DEFS_RAW)
string(STRIP "${AUBIO_DEFS_RAW}" AUBIO_DEFS_RAW)
separate_arguments(AUBIO_DEFS UNIX_COMMAND "${AUBIO_DEFS_RAW}")
add_library(aubio STATIC ${AUBIO_SRCS})
target_include_directories(aubio PUBLIC ${AUB})
target_compile_options(aubio PRIVATE ${AUBIO_DEFS} -std=gnu11 -O2 -w)

# ---- projectM: same options as musicviz/src/main/cpp/CMakeLists.txt; upstream's Emscripten
# branch adds its compile flags, its link flags are directory-scoped so they are repeated below ----
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(ENABLE_PLAYLIST OFF CACHE BOOL "" FORCE)
set(ENABLE_SYSTEM_PROJECTM_EVAL OFF CACHE BOOL "" FORCE)
set(ENABLE_SYSTEM_GLM OFF CACHE BOOL "" FORCE)
set(ENABLE_INSTALL OFF CACHE BOOL "" FORCE)
set(ENABLE_SDL_UI OFF CACHE BOOL "" FORCE)
set(BUILD_TESTING OFF CACHE BOOL "" FORCE)
set(BUILD_DOCS OFF CACHE BOOL "" FORCE)
set(CMAKE_PROJECT_VERSION_MAJOR 4)
set(CMAKE_PROJECT_VERSION_MINOR 1)
set(CMAKE_PROJECT_VERSION_PATCH 8)
set(CMAKE_BUILD_TYPE Release)
add_subdirectory(${TP}/projectm ${CMAKE_CURRENT_BINARY_DIR}/projectm EXCLUDE_FROM_ALL)

add_executable(polymedia src/media_web.cpp ${AFX_CPP}/afx.c)
target_include_directories(polymedia PRIVATE ${AFX_CPP})
target_compile_features(polymedia PRIVATE cxx_std_17)
target_compile_options(polymedia PRIVATE -O2)
target_link_libraries(polymedia libprojectM::projectM aubio)
target_link_options(polymedia PRIVATE -O2
    "SHELL:-s ENVIRONMENT=web"
    "SHELL:-s MODULARIZE=1"
    "SHELL:-s EXPORT_NAME=createPolyMedia"
    "SHELL:-s MIN_WEBGL_VERSION=2"
    "SHELL:-s MAX_WEBGL_VERSION=2"
    "SHELL:-s FULL_ES3=1"
    "SHELL:-s NO_DISABLE_EXCEPTION_CATCHING"
    "SHELL:-s ALLOW_MEMORY_GROWTH=1"
    "SHELL:-s INITIAL_MEMORY=67108864"
    "SHELL:-s EXPORTED_RUNTIME_METHODS=['HEAPF32','HEAPF64','stringToUTF8','lengthBytesUTF8','UTF8ToString']"
    "SHELL:-s EXPORTED_FUNCTIONS=['_malloc','_free']")
