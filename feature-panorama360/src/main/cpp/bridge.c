#include <jni.h>
#include <stdint.h>
#include "panorama_stitcher.h"

#define JNI(method) Java_de_falkloewert_cameraapp_feature_panorama_NativeStitcher_##method
#define SESSION ((PanoramaSessionHandle *)(intptr_t)handle)

JNIEXPORT jlong JNICALL JNI(create)(JNIEnv *env, jobject self, jint mode, jlong bytes, jfloat heading) {
    if (mode < 0 || mode > PANORAMA_MODE_PHOTO_SPHERE_360 || bytes <= 0) return 0;
    PanoramaConfigC config = {
        .mode = (PanoramaModeC)mode, .blend_mode = PANORAMA_BLEND_MULTI_BAND,
        .memory_budget_bytes = (uint64_t)bytes, .jpeg_quality = 94, .output_scale = 1.f,
        .enable_alignment = true, .enable_gain_compensation = true, .enable_360_loop_closure = true,
        // Transverse vertical frames are not equirectangular. Let the core select the right metadata.
        .write_gpano_xmp = -1, .pose_heading_deg = heading,
    };
    return (jlong)(intptr_t)panorama_session_create(&config);
}

JNIEXPORT jint JNICALL JNI(add)(JNIEnv *env, jobject self, jlong handle, jstring path,
                                jfloat yaw, jfloat pitch, jfloat roll, jfloat hfov) {
    const char *file = (*env)->GetStringUTFChars(env, path, NULL);
    if (!file) return PANORAMA_STATUS_INTERNAL_ERROR;
    PanoramaStatus status = panorama_session_add_frame_file(SESSION, file, yaw, pitch, roll, hfov);
    (*env)->ReleaseStringUTFChars(env, path, file);
    return status;
}

// Rust calls synchronously on the stitching thread. No global refs or cross-thread JNIEnv.
typedef struct {
    JNIEnv *env;
    jobject self;
    jmethodID method;
    PanoramaSessionHandle *session;
} Progress;

static void report(float value, void *data) {
    Progress *p = data;
    JNIEnv *env = p->env;
    if (!(*env)->ExceptionCheck(env)) (*env)->CallVoidMethod(env, p->self, p->method, value);
    if ((*env)->ExceptionCheck(env)) panorama_session_cancel(p->session);
}

JNIEXPORT jint JNICALL JNI(render)(JNIEnv *env, jobject self, jlong handle, jstring path, jlongArray out) {
    if ((*env)->GetArrayLength(env, out) < 7) return PANORAMA_STATUS_INVALID_ARGUMENT;
    jclass cls = (*env)->GetObjectClass(env, self);
    if (!cls) return PANORAMA_STATUS_INTERNAL_ERROR;
    Progress progress = {env, self, (*env)->GetMethodID(env, cls, "progress", "(F)V"), SESSION};
    if (!progress.method) return PANORAMA_STATUS_INTERNAL_ERROR;
    const char *file = (*env)->GetStringUTFChars(env, path, NULL);
    if (!file) return PANORAMA_STATUS_INTERNAL_ERROR;
    PanoramaStatsC stats = {0};
    PanoramaStatus status = panorama_session_stitch_to_jpeg(SESSION, file, report, &progress, &stats);
    (*env)->ReleaseStringUTFChars(env, path, file);
    if (status == PANORAMA_STATUS_OK && !(*env)->ExceptionCheck(env)) {
        jlong values[] = {stats.output_width, stats.output_height, stats.input_frame_count,
                          stats.gpano_xmp_written, stats.peak_estimated_ram_bytes,
                          stats.alignment_pairs_matched, stats.loop_closure_applied};
        (*env)->SetLongArrayRegion(env, out, 0, 7, values);
    }
    return status;
}

JNIEXPORT void JNICALL JNI(cancel)(JNIEnv *env, jobject self, jlong handle) {
    panorama_session_cancel(SESSION);
}

JNIEXPORT void JNICALL JNI(destroy)(JNIEnv *env, jobject self, jlong handle) {
    panorama_session_destroy(SESSION);
}
