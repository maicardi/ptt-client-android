package com.github.devapro.pttdroid.features.main

import com.github.devapro.pttdroid.data.settings.AppSettings
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConnectionAdmissionTest {
    @Test fun adultRadioDoesNotRequireFamilyPin() {
        assertFalse(connectionBlockedByFamilyMode(AppSettings(childMode = false, familyPinVerifier = "")))
    }
    @Test fun childModeStillRequiresConfiguredPin() {
        assertTrue(connectionBlockedByFamilyMode(AppSettings(childMode = true, familyPinVerifier = "")))
        assertFalse(connectionBlockedByFamilyMode(AppSettings(childMode = true, familyPinVerifier = "configured")))
    }
}
