package de.falkloewert.cameraapp.core.media

import android.content.Context

/** Cache folder the FileProvider serves (app-v2, res/xml/file_paths.xml): the update APK, shared logs and slow-motion clips. */
const val SHARED_DIR = "shared"

fun fileAuthority(context: Context) = "${context.packageName}.files"
