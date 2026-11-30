package dev.whoop4.bloop.protocol

/** Command numbers. Only those marked verified in docs/STATUS.md may be sent (see [Commands]). */
object CommandNumber {
    const val SET_CLOCK = 0x0A
    const val GET_CLOCK = 0x0B
    const val ABORT_HISTORICAL_TRANSMITS = 0x14
    const val SEND_HISTORICAL_DATA = 0x16
    const val HISTORICAL_DATA_RESULT = 0x17
    /** WHOOP 5.0: sent before SEND_HISTORICAL_DATA (whoop-vault's drain sequence); EXIT afterwards. */
    const val ENTER_HIGH_FREQ_SYNC = 0x60
    const val EXIT_HIGH_FREQ_SYNC = 0x61
}

/**
 * Builders for the verified, non-destructive command set. This is the only way Bloop produces command
 * frames: there is deliberately no "send arbitrary bytes" path (unlike the debug monitor).
 */
object Commands {
    private fun cmd(c: Int, data: ByteArray = ByteArray(0)) = Framing.frame(PacketType.COMMAND, 0, c, data)

    /** SET_CLOCK: [u32 LE unix seconds][0x01]. The 5th byte is required; 4-byte payloads are silently ignored. */
    fun setClock(epochSeconds: Long): ByteArray = cmd(CommandNumber.SET_CLOCK, Framing.u32le(epochSeconds) + byteArrayOf(0x01))

    /** GET_CLOCK: 1-byte payload; answers only while a historical transmit is active. */
    fun getClock(): ByteArray = cmd(CommandNumber.GET_CLOCK, byteArrayOf(0x00))

    /** Starts a historical transmit (and enables COMMAND_RESPONSEs). */
    fun sendHistoricalData(): ByteArray = cmd(CommandNumber.SEND_HISTORICAL_DATA, byteArrayOf(0x00))

    /** Stops an active historical transmit. */
    fun abortHistoricalTransmits(): ByteArray = cmd(CommandNumber.ABORT_HISTORICAL_TRANSMITS)

    /**
     * ACK for a HISTORY_END batch: [0x01][trim u32 LE][0u32]. This lets the band discard the batch,
     * so it must only be sent after the batch is safely stored.
     */
    fun historicalDataResult(trim: Long): ByteArray =
        cmd(CommandNumber.HISTORICAL_DATA_RESULT, byteArrayOf(0x01) + Framing.u32le(trim) + Framing.u32le(0))

    // ---- WHOOP 5.0 (return 5.0 frames). Sources: whoop-vault (drain sequence) and LeonardSEO/wearable5.0 (ACK).
    private fun cmd5(c: Int, data: ByteArray = ByteArray(0)) = Framing.frame5(PacketType.COMMAND, 0, c, data)

    /** SET_CLOCK (id 10, still accepted by 5.0 per whoop-vault): [u32 LE Unix s][0x00 = UTC]. */
    fun setClock5(epochSeconds: Long): ByteArray = cmd5(CommandNumber.SET_CLOCK, Framing.u32le(epochSeconds) + byteArrayOf(0x00))
    fun enterHighFreqSync5(): ByteArray = cmd5(CommandNumber.ENTER_HIGH_FREQ_SYNC)
    fun exitHighFreqSync5(): ByteArray = cmd5(CommandNumber.EXIT_HIGH_FREQ_SYNC)
    fun sendHistoricalData5(): ByteArray = cmd5(CommandNumber.SEND_HISTORICAL_DATA)
    fun abortHistoricalTransmits5(): ByteArray = cmd5(CommandNumber.ABORT_HISTORICAL_TRANSMITS)

    /** 5.0 ACK: [0x01] + the 8-byte HISTORY_END token echoed verbatim. Only after the batch is stored. */
    fun historicalDataResult5(token: ByteArray): ByteArray {
        require(token.size == 8) { "HISTORY_END token must be 8 bytes" }
        return cmd5(CommandNumber.HISTORICAL_DATA_RESULT, byteArrayOf(0x01) + token)
    }
}
