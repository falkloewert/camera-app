FROM rust:1.88-slim

ENV CARGO_HOME=/cargo-cache \
    RUSTUP_HOME=/usr/local/rustup

RUN rustup component add rustfmt clippy \
    && mkdir -p /cargo-cache /workspace \
    && chmod -R 0777 /cargo-cache

WORKDIR /workspace
