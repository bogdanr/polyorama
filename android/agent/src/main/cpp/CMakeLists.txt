cmake_minimum_required(VERSION 3.22.1)
project(pcam C)
# The HY450's built-in UVC camera over V4L2 (plan camera-keystone-focus CK6): camera keystone + autofocus.
add_library(pcam SHARED pcam.c gpio.c)
target_compile_options(pcam PRIVATE -O2 -Wall)
target_link_libraries(pcam log)
