cmake_minimum_required(VERSION 3.22.1)
project(qingyu_llama C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_FLAGS "${CMAKE_CXX_FLAGS} -O3 -fexceptions -frtti")
if (CMAKE_BUILD_TYPE STREQUAL "Debug")
    set(CMAKE_C_FLAGS_DEBUG "-O3 -g")
    set(CMAKE_CXX_FLAGS_DEBUG "-O3 -g")
endif()

add_subdirectory(llama.cpp)

add_library(qingyu_llama SHARED llama_jni.cpp)
target_include_directories(qingyu_llama PRIVATE
        ${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp/include
        ${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp/ggml/include)
target_link_libraries(qingyu_llama PRIVATE llama log)
