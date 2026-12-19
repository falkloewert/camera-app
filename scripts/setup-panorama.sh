#!/usr/bin/env bash
# Build prerequisites on the Android build host (Rust >= 1.88 via rustup).
set -euo pipefail
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android i686-linux-android
cargo install cargo-ndk --version '=4.1.2' --locked
