set(BUILD_SDL3 ON CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(BUILD_UTILS OFF CACHE BOOL "" FORCE)
set(BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(XNASONG ON CACHE BOOL "" FORCE)

set(SDL3_INCLUDE_DIRS "${SDL3_SOURCE_DIR}/include")
set(SDL3_LIBRARIES SDL3-shared)

add_subdirectory("${LIBS_DIR}/FAudio" "${CMAKE_BINARY_DIR}/external/FAudio")
# AGP builds release/perfRelease with CMAKE_BUILD_TYPE=RelWithDebInfo, so FAudio's
# $<$<CONFIG:Release>:FAUDIO_DISABLE_DEBUGCONFIGURATION> misses non-Debug builds.
target_compile_definitions(FAudio-shared PRIVATE "$<$<NOT:$<CONFIG:Debug>>:FAUDIO_DISABLE_DEBUGCONFIGURATION>")
