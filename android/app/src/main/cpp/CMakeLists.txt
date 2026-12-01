cmake_minimum_required(VERSION 3.22.1)
project(handstrudel_tsf)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# Drop TinySoundFont's stdio dependency — we feed it bytes from Java rather
# than loading from a FILE*, and the Android NDK strips fopen/fread paths
# we don't use anyway.
add_compile_definitions(TSF_NO_STDIO)

# Match iOS AVAudioUnitSampler's SF2 velocity response (amplitude = velocity^2); see tsf.h.
add_compile_definitions(TSF_SF2_VELOCITY_CURVE)

# -O3 + fast-math for the audio render path (TSF is very float-heavy).
add_compile_options(-O3 -ffast-math)

add_library(handstrudel_tsf SHARED
    tsf_jni.cpp
)

find_library(log-lib log)
target_link_libraries(handstrudel_tsf android ${log-lib})

# Google Play requires 16 KB page support (Android 15+ devices with 16 KB pages
# refuse to load a library whose LOAD segments are 4 KB-aligned). NDK r27, which
# AGP uses here, still links with 4 KB alignment by default; r28+ defaults to 16 KB.
target_link_options(handstrudel_tsf PRIVATE "-Wl,-z,max-page-size=16384")
