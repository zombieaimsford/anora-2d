cmake_minimum_required(VERSION 3.22)
project(anora C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

add_library(miniz STATIC vendor/miniz.c)
target_include_directories(miniz PUBLIC vendor)
target_compile_options(miniz PRIVATE -O2 -w)

add_library(anora SHARED jni_bridge.cpp exr_impl.cpp)
target_include_directories(anora PRIVATE vendor .)
set_source_files_properties(jni_bridge.cpp PROPERTIES COMPILE_FLAGS "-O3 -ffast-math -fno-finite-math-only")
set_source_files_properties(exr_impl.cpp PROPERTIES COMPILE_FLAGS "-O2 -w")
target_link_libraries(anora miniz jnigraphics log android)
