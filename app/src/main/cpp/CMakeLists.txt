cmake_minimum_required(VERSION 3.22.1)
project("rwx_nativecrash" C)

add_library(
        rwx_nativecrash
        SHARED
        native_crash_handler.c
)

target_compile_options(
        rwx_nativecrash
        PRIVATE
        -O2
        -fno-omit-frame-pointer
        -Wall
        -Wextra
)
