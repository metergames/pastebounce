package com.metergames.pastebounce

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build

const val PLAY_PAGE = "https://play.google.com/store/apps/details?id="

/** Opens the page with the newest version. Google Play updates its own copies. Everyone else gets theirs from GitHub. */
fun newestVersion(context: Context): Intent {
    val page = if (cameFromGooglePlay(context)) PLAY_PAGE + context.packageName else context.getString(R.string.releases_page)
    return Intent(Intent.ACTION_VIEW, Uri.parse(page))
}

@Suppress("DEPRECATION")
private fun cameFromGooglePlay(context: Context): Boolean {
    val installer = if (Build.VERSION.SDK_INT >= 30) {
        context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
    } else {
        context.packageManager.getInstallerPackageName(context.packageName)
    }
    return installer == "com.android.vending"
}
