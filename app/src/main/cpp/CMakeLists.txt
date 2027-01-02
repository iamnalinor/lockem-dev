cmake_minimum_required(VERSION 3.22.1)
project(lockem_combo C)

add_library(lockem_combo SHARED
    ../../../../daemon/src/combo.c
    combo_jni.c
)

target_include_directories(lockem_combo PRIVATE
    ../../../../daemon/src
)

target_compile_features(lockem_combo PRIVATE c_std_11)
target_compile_options(lockem_combo PRIVATE
    -Wall
    -Wextra
    -Wshadow
    -Wconversion
    -Werror
)

target_link_options(lockem_combo PRIVATE
    -Wl,-z,max-page-size=16384
)
