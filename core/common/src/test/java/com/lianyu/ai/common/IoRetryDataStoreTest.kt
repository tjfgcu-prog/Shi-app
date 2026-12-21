package com.lianyu.ai.common

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import java.io.FileNotFoundException
import java.io.IOException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class IoRetryDataStoreTest {

    /** 前几次读/写会抛异常，之后才正常的假 DataStore。 */
    private class FlakyDataStore(
        private val failReads: Int = 0,
        private val failWrites: Int = 0,
        private val readError: () -> Throwable = { FileNotFoundException("ENOENT") }
    ) : DataStore<Preferences> {
        var readAttempts = 0
        var writeAttempts = 0

        override val data: Flow<Preferences> = flow {
            readAttempts++
            if (readAttempts <= failReads) throw readError()
            emit(emptyPreferences())
        }

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            writeAttempts++
            if (writeAttempts <= failWrites) throw IOException("disk")
            return transform(emptyPreferences())
        }
    }

    @Test
    fun readRetriesAfterFileNotFound() = runBlocking {
        val fake = FlakyDataStore(failReads = 1)
        val prefs = fake.withIoRetry().data.first()
        assertEquals(emptyPreferences(), prefs)
        assertEquals(2, fake.readAttempts)
    }

    @Test
    fun readFallsBackToEmptyPreferencesWhenRetriesRunOut() = runBlocking {
        val fake = FlakyDataStore(failReads = 100)
        val prefs = fake.withIoRetry().data.first()
        assertEquals(emptyPreferences(), prefs)
        assertEquals(4, fake.readAttempts) // 第一次 + 重试 3 次
    }

    @Test
    fun readDoesNotSwallowOtherExceptions() {
        val fake = FlakyDataStore(failReads = 1, readError = { IllegalStateException("boom") })
        assertThrows(IllegalStateException::class.java) {
            runBlocking { fake.withIoRetry().data.first() }
        }
    }

    @Test
    fun writeRetriesThenSucceeds() = runBlocking {
        val fake = FlakyDataStore(failWrites = 2)
        fake.withIoRetry().updateData { it }
        assertEquals(3, fake.writeAttempts)
    }

    @Test
    fun writeIsThrownWhenRetriesRunOut() {
        val fake = FlakyDataStore(failWrites = 100)
        assertThrows(IOException::class.java) {
            runBlocking { fake.withIoRetry().updateData { it } }
        }
        assertEquals(4, fake.writeAttempts)
    }
}
