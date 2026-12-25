# offline-voice: C11 + libopus. Used by the tests here and in CI; the Android and iOS builds will use the same sources.
cmake_minimum_required(VERSION 3.22)
project(offline_voice C)

set(CMAKE_C_STANDARD 11)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(CMAKE_POLICY_VERSION_MINIMUM 3.5)
include(FetchContent)
# Same version and checksum as tools/voice-bench/setup.sh.
FetchContent_Declare(opus
    URL https://downloads.xiph.org/releases/opus/opus-1.6.1.tar.gz
    URL_HASH SHA256=6ffcb593207be92584df15b32466ed64bbec99109f007c82205f0194572411a1)
FetchContent_MakeAvailable(opus)

add_library(offline_voice STATIC src/packet.c src/jitter.c src/audio.c)
target_include_directories(offline_voice PUBLIC include PRIVATE src)
target_compile_options(offline_voice PRIVATE -Wall -Wextra -Wshadow)
target_link_libraries(offline_voice PUBLIC opus m)

option(OV_TESTS "Build the tests" ON)
set(OV_SANITIZE "" CACHE STRING "For example address,undefined or thread")
if(OV_SANITIZE)
    target_compile_options(offline_voice PUBLIC -fsanitize=${OV_SANITIZE} -fno-omit-frame-pointer -g)
    target_link_options(offline_voice PUBLIC -fsanitize=${OV_SANITIZE})
endif()
if(OV_TESTS)
    find_package(Threads REQUIRED)
    enable_testing()
    add_executable(test_voice tests/test_voice.c)
    target_include_directories(test_voice PRIVATE src)
    target_compile_options(test_voice PRIVATE -Wall -Wextra)
    target_link_libraries(test_voice PRIVATE offline_voice Threads::Threads)
    add_test(NAME voice COMMAND test_voice)
endif()
