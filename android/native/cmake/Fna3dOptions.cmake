set(BUILD_SDL3 ON CACHE BOOL "" FORCE)
set(TRACING_SUPPORT OFF CACHE BOOL "" FORCE)
set(BUILD_DXVK_NATIVE OFF CACHE BOOL "" FORCE)

set(SDL3_INCLUDE_DIRS "${SDL3_SOURCE_DIR}/include")
set(SDL3_LIBRARIES SDL3-shared)

set(CMAKE_SKIP_INSTALL_RULES ON)
add_subdirectory("${LIBS_DIR}/FNA3D" "${CMAKE_BINARY_DIR}/external/FNA3D")
# Apply Android changes to build-tree copies so separate ABIs and build types
# can configure concurrently against the same pinned FNA3D checkout.
set(fna_overlay "${CMAKE_CURRENT_BINARY_DIR}/fna3d-android")
set(fna_patch "${CMAKE_CURRENT_LIST_DIR}/fna3d-android-vulkan.patch")
set(fna_perf_patch "${CMAKE_CURRENT_LIST_DIR}/fna3d-android-vulkan-perf.patch")
set(gles_patch "${CMAKE_CURRENT_LIST_DIR}/fna3d-android-gles.patch")
set_property(DIRECTORY APPEND PROPERTY CMAKE_CONFIGURE_DEPENDS "${fna_patch}" "${fna_perf_patch}" "${gles_patch}")
get_target_property(fna_sources FNA3D SOURCES)
foreach(source src/FNA3D.c src/FNA3D_Driver_SDL.c src/FNA3D_Driver_OpenGL.c)
    configure_file("${LIBS_DIR}/FNA3D/${source}" "${fna_overlay}/${source}" COPYONLY)
    list(REMOVE_ITEM fna_sources "${source}")
    list(APPEND fna_sources "${fna_overlay}/${source}")
endforeach()
set(mojo_source MojoShader/mojoshader_opengl.c)
configure_file("${LIBS_DIR}/FNA3D/${mojo_source}" "${fna_overlay}/${mojo_source}" COPYONLY)
get_target_property(mojo_sources mojoshader SOURCES)
list(REMOVE_ITEM mojo_sources "${mojo_source}")
list(APPEND mojo_sources "${fna_overlay}/${mojo_source}")
set_property(TARGET mojoshader PROPERTY SOURCES "${mojo_sources}")
execute_process(
    COMMAND "${GIT_EXECUTABLE}" --git-dir=.unused-git-dir apply --ignore-space-change "${fna_patch}" "${gles_patch}"
    WORKING_DIRECTORY "${fna_overlay}"
    COMMAND_ERROR_IS_FATAL ANY
)
execute_process(
    COMMAND "${GIT_EXECUTABLE}" --git-dir=.unused-git-dir apply --ignore-space-change "${fna_perf_patch}"
    WORKING_DIRECTORY "${fna_overlay}"
    COMMAND_ERROR_IS_FATAL ANY
)
set_property(TARGET FNA3D PROPERTY SOURCES "${fna_sources}")
if(BUILD_SDL3)
    target_compile_definitions(FNA3D PRIVATE SDL_setenv=SDL_setenv_unsafe)
endif()
set(CMAKE_SKIP_INSTALL_RULES OFF)
