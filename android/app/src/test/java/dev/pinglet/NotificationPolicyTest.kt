package dev.pinglet

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationPolicyTest {
    @Test fun ignoresUploadProgress() {
        assertTrue(NotificationPolicy.isProgress(null, 100, 32, false, "Message sending...", "32%"))
        assertTrue(NotificationPolicy.isProgress(null, 0, 0, false, "Message sending...", "32%"))
        assertTrue(NotificationPolicy.isProgress("progress", 0, 0, true, "Uploading", ""))
    }
    @Test fun keepsMessagesAndCalls() {
        assertFalse(NotificationPolicy.isProgress("msg", 0, 0, false, "Instagram", "32%"))
        assertFalse(NotificationPolicy.isProgress("call", 100, 32, false, "Incoming call", ""))
    }
}
