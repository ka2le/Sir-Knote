cmake_minimum_required(VERSION 3.31)
project(aichat LANGUAGES C CXX)
include(FetchContent)
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
string(APPEND CMAKE_C_FLAGS_DEBUG " -O3 -DNDEBUG -gline-tables-only")
string(APPEND CMAKE_CXX_FLAGS_DEBUG " -O3 -DNDEBUG -gline-tables-only")
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE OFF CACHE BOOL "" FORCE)
set(GGML_OPENMP OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_COMMON ON CACHE BOOL "" FORCE)
set(LLAMA_OPENSSL OFF CACHE BOOL "" FORCE)
set(LLAMA_SUBPROCESS OFF CACHE BOOL "" FORCE)
set(LLAMA_BUILD_NUMBER 12847)
set(LLAMA_BUILD_COMMIT e18d1b215)
FetchContent_Declare(llama
    URL "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/llama.cpp-b12847.tar.gz"
    URL_HASH SHA256=9938170b2bfa24f772a3b210392a6728531ef11c93b4e9755275cadb4b75eb64
    EXCLUDE_FROM_ALL)
FetchContent_MakeAvailable(llama)
add_library(aichat SHARED chat.cpp)
target_compile_features(aichat PRIVATE cxx_std_17)
target_link_libraries(aichat PRIVATE llama-common log)
target_link_options(aichat PRIVATE "-Wl,--exclude-libs,ALL")

add_library(aichat_model_files SHARED model_files.cpp)
target_compile_features(aichat_model_files PRIVATE cxx_std_17)
target_link_libraries(aichat_model_files PRIVATE dl)

add_library(litert_lm_c SHARED IMPORTED)
set_target_properties(litert_lm_c PROPERTIES IMPORTED_NO_SONAME TRUE IMPORTED_LOCATION
    "${CMAKE_CURRENT_SOURCE_DIR}/../jniLibs/${ANDROID_ABI}/liblitert-lm.so")
add_library(aichat_litert SHARED litert_sessions.cpp)
target_compile_features(aichat_litert PRIVATE cxx_std_17)
target_include_directories(aichat_litert PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party/litert-lm-c-api-1.0.0/include")
target_link_libraries(aichat_litert PRIVATE litert_lm_c log)

# Independent CPU backend for opt-in Gemma KV snapshots. Use the same offline
# AAR for the linker and Android packaging, and the tokenizer inside the bundle.
set(THIRD "${CMAKE_CURRENT_SOURCE_DIR}/../../../../third_party")
set(SPM_ENABLE_SHARED OFF CACHE BOOL "" FORCE)
set(SPM_ENABLE_TCMALLOC OFF CACHE BOOL "" FORCE)
FetchContent_Declare(spm
    URL "${THIRD}/sentencepiece-0.2.1.tar.gz"
    URL_HASH SHA256=8138cec27c2f2282f4a34d9a016e3374cd40e5c6e9cb335063db66a0a3b71fad
    SOURCE_SUBDIR sentencepiece EXCLUDE_FROM_ALL)
FetchContent_MakeAvailable(spm)
set(LITE_AAR "${THIRD}/litert-2.4.2.aar")
file(SHA256 "${LITE_AAR}" LITE_DIGEST)
if(NOT LITE_DIGEST STREQUAL "d57fc1475b85bad770c9cfd3cf6fecb75cb7d9b74029b9f1da3a7f9c314a9bd8")
    message(FATAL_ERROR "Unexpected LiteRT runtime")
endif()
file(ARCHIVE_EXTRACT INPUT "${LITE_AAR}" DESTINATION "${CMAKE_CURRENT_BINARY_DIR}/lite"
    PATTERNS "jni/${ANDROID_ABI}/libLiteRt.so")
add_library(aichat_prefix SHARED prefix.cpp)
target_compile_features(aichat_prefix PRIVATE cxx_std_17)
target_include_directories(aichat_prefix PRIVATE "${spm_SOURCE_DIR}/sentencepiece/src")
target_link_directories(aichat_prefix PRIVATE "${CMAKE_CURRENT_BINARY_DIR}/lite/jni/${ANDROID_ABI}")
target_link_libraries(aichat_prefix PRIVATE sentencepiece-static LiteRt log)
target_link_options(aichat_prefix PRIVATE "-Wl,--exclude-libs,ALL")
