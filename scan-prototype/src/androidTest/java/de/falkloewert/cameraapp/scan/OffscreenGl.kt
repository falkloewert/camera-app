package de.falkloewert.cameraapp.scan

import android.opengl.EGL14.*
import android.opengl.EGLConfig
import android.opengl.EGLExt

/** OpenGL without a window, so tests also run with the screen locked. */
internal fun <T> withGl(width: Int, height: Int, block: () -> T): T {
    val display = eglGetDisplay(EGL_DEFAULT_DISPLAY)
    check(eglInitialize(display, IntArray(2), 0, IntArray(2), 1))
    val configs = arrayOfNulls<EGLConfig>(1)
    val attributes = intArrayOf(
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_DEPTH_SIZE, 16,
        EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR, EGL_NONE,
    )
    check(eglChooseConfig(display, attributes, 0, configs, 0, 1, IntArray(1), 0))
    val context = eglCreateContext(display, configs[0], EGL_NO_CONTEXT, intArrayOf(EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE), 0)
    val surface = eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL_WIDTH, width, EGL_HEIGHT, height, EGL_NONE), 0)
    check(eglMakeCurrent(display, surface, surface, context))
    try {
        return block()
    } finally {
        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT)
        eglDestroySurface(display, surface)
        eglDestroyContext(display, context)
    }
}
