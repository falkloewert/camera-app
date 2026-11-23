# `panorama-stitcher` (Rust Native Stitching Core)

100 % own, Apache-2.0-licensed Rust stitching core designed as the shared native engine for `:feature-panorama360`:

- **Full-Resolution Panoramas (PM-17):** Alignment and exposure compensation run on compact downsampled proxies; final warping, Feather/Multi-Band blending, and 4:2:0 baseline JPEG encoding stream strip-by-strip through a strictly RAM-budgeted LRU disk cache (`FrameCache`).
- **Vertical Panoramas up to 180° (PM-18):** Transverse spherical projection sweeps vertically along the central meridian with 1:1 isotropic aspect from `-90°` to `+90°` — guaranteed upright portrait output with zero polar stretching.
- **360° Photo Spheres (Feature 1):** Multi-row equirectangular 2:1 spherical projection with Yaw/Pitch/Roll per frame, global circular pose-graph 360° loop-closure drift distribution (PM-16), and Immich-compatible GPano XMP APP1 headers (`GPano:UsePanoramaViewer="True"`, `GPano:ProjectionType="equirectangular"`).
- **EXIF Orientation & Thread-Safe Cancellation:** Automatically probes and applies JPEG/PNG EXIF orientations (`1..=8`, Little-Endian `II` & Big-Endian `MM`) consistently across header probing and decoding (essential for Android portrait frames / PM-18), and supports lock-free atomic cancellation (`CancellationToken`, `panorama_session_cancel`, `PanoramaCancelToken`) with partial output JPEG cleanup.
- **Android NDK Ready (`src/ffi.rs` + `include/panorama_stitcher.h`):** Builds as `rlib`, `cdylib` (`.so`), and `staticlib` (`.a`) with a panic-safe C-ABI session API, progress callbacks, and thread-safe cancellation handles.

## Local Checks

From the repository root:

```bash
./scripts/check-rust.sh
```

Runs `cargo fmt --check`, `cargo clippy --all-targets -- -D warnings`, and `cargo test` locally (if Rust + `rustfmt` + `clippy` are installed) or inside the reproducible Docker sandbox (`camera-app-rust-builder:local`).

## Module Map

| File | Responsibility |
|---|---|
| `src/lib.rs` | Public Rust API (`StitchSession`, `CancellationToken`, `StitchConfig`, `StitchStats`, `PanoramaMode`, `BlendMode`) |
| `src/math.rs` | 3D camera rotations (`yaw/pitch/roll`), pinhole model, equirectangular & transverse vertical projections |
| `src/frame.rs` | Lazy EXIF-aware disk header probing, orientation-normalized decoding, streaming proxy builder, bounded LRU full-res `FrameCache` |
| `src/alignment.rs` | Coarse-to-fine ZNCC angular matching, circular pose-graph solver, 360° loop closure & gain compensation |
| `src/blend.rs` | Full-res canvas planner, streaming strip renderer (Feather & 2-band Multi-Band with vertical halo + 360° wrap) |
| `src/gpano.rs` | Immich / Google Photo Sphere GPano XMP XML builder, JPEG APP1 injector & extractor |
| `src/streaming_jpeg.rs` | Pure-Rust 16-row MCU streaming baseline JPEG encoder with built-in APP1 XMP emission |
| `src/ffi.rs` | Panic-safe `extern "C"` FFI layer matching `include/panorama_stitcher.h` |
