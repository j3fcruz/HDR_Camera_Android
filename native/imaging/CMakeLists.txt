cmake_minimum_required(VERSION 3.22)
project(phcie LANGUAGES CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
find_package(Threads REQUIRED)

add_library(phcie STATIC src/phcie.cpp src/finish.cpp src/phcie_c.cpp)
target_include_directories(phcie PUBLIC include)
target_link_libraries(phcie PUBLIC Threads::Threads)
target_compile_options(phcie PRIVATE -Wall -Wextra -Wpedantic)

# Android: the JNI library loaded by Kotlin (System.loadLibrary("phcie_jni")). NOT yet built with the NDK.
if(ANDROID)
  add_library(phcie_jni SHARED jni/phcie_jni.cpp)
  target_link_libraries(phcie_jni PRIVATE phcie)
  # 16 KB page-size compatibility for current Android/Play targets.
  target_link_options(phcie_jni PRIVATE -Wl,-z,max-page-size=16384)
endif()

# Host-only tests (not part of the Android build).
option(PHCIE_BUILD_TESTS "Build PH-CIE host tests" ON)
if(PHCIE_BUILD_TESTS AND NOT ANDROID)
  enable_testing()
  add_executable(phcie_tests tests/test_phcie.cpp)
  target_link_libraries(phcie_tests PRIVATE phcie)
  target_compile_options(phcie_tests PRIVATE -Wall -Wextra -Wpedantic)
  add_test(NAME phcie_tests COMMAND phcie_tests)
  add_executable(phcie_finish_tests tests/test_finish.cpp)
  target_link_libraries(phcie_finish_tests PRIVATE phcie)
  target_compile_options(phcie_finish_tests PRIVATE -Wall -Wextra -Wpedantic)
  add_test(NAME phcie_finish_tests COMMAND phcie_finish_tests)
endif()
