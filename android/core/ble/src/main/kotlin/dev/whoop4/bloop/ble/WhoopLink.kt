package dev.whoop4.bloop.ble

import dev.whoop4.bloop.protocol.FrameAssembler
import dev.whoop4.bloop.protocol.Framing
import dev.whoop4.bloop.protocol.HeartRateMeasurement
import dev.whoop4.bloop.protocol.WhoopUuids
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * The Whoop band over GATT: reassembles frames from the band's notify characteristics into [frames] (for the
 * sync engine and diagnostics) and parses the standard Heart Rate service into [heartRate].
 *
 * Works with WHOOP 4.0 (service 61080001…) and WHOOP 5.0 / MG (service fd4b0001…). The generation is detected
 * from the services on every connect. Callers always build 4.0 command frames; for a 5.0 band [write]
 * re-encodes them into 5.0 frames. A 5.0 band only accepts commands from a bonded phone, so connect() pairs.
 */
class WhoopLink(private val gatt: GattClient, private val log: DebugLog, private val scope: CoroutineScope) : BandLink {
    var address: String? = null

    private val _frames = MutableSharedFlow<ByteArray>(extraBufferCapacity = 20_000)
    override val frames: SharedFlow<ByteArray> = _frames
    private val _heartRate = MutableSharedFlow<HeartRateMeasurement>(extraBufferCapacity = 256)
    val heartRate: SharedFlow<HeartRateMeasurement> = _heartRate

    /** One reassembler per notify characteristic (frames from different characteristics interleave). */
    private val assemblers = java.util.concurrent.ConcurrentHashMap<UUID, FrameAssembler>()
    private var pump: Job? = null

    @Volatile override var gen5: Boolean = false
        private set
    @Volatile private var service: UUID = WhoopUuids.SERVICE
    @Volatile private var cmdTo: UUID = WhoopUuids.CMD_TO
    @Volatile private var notify: List<UUID> = listOf(WhoopUuids.CMD_FROM, WhoopUuids.DATA_FROM)

    override val isConnected: Boolean get() = gatt.connected.value
    val hasHeartRateService: Boolean get() = gatt.characteristic(WhoopUuids.HEART_RATE_SERVICE, WhoopUuids.HEART_RATE_MEASUREMENT) != null

    override suspend fun connect() {
        val a = address ?: throw GattException("no band selected")
        gatt.connect(a)
        when {
            gatt.characteristic(WhoopUuids.SERVICE, WhoopUuids.CMD_TO) != null -> {
                gen5 = false; service = WhoopUuids.SERVICE; cmdTo = WhoopUuids.CMD_TO
                notify = listOf(WhoopUuids.CMD_FROM, WhoopUuids.DATA_FROM)
            }
            gatt.characteristicByPrefix(WhoopUuids.SERVICE_5, WhoopUuids.PREFIX_5_CMD_TO) != null -> {
                gen5 = true; service = WhoopUuids.SERVICE_5
                cmdTo = gatt.characteristicByPrefix(WhoopUuids.SERVICE_5, WhoopUuids.PREFIX_5_CMD_TO)!!.uuid
                notify = WhoopUuids.PREFIXES_5_NOTIFY.mapNotNull { gatt.characteristicByPrefix(WhoopUuids.SERVICE_5, it)?.uuid }
                log.i("WHOOP 5.0 / MG detected")
                if (!gatt.ensureBonded(a)) {
                    gatt.disconnect()
                    throw GattException("WHOOP 5.0 needs to be paired with this phone. Close the official WHOOP app (or remove the band from it), " +
                        "then tap the band repeatedly until its light turns blue, and accept the pairing prompt.")
                }
            }
            else -> { gatt.disconnect(); throw GattException("this device has no Whoop service") }
        }
        assemblers.clear()
        val targets = notify.toSet()
        if (pump == null) pump = scope.launch {
            gatt.notifications.collect { (uuid, bytes) ->
                when (uuid) {
                    WhoopUuids.HEART_RATE_MEASUREMENT -> {
                        // 5.0 sends RR in ms instead of the spec's 1/1024 s (community finding); convert to 1/1024 s.
                        val m = HeartRateMeasurement.parse(bytes)
                        if (m == null) log.w("unparseable HR measurement ${bytes.hex()}")
                        else _heartRate.tryEmit(if (gen5) m.copy(rrRaw1024 = m.rrRaw1024.map { it * 1024 / 1000 }) else m)
                    }
                    else -> if (uuid in notify) assemblers.getOrPut(uuid) { FrameAssembler { _frames.tryEmit(it) } }.feed(bytes)
                }
            }
        }
        for (u in targets) gatt.enableNotifications(service, u)
        log.i("Whoop ${if (gen5) "5.0" else "4.0"} service ready (HR service ${if (hasHeartRateService) "present" else "not exposed"})")
    }

    override suspend fun disconnect() = gatt.disconnect()

    override suspend fun write(frame: ByteArray) = gatt.write(service, cmdTo, if (gen5) Framing.toGen5(frame) else frame)

    suspend fun setHeartRateNotifications(enable: Boolean) =
        gatt.enableNotifications(WhoopUuids.HEART_RATE_SERVICE, WhoopUuids.HEART_RATE_MEASUREMENT, enable)

    suspend fun rediscover() = gatt.rediscover()
}
