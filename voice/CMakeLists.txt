cmake_minimum_required(VERSION 3.22)
project(X7Voice LANGUAGES C CXX)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
get_filename_component(X7_ROOT "${CMAKE_CURRENT_SOURCE_DIR}" DIRECTORY)
add_compile_options("-ffile-prefix-map=${X7_ROOT}=.")
set(CMAKE_C_VISIBILITY_PRESET hidden)
set(CMAKE_CXX_VISIBILITY_PRESET hidden)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
foreach(option GGML_NATIVE GGML_METAL GGML_BLAS GGML_OPENMP GGML_BACKEND_DL GGML_CUDA
               WHISPER_BUILD_TESTS WHISPER_BUILD_SERVER WHISPER_BUILD_EXAMPLES WHISPER_CURL)
    set(${option} OFF CACHE BOOL "" FORCE)
endforeach()
if(EXISTS "${CMAKE_CURRENT_LIST_DIR}/../work/whisper/CMakeLists.txt")
    add_subdirectory(../work/whisper whisper EXCLUDE_FROM_ALL)
else()
    include(FetchContent)
    FetchContent_Declare(whisper URL https://codeload.github.com/ggml-org/whisper.cpp/tar.gz/refs/tags/v1.9.6
        URL_HASH SHA256=7ab15dc88022d2425ad94dcffd8abbf1b6d7018089b4e48d6b40780738e0b445)
    FetchContent_MakeAvailable(whisper)
endif()
if(ANDROID)
    add_library(x7voice SHARED X7Voice.cpp)
    target_link_options(x7voice PRIVATE -Wl,-z,max-page-size=16384 -Wl,--exclude-libs,ALL)
    set_target_properties(x7voice PROPERTIES LIBRARY_OUTPUT_DIRECTORY "${CMAKE_CURRENT_LIST_DIR}/../app/src/main/jniLibs/${ANDROID_ABI}")
elseif(APPLE)
    add_library(x7voice SHARED X7Voice.cpp)
    set_target_properties(x7voice PROPERTIES
        FRAMEWORK TRUE
        OUTPUT_NAME X7Voice
        MACOSX_FRAMEWORK_IDENTIFIER com.x7.privateai.voice
        MACOSX_FRAMEWORK_SHORT_VERSION_STRING 1.0
        MACOSX_FRAMEWORK_BUNDLE_VERSION 1
        INSTALL_NAME_DIR "@rpath"
        BUILD_WITH_INSTALL_NAME_DIR TRUE)
    target_link_options(x7voice PRIVATE "-Wl,-exported_symbol,_x7_dictate")
    target_link_libraries(x7voice PRIVATE "-framework Accelerate" "-framework Foundation")
else()
    add_library(x7voice STATIC X7Voice.cpp)
endif()
target_link_libraries(x7voice PRIVATE whisper)
