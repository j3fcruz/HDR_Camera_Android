package com.patronhubdevs.intelligenthdr.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.patronhubdevs.intelligenthdr.settings.StoragePolicy

internal val LEGACY_STORAGE_PERMISSIONS = arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE, Manifest.permission.READ_EXTERNAL_STORAGE)

/** False only on API 26-28 while the user has not yet granted shared-storage access (see [StoragePolicy]). */
internal fun storageReady(context: Context): Boolean {
    fun granted(p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
    return !StoragePolicy.mustRequest(Build.VERSION.SDK_INT, granted(Manifest.permission.WRITE_EXTERNAL_STORAGE), granted(Manifest.permission.READ_EXTERNAL_STORAGE))
}
