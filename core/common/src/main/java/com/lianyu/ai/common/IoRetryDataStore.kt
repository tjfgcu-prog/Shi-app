package com.lianyu.ai.common

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.retryWhen

private const val IO_RETRIES = 3
private const val IO_RETRY_DELAY_MS = 100L

/**
 * 给 DataStore 包一层容错：读写遇到 [IOException] 时自动重试几次。
 *
 * 为什么需要：DataStore 1.1.1 在文件第一次被创建的瞬间，如果读和写撞在一起（读的人刚发现文件不存在，
 * 写的人就把文件建好了），会抛 FileNotFoundException，而且没人接，直接让 App 闪退。
 * 典型场景：刚装的 App 数据是空的，第一次点设置页里的开关。重试一次就能读到刚建好的文件，不该崩溃。
 *
 * - 读：重试 3 次；还不行就给空设置（各项都是默认值），而不是让收集它的界面崩掉。其它类型的异常照常抛出。
 * - 写：重试 3 次；还不行再抛出（写失败要让调用方知道）。
 */
fun DataStore<Preferences>.withIoRetry(): DataStore<Preferences> = IoRetryDataStore(this)

private class IoRetryDataStore(private val delegate: DataStore<Preferences>) : DataStore<Preferences> {

    override val data: Flow<Preferences> = delegate.data
        .retryWhen { cause, attempt ->
            if (cause is IOException && attempt < IO_RETRIES) {
                delay(IO_RETRY_DELAY_MS * (attempt + 1))
                true
            } else {
                false
            }
        }
        .catch { cause ->
            if (cause is IOException) emit(emptyPreferences()) else throw cause
        }

    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
        var attempt = 0
        while (true) {
            try {
                return delegate.updateData(transform)
            } catch (e: IOException) {
                if (attempt >= IO_RETRIES) throw e
                attempt++
                delay(IO_RETRY_DELAY_MS * attempt)
            }
        }
    }
}
