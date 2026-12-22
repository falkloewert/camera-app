cmake_minimum_required(VERSION 3.22.1)
project(panorama C)
set(CRATE "${CMAKE_CURRENT_SOURCE_DIR}/../../../../rust/panorama-stitcher")
set(TRIPLE_arm64-v8a aarch64-linux-android)
set(TRIPLE_armeabi-v7a armv7-linux-androideabi)
set(TRIPLE_x86 i686-linux-android)
set(TRIPLE_x86_64 x86_64-linux-android)
set(TARGET_DIR "${CMAKE_CURRENT_BINARY_DIR}/cargo")
set(ARCHIVE "${TARGET_DIR}/${TRIPLE_${ANDROID_ABI}}/release/libpanorama_stitcher.a")
file(GLOB RUST_SOURCES CONFIGURE_DEPENDS "${CRATE}/src/*.rs")
find_program(CARGO cargo HINTS "$ENV{HOME}/.cargo/bin" REQUIRED)
get_filename_component(CARGO_BIN "${CARGO}" DIRECTORY)
# Static linkage leaves exactly one JNI library per ABI. Always optimize the full-res renderer.
add_custom_command(OUTPUT "${ARCHIVE}"
    COMMAND "${CMAKE_COMMAND}" -E env "ANDROID_NDK_HOME=${CMAKE_ANDROID_NDK}"
        "PATH=${CARGO_BIN}:$ENV{PATH}" "CARGO_TARGET_DIR=${TARGET_DIR}"
        "${CARGO}" ndk -t "${ANDROID_ABI}" --platform 31 build --release --locked -j 2
    WORKING_DIRECTORY "${CRATE}"
    DEPENDS ${RUST_SOURCES} "${CRATE}/Cargo.toml" "${CRATE}/Cargo.lock"
    VERBATIM)
add_custom_target(stitcher DEPENDS "${ARCHIVE}")
add_library(panorama SHARED bridge.c)
add_dependencies(panorama stitcher)
target_include_directories(panorama PRIVATE "${CRATE}/include")
target_link_options(panorama PRIVATE "-Wl,--exclude-libs,ALL")
target_link_libraries(panorama PRIVATE "${ARCHIVE}" log android dl m)
