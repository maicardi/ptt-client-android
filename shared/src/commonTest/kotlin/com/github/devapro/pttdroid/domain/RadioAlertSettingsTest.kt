package com.github.devapro.pttdroid.domain

import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.assertFalse

class RadioAlertSettingsTest {
    @Test fun foregroundMessagesAreSilentByDefault() {
        val cfg=RadioAlertSettings()
        assertFalse(cfg.shouldVibrate(false,true,false))
        assertTrue(cfg.shouldVibrate(false,false,false))
        assertTrue(cfg.shouldVibrate(true,true,false))
        assertTrue(cfg.copy(muteVibrationInForeground=false).shouldVibrate(false,true,false))
        assertFalse(cfg.copy(vibration=false).shouldVibrate(true,true,false))
        assertFalse(cfg.copy(vibrationInDnd=false).shouldVibrate(false,false,true))
    }
}
