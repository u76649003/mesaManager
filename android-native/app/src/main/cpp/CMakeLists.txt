cmake_minimum_required(VERSION 3.22.1)
project(llama_jni LANGUAGES C CXX)

# ═════════════════════════════════════════════════════════════════════════════
# MesaManager — llama.cpp NDK bridge (libllama_jni.so)
#
# llama.cpp is a git submodule at ./llama.cpp (pinned tag, see .gitmodules).
#   git submodule update --init android-native/app/src/main/cpp/llama.cpp
# On Windows enable long paths first:  git config --global core.longpaths true
#
# Everything (ggml + llama + JNI bridge) is linked statically into ONE shared
# library, libllama_jni.so, per ABI. Only the CPU backend is built.
# ═════════════════════════════════════════════════════════════════════════════

set(CMAKE_C_STANDARD 11)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

set(LLAMA_CPP_DIR "${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp")
if(NOT EXISTS "${LLAMA_CPP_DIR}/CMakeLists.txt")
    message(FATAL_ERROR
        "llama.cpp submodule missing at ${LLAMA_CPP_DIR}.\n"
        "Run: git submodule update --init android-native/app/src/main/cpp/llama.cpp")
endif()

# ── llama.cpp / ggml build options ────────────────────────────────────────────
set(BUILD_SHARED_LIBS        OFF CACHE BOOL "" FORCE)  # static ggml/llama inside our .so
set(LLAMA_BUILD_COMMON       OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TESTS        OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_TOOLS        OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_EXAMPLES     OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_SERVER       OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_APP          OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_UI           OFF CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL            OFF CACHE BOOL "" FORCE)
set(LLAMA_ALL_WARNINGS       OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE              OFF CACHE BOOL "" FORCE)  # cross-compiling: never -march=native
set(GGML_BACKEND_DL          OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP              OFF CACHE BOOL "" FORCE)  # ggml threadpool; avoids shipping libomp.so
set(GGML_VULKAN              OFF CACHE BOOL "" FORCE)
set(GGML_OPENCL              OFF CACHE BOOL "" FORCE)

if(ANDROID_ABI STREQUAL "arm64-v8a")
    # dotprod + fp16 arithmetic: present on every ARMv8.2+ core (2018+ phones).
    # Older ARMv8.0 devices should use armeabi-v7a or a lower-arch build.
    set(GGML_CPU_ARM_ARCH "armv8.2-a+dotprod+fp16" CACHE STRING "" FORCE)
    set(GGML_LLAMAFILE    ON  CACHE BOOL "" FORCE)
elseif(ANDROID_ABI STREQUAL "armeabi-v7a")
    # 32-bit ARM: NEON is mandatory on Android armeabi-v7a, but there are no fp16
    # vector intrinsics (vld1q_f16), which llamafile's sgemm needs. KleidiAI is arm64-only.
    set(GGML_LLAMAFILE    OFF CACHE BOOL "" FORCE)
    set(GGML_CPU_KLEIDIAI OFF CACHE BOOL "" FORCE)
else()
    set(GGML_LLAMAFILE    ON  CACHE BOOL "" FORCE)
endif()

add_subdirectory(${LLAMA_CPP_DIR} llama_build EXCLUDE_FROM_ALL)

# ── JNI bridge library ────────────────────────────────────────────────────────
add_library(llama_jni SHARED llama_jni.cpp)

target_include_directories(llama_jni PRIVATE
    ${LLAMA_CPP_DIR}/include
    ${LLAMA_CPP_DIR}/ggml/include
)

find_library(log-lib log)

target_link_libraries(llama_jni PRIVATE
    llama
    ggml
    ${log-lib}
    android
)

target_compile_options(llama_jni PRIVATE -O3 -fvisibility=hidden)
if(ANDROID_ABI STREQUAL "arm64-v8a")
    # llama_jni.cpp checks HWCAPs at runtime and refuses to run on ARMv8.0 cores.
    target_compile_definitions(llama_jni PRIVATE MM_REQUIRE_DOTPROD_FP16=1)
endif()
# Strip unused sections; keeps the .so a few MB per ABI.
target_link_options(llama_jni PRIVATE -Wl,--gc-sections -Wl,--exclude-libs,ALL)
