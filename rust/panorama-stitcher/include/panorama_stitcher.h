#ifndef PANORAMA_STITCHER_H
#define PANORAMA_STITCHER_H

#include <stdbool.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

typedef struct PanoramaSessionHandle PanoramaSessionHandle;
typedef struct PanoramaCancelToken PanoramaCancelToken;

typedef enum PanoramaStatus {
    PANORAMA_STATUS_OK = 0,
    PANORAMA_STATUS_INVALID_ARGUMENT = 1,
    PANORAMA_STATUS_IO_ERROR = 2,
    PANORAMA_STATUS_DECODE_ERROR = 3,
    PANORAMA_STATUS_ENCODE_ERROR = 4,
    PANORAMA_STATUS_INSUFFICIENT_FRAMES = 5,
    PANORAMA_STATUS_INTERNAL_ERROR = 6,
    PANORAMA_STATUS_CANCELLED = 7
} PanoramaStatus;

typedef enum PanoramaModeC {
    PANORAMA_MODE_HORIZONTAL = 0,
    PANORAMA_MODE_VERTICAL = 1,
    PANORAMA_MODE_PHOTO_SPHERE_360 = 2
} PanoramaModeC;

typedef enum PanoramaBlendModeC {
    PANORAMA_BLEND_FEATHER = 0,
    PANORAMA_BLEND_MULTI_BAND = 1
} PanoramaBlendModeC;

typedef struct PanoramaConfigC {
    PanoramaModeC mode;
    PanoramaBlendModeC blend_mode;
    uint64_t memory_budget_bytes;
    uint8_t jpeg_quality;
    float output_scale;
    uint32_t max_output_width;
    bool enable_alignment;
    bool enable_gain_compensation;
    bool enable_360_loop_closure;
    int8_t write_gpano_xmp;
    float pose_heading_deg;
} PanoramaConfigC;

typedef struct PanoramaStatsC {
    uint32_t output_width;
    uint32_t output_height;
    uint32_t input_frame_count;
    uint32_t strips_rendered;
    uint32_t peak_cached_frames;
    uint64_t peak_estimated_ram_bytes;
    uint32_t alignment_pairs_matched;
    bool loop_closure_applied;
    bool gpano_xmp_written;
} PanoramaStatsC;

typedef void (*PanoramaProgressCallback)(float progress, void *user_data);

const char *panorama_stitcher_version(void);

PanoramaCancelToken *panorama_cancel_token_create(void);

PanoramaCancelToken *panorama_session_create_cancel_token(const PanoramaSessionHandle *session);

void panorama_cancel_token_cancel(const PanoramaCancelToken *token);

void panorama_cancel_token_reset(const PanoramaCancelToken *token);

bool panorama_cancel_token_is_cancelled(const PanoramaCancelToken *token);

void panorama_cancel_token_destroy(PanoramaCancelToken *token);

PanoramaSessionHandle *panorama_session_create(const PanoramaConfigC *config);

void panorama_session_cancel(const PanoramaSessionHandle *session);

void panorama_session_reset_cancel(const PanoramaSessionHandle *session);

PanoramaStatus panorama_session_add_frame_file(
    PanoramaSessionHandle *session,
    const char *path_utf8,
    float yaw_deg,
    float pitch_deg,
    float roll_deg,
    float hfov_deg
);

PanoramaStatus panorama_session_stitch_to_jpeg(
    PanoramaSessionHandle *session,
    const char *output_path_utf8,
    PanoramaProgressCallback progress_cb,
    void *user_data,
    PanoramaStatsC *out_stats
);

PanoramaStatus panorama_session_stitch_to_jpeg_cancellable(
    PanoramaSessionHandle *session,
    const char *output_path_utf8,
    const PanoramaCancelToken *cancel_token,
    PanoramaProgressCallback progress_cb,
    void *user_data,
    PanoramaStatsC *out_stats
);

const char *panorama_session_last_error(const PanoramaSessionHandle *session);

void panorama_session_destroy(PanoramaSessionHandle *session);

#ifdef __cplusplus
}
#endif

#endif /* PANORAMA_STITCHER_H */
