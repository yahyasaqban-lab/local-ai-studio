cmake_minimum_required(VERSION 3.22.1)
project(llama_studio LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

# Disable desktop/server/test components when embedding llama.cpp on Android
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(GGML_LLAMAFILE OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
# Multimodal (vision) library: tools/mtmd, built without the rest of the tools
set(LLAMA_BUILD_MTMD ON CACHE BOOL "" FORCE)
set(MTMD_VIDEO OFF CACHE BOOL "" FORCE)

# Prefer a locally vendored llama.cpp checkout (monorepo root or android/third_party); otherwise fetch pinned v1.1.1
set(MONOREPO_LLAMA_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../../third_party/llama.cpp")
set(LOCAL_LLAMA_DIR "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/llama.cpp")
if(EXISTS "${MONOREPO_LLAMA_DIR}/CMakeLists.txt")
    message(STATUS "Using monorepo llama.cpp at ${MONOREPO_LLAMA_DIR}")
    add_subdirectory("${MONOREPO_LLAMA_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/llama.cpp")
elseif(EXISTS "${LOCAL_LLAMA_DIR}/CMakeLists.txt")
    message(STATUS "Using local llama.cpp at ${LOCAL_LLAMA_DIR}")
    add_subdirectory("${LOCAL_LLAMA_DIR}" "${CMAKE_CURRENT_BINARY_DIR}/llama.cpp")
else()
    include(FetchContent)
    message(STATUS "Fetching ggml-org/llama.cpp v1.1.1 via FetchContent")
    FetchContent_Declare(
        llama_cpp
        GIT_REPOSITORY https://github.com/ggml-org/llama.cpp.git
        GIT_TAG v1.1.1
        GIT_SHALLOW TRUE
    )
    FetchContent_MakeAvailable(llama_cpp)
endif()

add_library(llama_studio SHARED llama_jni.cpp)

find_library(log-lib log)

target_link_libraries(
    llama_studio
    PRIVATE
    llama
    mtmd
    ${log-lib}
)

target_compile_options(llama_studio PRIVATE -O3 -fvisibility=hidden)
