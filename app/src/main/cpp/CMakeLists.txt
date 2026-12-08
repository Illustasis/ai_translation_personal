cmake_minimum_required(VERSION 3.22)
project(jpzh_whisper CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

# 只需要 whisper 的核心库，example/server 都不编，省时间
set(WHISPER_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)

add_subdirectory(
        ${CMAKE_CURRENT_SOURCE_DIR}/whisper.cpp
        ${CMAKE_CURRENT_BINARY_DIR}/whisper.cpp
)

add_library(jpzh_whisper SHARED whisper_jni.cpp)
target_link_libraries(jpzh_whisper whisper android log)
