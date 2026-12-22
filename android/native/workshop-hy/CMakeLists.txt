cmake_minimum_required(VERSION 3.22.1)
project(workshop_hy LANGUAGES C CXX)

if(NOT ANDROID OR NOT ANDROID_ABI STREQUAL "arm64-v8a")
    message(FATAL_ERROR "Workshop translation requires Android arm64-v8a")
endif()

if(NOT TML_LLAMA_SOURCE_DIR)
    set(TML_LLAMA_SOURCE_DIR "$ENV{TML_LLAMA_SOURCE_DIR}")
endif()
if(NOT EXISTS "${TML_LLAMA_SOURCE_DIR}/include/llama.h")
    message(FATAL_ERROR "Set TML_LLAMA_SOURCE_DIR to the llama.cpp checkout (see workshop-hy/README.md)")
endif()
find_package(Git REQUIRED)
execute_process(
    COMMAND "${GIT_EXECUTABLE}" rev-parse HEAD
    WORKING_DIRECTORY "${TML_LLAMA_SOURCE_DIR}"
    OUTPUT_VARIABLE llama_revision OUTPUT_STRIP_TRAILING_WHITESPACE
    COMMAND_ERROR_IS_FATAL ANY
)
set(required_revision f5e6915c28f10330885fcb9243a93ae98d3115ab)
if(NOT llama_revision STREQUAL required_revision)
    message(FATAL_ERROR "Expected llama.cpp ${required_revision}, found ${llama_revision}")
endif()

# Scope dependency options to this directory, not the launcher's other native targets.
set(BUILD_SHARED_LIBS OFF)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(GGML_NATIVE OFF)
set(GGML_OPENMP OFF)
set(GGML_CPU_REPACK ON)
set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "Workshop translation CPU target" FORCE)
set(LLAMA_BUILD_COMMON OFF)
set(LLAMA_BUILD_TOOLS OFF)
set(LLAMA_BUILD_SERVER OFF)
set(LLAMA_BUILD_APP OFF)
set(LLAMA_BUILD_EXAMPLES OFF)
set(LLAMA_BUILD_TESTS OFF)
add_subdirectory("${TML_LLAMA_SOURCE_DIR}" llama EXCLUDE_FROM_ALL)

add_library(workshop_hy SHARED translation.cpp)
target_compile_features(workshop_hy PRIVATE cxx_std_17)
set_target_properties(workshop_hy PROPERTIES CXX_VISIBILITY_PRESET hidden VISIBILITY_INLINES_HIDDEN YES)
target_link_libraries(workshop_hy PRIVATE llama log android dl m)
target_link_options(workshop_hy PRIVATE
    "-Wl,--no-undefined" "-Wl,--exclude-libs,ALL" "-Wl,--gc-sections" "-Wl,-z,max-page-size=16384"
)
if(CMAKE_CURRENT_SOURCE_DIR STREQUAL CMAKE_SOURCE_DIR)
    set_target_properties(workshop_hy PROPERTIES
        LIBRARY_OUTPUT_DIRECTORY "${CMAKE_BINARY_DIR}/jniLibs/${ANDROID_ABI}")
endif()
