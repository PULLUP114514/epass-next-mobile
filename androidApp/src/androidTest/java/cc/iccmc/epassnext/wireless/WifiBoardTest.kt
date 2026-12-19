package cc.iccmc.epassnext.wireless

import android.bluetooth.BluetoothManager
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import cc.iccmc.epassnext.manager.MainActivity
import kotlinx.coroutines.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID
import kotlin.random.Random

class WifiBoardTest {
    @Test fun roundTrip() {
        val address = InstrumentationRegistry.getArguments().getString("epassAddress")
        assumeTrue(!address.isNullOrBlank())
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val adapter = activity.getSystemService(BluetoothManager::class.java).adapter
                NextWireless.connect(activity, NearbyBmc(adapter.getRemoteDevice(address!!), "ePass", null, connectable = true))
            }
            try {
                runBlocking {
                    withContext(Dispatchers.Main) {
                        withTimeout(30000) { while (NextWireless.busy) delay(100) }
                        check(NextWireless.identity != null) { NextWireless.pairing.message }
                    }
                    val context = InstrumentationRegistry.getInstrumentation().targetContext
                    NextWireless.withManagementWifi(context) { http ->
                        withContext(Dispatchers.IO) {
                            val caps = http.capabilities()
                            val frame = caps.getInt("files_burst_size")
                            val count = caps.getInt("files_batch")
                            fun batch(body: ByteArray, limit: Int) = http.request("POST", "/v1/files/batch", body, limit)
                            val data = Random.nextBytes(1048576)
                            val path = "/tmp/epass-" + UUID.randomUUID()
                            val start = SystemClock.elapsedRealtime()
                            http.files.writeAtomic(path, data.copyOf(65536))
                            try {
                                Log.i("WifiBoard", "atomic 65536 verifiedMs=" + (SystemClock.elapsedRealtime() - start))
                                check(http.files.readFile(path, data.size).contentEquals(data.copyOf(65536)))
                            } finally { http.files.remove(path) }
                            val begin = SystemClock.elapsedRealtime()
                            var created = false
                            try {
                                http.files.writeStagedFile(path, data.size.toLong(), frame, count, ::batch,
                                    { offset, n -> data.copyOfRange(offset.toInt(), offset.toInt() + n) },
                                    { _, _ -> created = true }, verifyReadback = false)
                                val middle = SystemClock.elapsedRealtime()
                                var pos = 0
                                http.files.readPackageFile(path, data.size.toLong(), frame, count, ::batch) { chunk ->
                                    check(chunk.contentEquals(data.copyOfRange(pos, pos + chunk.size)))
                                    pos += chunk.size
                                }
                                check(pos == data.size)
                                val end = SystemClock.elapsedRealtime()
                                Log.i("WifiBoard", "bytes=$pos uploadMs=${middle-begin} downloadMs=${end-middle}")
                            } finally { if (created) http.files.remove(path) }
                        }
                    }
                }
            } finally { scenario.onActivity { NextWireless.disconnect() } }
        }
    }
}
