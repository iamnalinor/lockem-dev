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

# The daemon is a program. Android unpacks only files named lib*.so, so it is called like a library.
add_executable(lockemd
    ../../../../daemon/src/android.c
    ../../../../daemon/src/combo.c
    ../../../../daemon/src/core.c
    ../../../../daemon/src/file.c
    ../../../../daemon/src/guard.c
    ../../../../daemon/src/home.c
    ../../../../daemon/src/job.c
    ../../../../daemon/src/keys.c
    ../../../../daemon/src/main.c
    ../../../../daemon/src/message.c
    ../../../../daemon/src/pkgname.c
    ../../../../daemon/src/state.c
)

set_target_properties(lockemd PROPERTIES OUTPUT_NAME "liblockemd.so")

target_compile_definitions(lockemd PRIVATE
    _GNU_SOURCE
    LOCKEM_VERSION_CODE=${LOCKEM_VERSION_CODE}
)

target_compile_features(lockemd PRIVATE c_std_11)
target_compile_options(lockemd PRIVATE
    -Wall
    -Wextra
    -Wshadow
    -Wconversion
    -Werror
)

target_link_options(lockemd PRIVATE
    -Wl,-z,max-page-size=16384
)
