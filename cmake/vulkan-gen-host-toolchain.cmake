# Host toolchain for building vulkan-shaders-gen while cross-compiling for Android.
# Used via GGML_VULKAN_SHADERS_GEN_TOOLCHAIN so llama.cpp does not regenerate it.
# The build shell must provide an MSVC environment (vcvarsall x64); the compiler
# is auto-detected from it, which keeps working across MSVC version updates.
set(CMAKE_BUILD_TYPE Release)
set(CMAKE_C_FLAGS -O2)
set(CMAKE_CXX_FLAGS -O2)
set(CMAKE_SYSTEM_NAME Windows)
set(CMAKE_SYSTEM_PROCESSOR x64)
set(CMAKE_FIND_ROOT_PATH_MODE_PROGRAM NEVER)
set(CMAKE_FIND_ROOT_PATH_MODE_LIBRARY NEVER)
set(CMAKE_FIND_ROOT_PATH_MODE_INCLUDE NEVER)
