cmake_minimum_required(VERSION 3.22)
project(x7privateai LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
add_compile_options("-ffile-prefix-map=${CMAKE_CURRENT_SOURCE_DIR}=.")
set(BUILD_SHARED_LIBS OFF)
set(LLAMA_BUILD_COMMON OFF)
set(LLAMA_BUILD_MTMD ON CACHE BOOL "" FORCE)
set(MTMD_VIDEO OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF)
set(GGML_NATIVE OFF)
set(GGML_OPENMP OFF)
set(GGML_LLAMAFILE OFF)
if(ANDROID_ABI STREQUAL "arm64-v8a" AND GGML_CPU_ARM_ARCH STREQUAL "armv8-a")
    set(X7_BASELINE ON)
    set(GGML_VULKAN OFF)
elseif(ANDROID_ABI STREQUAL "arm64-v8a")
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16+i8mm")
    set(GGML_VULKAN ON)
    set(GGML_VULKAN_SHADERC_SHARED OFF)
    if(CMAKE_HOST_WIN32)
        set(GGML_VULKAN_SHADERS_GEN_TOOLCHAIN "${CMAKE_CURRENT_SOURCE_DIR}/cmake/vulkan-gen-host-toolchain.cmake")
    endif()
    if(EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/work/vk-headers/include/vulkan/vulkan.h")
        set(Vulkan_INCLUDE_DIR "${CMAKE_CURRENT_SOURCE_DIR}/work/vk-headers/include")
    else()
        include(FetchContent)
        FetchContent_Declare(vkheaders
            URL https://codeload.github.com/KhronosGroup/Vulkan-Headers/tar.gz/b32b336a4e540ca06c830c48deee337b6f5bca20
            URL_HASH SHA256=6a439d5357cafce3d9bb9a6a0d1be6345983a5cd7eca43c693d18130bcf60bf3
            SOURCE_SUBDIR skip
        )
        FetchContent_MakeAvailable(vkheaders)
        set(Vulkan_INCLUDE_DIR "${vkheaders_SOURCE_DIR}/include")
    endif()
    find_library(Vulkan_LIBRARY vulkan REQUIRED)
endif()
if(EXISTS "${CMAKE_CURRENT_SOURCE_DIR}/work/llama/CMakeLists.txt")
    add_subdirectory(work/llama llama EXCLUDE_FROM_ALL)
else()
    include(FetchContent)
    FetchContent_Declare(llama
        URL https://codeload.github.com/ggml-org/llama.cpp/tar.gz/eab7ba7ffcc21ecc0ec05004cf14c7ebdfc3cb2d
        URL_HASH SHA256=12729cedE713e36c8527192ac2f71d32584dffcaf152c05713e8ce611857dfb7
    )
    FetchContent_MakeAvailable(llama)
endif()
add_library(x7ai SHARED engine/X7Engine.cpp engine/X7Chat.cpp app/src/main/cpp/inference.cpp app/src/main/cpp/neural.cpp)
target_include_directories(x7ai PRIVATE engine)
target_link_libraries(x7ai PRIVATE mtmd llama android log neuralnetworks)
target_link_options(x7ai PRIVATE -Wl,-z,max-page-size=16384 -Wl,--exclude-libs,ALL)
set_target_properties(x7ai PROPERTIES LIBRARY_OUTPUT_DIRECTORY "${CMAKE_CURRENT_SOURCE_DIR}/app/src/main/jniLibs/${ANDROID_ABI}")

if(X7_BASELINE)
    set_target_properties(x7ai PROPERTIES OUTPUT_NAME x7cpu)
    add_library(x7arch SHARED app/src/main/cpp/arm.cpp)
    target_link_options(x7arch PRIVATE -Wl,-z,max-page-size=16384)
    set_target_properties(x7arch PROPERTIES LIBRARY_OUTPUT_DIRECTORY "${CMAKE_CURRENT_SOURCE_DIR}/app/src/main/jniLibs/${ANDROID_ABI}")
    add_dependencies(x7ai x7arch)
elseif(ANDROID_ABI STREQUAL "arm64-v8a")
    # Keep both ARM engines available without loading the optimized one on older SoCs.
    include(ExternalProject)
    ExternalProject_Add(x7baseline
        SOURCE_DIR "${CMAKE_CURRENT_SOURCE_DIR}"
        BINARY_DIR "${CMAKE_BINARY_DIR}/baseline"
        CMAKE_ARGS -DCMAKE_TOOLCHAIN_FILE=${CMAKE_TOOLCHAIN_FILE} -DCMAKE_BUILD_TYPE=${CMAKE_BUILD_TYPE}
                   -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-29 -DANDROID_STL=c++_static
                   -DGGML_CPU_ARM_ARCH=armv8-a -DCMAKE_MAKE_PROGRAM=${CMAKE_MAKE_PROGRAM}
        BUILD_COMMAND "${CMAKE_COMMAND}" --build <BINARY_DIR> --target x7ai
        BUILD_ALWAYS TRUE INSTALL_COMMAND "")
    add_dependencies(x7ai x7baseline)
endif()
