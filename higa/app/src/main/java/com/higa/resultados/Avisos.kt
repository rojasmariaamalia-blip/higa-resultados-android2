package com.higa.resultados

import android.Manifest
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build

/**
 * Notificaciones con sonido, para enterarse aunque no se esté mirando el celular:
 * cuando se vence la sesión del HIGA y cuando la planilla está completa.
 * Al tocar la notificación se vuelve a la app (sin reiniciar la consulta).
 */
object Avisos {

    private const val CANAL = "avisos_higa"
    private const val PEDIDO_PERMISO = 2001

    // Cada tipo de aviso reemplaza al anterior del mismo tipo (no se acumulan).
    const val SESION = 1
    const val PLANILLA = 2
    const val CONSULTA_FRENADA = 3
    const val REVISION = 4
    const val ENVIO = 6

    /** En Android 13 o más hay que pedir permiso para mostrar notificaciones. Se pide una sola vez. */
    fun pedirPermisoSiHaceFalta(activity: Activity) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), PEDIDO_PERMISO)
        }
    }

    fun mostrar(context: Context, id: Int, titulo: String, texto: String, error: Boolean = false) {
        val gestor = context.getSystemService(NotificationManager::class.java) ?: return
        if (!gestor.areNotificationsEnabled()) return

        gestor.createNotificationChannel(
            NotificationChannel(CANAL, "Avisos de HIGA Resultados", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Sesión vencida, consulta frenada y planilla completa"
            }
        )

        // Abre la app tal como quedó (no empieza de nuevo).
        val abrirApp = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        val alTocar = abrirApp?.let {
            PendingIntent.getActivity(context, id, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

        val aviso = Notification.Builder(context, CANAL)
            .setSmallIcon(if (error) android.R.drawable.stat_notify_error else android.R.drawable.stat_sys_download_done)
            .setContentTitle(titulo)
            .setContentText(texto)
            .setStyle(Notification.BigTextStyle().bigText(texto))
            .setAutoCancel(true)
            .apply { if (alTocar != null) setContentIntent(alTocar) }
            .build()

        try {
            gestor.notify(id, aviso)
        } catch (_: SecurityException) {
            // Sin permiso de notificaciones: quedan el mensaje y el cartel dentro de la app.
        }
    }

    fun quitar(context: Context, id: Int) {
        context.getSystemService(NotificationManager::class.java)?.cancel(id)
    }
}
