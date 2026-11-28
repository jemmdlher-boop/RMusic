package com.rmusic.player.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build

/** Receives the result of the PackageInstaller session started by [UpdateClient.install]. */
class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                else @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                if (confirm != null) {
                    UpdateClient.installStatus.value = "confirm"
                    context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            PackageInstaller.STATUS_SUCCESS -> UpdateClient.installStatus.value = "ok"
            PackageInstaller.STATUS_FAILURE_ABORTED -> UpdateClient.installStatus.value = "error:Instalación cancelada."
            else -> {
                val reason = when (status) {
                    PackageInstaller.STATUS_FAILURE_CONFLICT -> "Conflicto con la versión instalada (firma distinta)."
                    PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "La APK no es compatible con este teléfono."
                    PackageInstaller.STATUS_FAILURE_STORAGE -> "No hay espacio suficiente."
                    PackageInstaller.STATUS_FAILURE_INVALID -> "La APK no es válida."
                    PackageInstaller.STATUS_FAILURE_BLOCKED -> "El sistema bloqueó la instalación."
                    else -> intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "Error desconocido."
                }
                UpdateClient.installStatus.value = "error:$reason"
            }
        }
    }
}
