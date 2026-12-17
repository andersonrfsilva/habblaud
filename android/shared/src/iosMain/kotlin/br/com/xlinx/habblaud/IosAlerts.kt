package br.com.xlinx.habblaud

import androidx.compose.runtime.Composable

/** Avisos do sistema (permissão pedida, resposta pronta) no iPad e no Mac. */
@Composable
internal fun iosNotificationPlatform(): NotificationPlatform =
    NotificationPlatform(false, {}, {}, { _, _ -> error("Notifications are unavailable on iOS") })
