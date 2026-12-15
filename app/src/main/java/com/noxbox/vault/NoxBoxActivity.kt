package com.noxbox.vault

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.remember
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.core.env.BEnvironment
import java.io.File

class NoxBoxActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ensureAllFilesPermission()

        setContent {
            val engine = remember {
                NoxVaultEngine(
                    context = applicationContext,
                    virtualPrefsDirProvider = { packageName, userId ->
                        File(BEnvironment.getUserDir(userId), "$packageName/shared_prefs")
                    },
                    killVirtualApp = { packageName, userId ->
                        try {
                            BlackBoxCore.get().stopPackage(packageName, userId)
                        } catch (_: Throwable) {}
                    },
                    launchVirtualApp = { packageName, userId, _ ->
                        BlackBoxCore.get().launchApk(packageName, userId)
                    },
                    installOrUpdateVirtualApp = { packageName, userId ->
                        try {
                            BlackBoxCore.get().installPackageAsUser(packageName, userId).success
                        } catch (_: Throwable) {
                            false
                        }
                    },
                    getVirtualAppVersionCode = { packageName ->
                        try {
                            val pkgInfo = BlackBoxCore.get().getInstalledPackages(0, 0)
                                .firstOrNull { it.packageName == packageName }
                            if (pkgInfo == null) 0L
                            else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pkgInfo.longVersionCode
                            else @Suppress("DEPRECATION") pkgInfo.versionCode.toLong()
                        } catch (_: Throwable) {
                            0L
                        }
                    }
                )
            }

            MaterialTheme(colorScheme = darkColorScheme()) {
                NoxBoxScreen(
                    engine = engine,
                    onSyncGameVersion = { game ->
                        val clones = engine.getClones(game)
                        Thread {
                            clones.forEach { clone ->
                                try {
                                    BlackBoxCore.get().installPackageAsUser(game.packageName, clone.userId)
                                } catch (_: Throwable) {}
                            }
                        }.start()
                    }
                )
            }
        }
    }

    private fun ensureAllFilesPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            try {
                val intent = Intent(
                    Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
            } catch (_: Throwable) {
                startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        }
    }
}
