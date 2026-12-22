# Polyorama synth engine (:synth): AMY (vendored, MIT, android/third_party/amy, local changes
# marked "HY300 PATCH") behind pse.c (queue, clock, analysis tap) with an AAudio output.
cmake_minimum_required(VERSION 3.22)
project(polysynth C)

set(AMY ${CMAKE_CURRENT_LIST_DIR}/../../../../third_party/amy/src)

set(AMY_SRCS)
foreach(f algorithms amy api custom cv_trigger note_output delay envelope examples filters
          instrument interp_partials log2_exp2 midi_mappings oscillators parse patches pcm
          sequencer transfer amy_midi)
    list(APPEND AMY_SRCS ${AMY}/${f}.c)
endforeach()

# Same defines as the host test (src/test/native/run.sh): 48 kHz (the projector's native rate,
# no resampling in the mixer), 128-frame blocks (2.67 ms), no miniaudio (we own the output).
set(AMY_DEFS AMY_SAMPLE_RATE=48000 BLOCK_SIZE_BITS=7 AMY_NO_MINIAUDIO)

add_library(amy STATIC ${AMY_SRCS})
target_include_directories(amy PUBLIC ${AMY})
target_compile_definitions(amy PUBLIC ${AMY_DEFS})
# -O2 also in debug builds: AMY's inner loops at -O0 cost several times the CPU.
target_compile_options(amy PRIVATE -std=gnu11 -O2 -w -fvisibility=hidden)
target_link_libraries(amy PUBLIC m)

add_library(polysynth SHARED pse.c pse_platform.c pse_aaudio.c pse_room.c pse_jni.c)
target_compile_options(polysynth PRIVATE -std=gnu11 -Wall -O2)
target_link_libraries(polysynth amy aaudio log m)

# NDK 26 defaults to 4 KB. Support modern phone loaders without page-size compatibility mode.
# Both flags keep LOAD and RELRO boundaries compatible with 4 KB and 16 KB devices.
target_link_options(polysynth PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384")

# The room receiver effect (room sound v2, RS5): films and other apps on the room's speakers. Not loaded by
# the app: on a rooted projector that drives the speakers the agent hands this file to Android's audio
# service (agent/audio/RoomReceiver.kt). libc and libm only.
add_library(polyroomfx SHARED roomfx/roomfx.c)
target_compile_options(polyroomfx PRIVATE -std=gnu11 -Wall -O2 -fvisibility=hidden)
target_link_libraries(polyroomfx m)
target_link_options(polyroomfx PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,-z,common-page-size=16384")
