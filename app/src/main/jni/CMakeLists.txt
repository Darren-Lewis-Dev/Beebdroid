cmake_minimum_required(VERSION 3.22)
project(bbcmicro C)

set(CMAKE_C_STANDARD 17)
set(CMAKE_C_STANDARD_REQUIRED ON)
set(CMAKE_C_EXTENSIONS ON)

# Portable C core for every ABI. The old 32-bit-only assembly cores
# (6502asm_arm.S, 6502asm_x86.S) are kept in the tree for reference but
# are not built.
add_library(bbcmicro SHARED
    6502.c
    6502exec.c
    8271.c
    adc.c
    cmos.c
    disc.c
    main.c
    mem.c
    sound.c
    ssd.c
    sysvia.c
    tape.c
    uservia.c
    video.c
    wd1770.c
)

target_compile_definitions(bbcmicro PRIVATE ANDROID_NDK DISABLE_IMPORTGL)
target_compile_options(bbcmicro PRIVATE -Wall -Wno-unused -Wno-pointer-sign)

# 16 KB page-size compatibility (Android 15+ devices, Google Play requirement)
target_link_options(bbcmicro PRIVATE "-Wl,-z,max-page-size=16384")

target_link_libraries(bbcmicro m log jnigraphics z GLESv2)
