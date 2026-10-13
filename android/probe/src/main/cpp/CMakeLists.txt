# Kinect v1 support for the probe: libusb + libfreenect (vendored in android/third_party),
# built from source for armeabi-v7a. libfreenect carries one local change, marked
# "HY300 PATCH" in src/usb_libusb10.c: opening the device from UsbManager file descriptors.
cmake_minimum_required(VERSION 3.22)
project(hy300kinect C)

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

add_library(hy300kinect SHARED kinect_jni.c)
target_compile_options(hy300kinect PRIVATE -Wall -O2)
target_link_libraries(hy300kinect freenect usb1 log)
