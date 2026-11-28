package com.patronhubdevs.intelligenthdr.settings

/**
 * Pure rule for the shared-storage permission. Scoped storage (API 29+) lets an app write and read its OWN images in Pictures with no permission;
 * API 26-28 has no scoped storage, so saving and listing need WRITE/READ_EXTERNAL_STORAGE granted at runtime (declared with maxSdkVersion=28).
 */
object StoragePolicy {
    const val LAST_LEGACY_SDK = 28
    fun needsLegacyStoragePermission(sdkInt: Int): Boolean = sdkInt <= LAST_LEGACY_SDK
    /** True when the app must ask the user before it can save or list photos. */
    fun mustRequest(sdkInt: Int, writeGranted: Boolean, readGranted: Boolean): Boolean =
        needsLegacyStoragePermission(sdkInt) && !(writeGranted && readGranted)
}
