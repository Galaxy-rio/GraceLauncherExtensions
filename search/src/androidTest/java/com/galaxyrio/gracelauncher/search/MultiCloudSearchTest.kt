package com.galaxyrio.gracelauncher.search

import android.os.CancellationSignal
import android.os.OperationCanceledException
import com.galaxyrio.gracelauncher.search.network.CloudAccount
import com.galaxyrio.gracelauncher.search.network.CloudResult
import com.galaxyrio.gracelauncher.search.network.CloudType
import com.galaxyrio.gracelauncher.search.network.SearchNetwork
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class MultiCloudSearchTest {
    private val first = CloudAccount("https://a.example.org", "alice", "test-only", CloudType.Nextcloud)
    private val second = CloudAccount("https://b.example.org", "alice", "test-only", CloudType.Nextcloud)
    private val accounts = listOf(first, second)

    private fun hit(account: CloudAccount, id: Int) = CloudResult(
        "${account.session}/$id", "report-$id.pdf", "/Reports", "application/pdf", 42, 0, false,
    )

    @Test fun identicalFilesUseTheirOwnSourceAndShareTheResultLimit() {
        val results = SearchNetwork.searchAccounts(accounts, null) { account, _ ->
            (1..10).map { hit(account, it) }
        }
        assertEquals(10, results.size)
        assertEquals((1..5).flatMap { id -> accounts.map { hit(it, id).id } }, results.map { it.id })
        assertNotEquals(results[0].folder, results[1].folder)
        assertEquals("${second.label} · /Reports", results[1].folder)
        assertFalse(results.any { it.folder.contains("test-only") })
        assertEquals("https://a.example.org/f/1", SearchNetwork.cloudUrl(accounts, results[0].id))
        assertEquals("https://b.example.org/f/1", SearchNetwork.cloudUrl(accounts, results[1].id))
        // Removing one account cannot redirect its old results to the remaining account.
        assertNull(SearchNetwork.cloudUrl(listOf(second), results[0].id))
        assertEquals("https://b.example.org/f/1", SearchNetwork.cloudUrl(listOf(second), results[1].id))
    }

    @Test fun sameHostLabelsDistinguishAccountsWithoutExposingLoginOrEndpointPath() {
        val other = CloudAccount("https://a.example.org/private", "bob", "test-only", CloudType.Nextcloud)
        val results = SearchNetwork.searchAccounts(listOf(first, other), null) { account, _ ->
            listOf(hit(account, 1))
        }
        assertEquals(listOf("Nextcloud · a.example.org #1 · /Reports", "Nextcloud · a.example.org #2 · /Reports"),
            results.map { it.folder })
    }

    @Test fun aFailedServerDoesNotHideHealthyOrEmptyResponses() {
        fun search(rows: List<CloudResult>) = SearchNetwork.searchAccounts(accounts, null) { account, _ ->
            if (account === first) throw IOException()
            rows
        }
        assertEquals(hit(second, 1).id, search(listOf(hit(second, 1))).single().id)
        assertTrue(search(emptyList()).isEmpty())
        assertThrows(IOException::class.java) {
            SearchNetwork.searchAccounts(accounts, null) { _, _ -> throw IOException() }
        }
    }

    @Test fun cancellingOneQueryStopsBothParallelLookups() {
        val signal = CancellationSignal()
        val started = CountDownLatch(2)
        val stopped = CountDownLatch(2)
        val task = FutureTask {
            SearchNetwork.searchAccounts(accounts, signal) { _, child ->
                child.setOnCancelListener { stopped.countDown() }
                started.countDown()
                stopped.await(5, TimeUnit.SECONDS)
                child.throwIfCanceled()
                emptyList()
            }
        }
        thread(isDaemon = true, name = "TestMultiCloud") { task.run() }
        try {
            assertTrue(started.await(5, TimeUnit.SECONDS))
        } finally {
            signal.cancel()
        }
        assertTrue(stopped.await(5, TimeUnit.SECONDS))
        val failure = assertThrows(ExecutionException::class.java) { task.get(5, TimeUnit.SECONDS) }
        assertTrue(failure.cause is OperationCanceledException)
    }
}
