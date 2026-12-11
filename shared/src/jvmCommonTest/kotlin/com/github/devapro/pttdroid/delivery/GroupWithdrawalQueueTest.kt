package com.github.devapro.pttdroid.delivery

import java.nio.file.Files
import java.util.UUID
import kotlin.test.*

class GroupWithdrawalQueueTest {
    @Test fun survivesOfflineRestartAndDoesNotWithdrawAnotherDevice() {
        val dir=Files.createTempDirectory("withdraw-queue").toFile()
        try {
            val command=PendingGroupWithdrawal("phone","family",UUID.randomUUID().toString(),2000)
            val first=GroupWithdrawalQueue(dir)
            assertEquals(command,first.remember(command))
            assertEquals(command,first.remember(command.copy(at=3000)))
            val second=GroupWithdrawalQueue(dir)
            assertTrue(second.pending("other").isEmpty())
            assertEquals(listOf(command),second.pending("phone"))
            assertFalse(second.complete(command.copy(at=3000)))
            assertTrue(second.complete(command))
            assertTrue(second.pending("phone").isEmpty())
        } finally { dir.deleteRecursively() }
    }
}
