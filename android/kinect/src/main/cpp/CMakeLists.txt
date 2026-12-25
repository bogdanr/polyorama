# Kinect v1 for Polyorama (plan kinect-interactive D1/D2): libusb + libfreenect (vendored in
# android/third_party, local changes marked "HY300 PATCH"), the body pipeline (kbody.c) and the JNI.
cmake_minimum_required(VERSION 3.22)
project(polykinect C)

set(TP ${CMAKE_CURRENT_LIST_DIR}/../../../../third_party)

add_library(usb1 STATIC
    ${TP}/libusb/libusb/core.c
    ${TP}/libusb/libusb/descriptor.c
    ${TP}/libusb/libusb/hotplug.c
    ${TP}/libusb/libusb/io.c
    ${TP}/libusb/libusb/sync.c
    ${TP}/libusb/libusb/strerror.c
    ${TP}/libusb/libusb/os/linux_usbfs.c
    ${TP}/libusb/libusb/os/events_posix.c
    ${TP}/libusb/libusb/os/threads_posix.c
    ${TP}/libusb/libusb/os/linux_netlink.c)
target_include_directories(usb1
    PRIVATE ${TP}/libusb/android ${TP}/libusb/libusb/os
    PUBLIC ${TP}/libusb/libusb)
# -O2 also in debug builds: at -O0 the depth unpacking alone took ~70 % of a core at 30 fps.
target_compile_options(usb1 PRIVATE -fvisibility=hidden -pthread -Wno-everything -O2)
target_link_libraries(usb1 PUBLIC log)

add_library(freenect STATIC
    ${TP}/libfreenect/src/core.c
    ${TP}/libfreenect/src/tilt.c
    ${TP}/libfreenect/src/cameras.c
    ${TP}/libfreenect/src/flags.c
    ${TP}/libfreenect/src/usb_libusb10.c
    ${TP}/libfreenect/src/registration.c
    ${TP}/libfreenect/src/loader.c
    ${TP}/libfreenect/src/audio.c)
target_include_directories(freenect PUBLIC ${TP}/libfreenect/include PRIVATE ${TP}/libfreenect/src)
target_compile_options(freenect PRIVATE -Wno-everything -O2)
target_link_libraries(freenect PUBLIC usb1 m)

add_library(polykinect SHARED kjni.c kbody.c kball.c kaudio.c kcal.c)
target_compile_options(polykinect PRIVATE -Wall -O2 -D_GNU_SOURCE)
target_link_libraries(polykinect freenect usb1 log m z)
