cmake_minimum_required(VERSION 3.22.1)
project(llama_jni)

# ═════════════════════════════════════════════════════════════════════════════
# MesaManager — llama.cpp NDK bridge
#
# HOW TO ENABLE (one-time setup):
#
# 1. Install Android NDK in Android Studio:
#    SDK Manager → SDK Tools → NDK (Side by side) → 27.x.x + CMake
#
# 2. Download llama.cpp source into app/src/main/cpp/llama.cpp/:
#    git clone https://github.com/ggml-org/llama.cpp app/src/main/cpp/llama.cpp
#    OR download a prebuilt arm64 .so from GitHub releases.
#
# 3. Uncomment the externalNativeBuild block in app/build.gradle.kts:
#    externalNativeBuild {
#        cmake {
#            path = "src/main/cpp/CMakeLists.txt"
#            version = "3.22.1"
#        }
#    }
#    defaultConfig {
#        ndk { abiFilters += listOf("arm64-v8a") }
#        externalNativeBuild {
#            cmake {
#                arguments += listOf(
#                    "-DANDROID_STL=c++_shared",
#                    "-DLLAMA_METAL=OFF",
#                    "-DLLAMA_CUDA=OFF",
#                    "-DLLAMA_BUILD_TESTS=OFF",
#                    "-DLLAMA_BUILD_EXAMPLES=OFF",
#                )
#            }
#        }
#    }
#
# 4. Build: ./gradlew :app:assembleDebug
#    The first build takes 10-20 minutes (compiles llama.cpp from source).
#
# TARGET DEVICE: arm64-v8a (all modern Android phones/tablets 2017+)
# RECOMMENDED MODEL: Qwen2.5-1.5B-Instruct-GGUF Q4_K_M (~1.1 GB, ~1.5 GB RAM)
# ═════════════════════════════════════════════════════════════════════════════

# ── llama.cpp source directory ────────────────────────────────────────────────
# If using source build, set this to the path of the cloned llama.cpp repo
set(LLAMA_CPP_DIR "${CMAKE_CURRENT_SOURCE_DIR}/llama.cpp")

# ── Option A: Source build (recommended) ─────────────────────────────────────
# if(EXISTS "${LLAMA_CPP_DIR}/CMakeLists.txt")
#     add_subdirectory(${LLAMA_CPP_DIR} llama_build EXCLUDE_FROM_ALL)
#     set(LLAMA_LIBRARIES llama ggml)
#     set(LLAMA_INCLUDE_DIRS ${LLAMA_CPP_DIR}/include ${LLAMA_CPP_DIR}/ggml/include)
# endif()

# ── Option B: Prebuilt .so ────────────────────────────────────────────────────
# add_library(llama SHARED IMPORTED)
# set_target_properties(llama PROPERTIES
#     IMPORTED_LOCATION "${CMAKE_CURRENT_SOURCE_DIR}/prebuilt/${ANDROID_ABI}/libllama.so"
# )

# ── JNI bridge library ────────────────────────────────────────────────────────
add_library(
    llama_jni
    SHARED
    llama_jni.cpp
)

target_include_directories(llama_jni PRIVATE
    ${LLAMA_INCLUDE_DIRS}
)

find_library(log-lib log)

target_link_libraries(llama_jni
    ${LLAMA_LIBRARIES}
    ${log-lib}
    android
)

target_compile_options(llama_jni PRIVATE
    -O3
    -ffast-math
    -march=armv8-a+fp+simd
)
