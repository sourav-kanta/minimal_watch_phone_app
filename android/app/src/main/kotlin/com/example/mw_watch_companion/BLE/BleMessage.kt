package com.example.mw_watch_companion.BLE

import android.util.Log

class BleMessageHeader (val opCode: UByte = 0u, val reqApp: UByte = 0u, val len: UByte = 0u) {

    init {
        require(len.toInt() <= BleServiceParams.maxMsgPayloadSize) {
            "BLE payload length ${len.toInt()} exceeds max ${BleServiceParams.maxMsgPayloadSize}"
        }
    }

    fun serializeHeader(): UByteArray {
        return ubyteArrayOf(BleServiceParams.msgHeaderMagic, opCode, reqApp, len)
    }

    companion object {
        fun parseHeader(bytes: UByteArray): BleMessageHeader? {
            // Return null if invalid header or doesnt start with Magic
            if(bytes.size != 4 || bytes[0] != BleServiceParams.msgHeaderMagic) {
                return null
            }
            if (bytes[3].toInt() > BleServiceParams.maxMsgPayloadSize) {
                Log.e("BleMessageHeader", "Invalid payload length: ${bytes[3].toInt()}")
                return null
            }
            return BleMessageHeader(bytes[1], bytes[2], bytes[3])
        }
    }

    fun dumpHeader() {
        Log.i("BleMessageHeader",
              "Header -> Opcode: 0x%02X, ReqApp: 0x%02X, Len: %d bytes".format(opCode.toInt(), reqApp.toInt(), len.toInt()))
    }

}

class BleMessage (val hdr: BleMessageHeader,
                  val payload: UByteArray = UByteArray(hdr.len.toInt())) {

    init {
        require(hdr.len.toInt() == payload.size) {
            "Header len (${hdr.len.toInt()}) doesnt match payload (${payload.size})"
        }
    }

    fun serializeMessage() :UByteArray{
        return hdr.serializeHeader() + payload
    }

    fun dumpMessage() {
        Log.i("BleMessage", "═══ [ Incoming BLE Message ] ═══")

        hdr.dumpHeader()

        if (payload.isEmpty()) {
            Log.i("BleMessage", "Payload: [ Empty ]")
        } else {
            val hexString = payload.joinToString(separator = ", ", prefix = "[ ", postfix = " ]") {
                "0x%02X".format(it.toInt())
            }
            Log.i("BleMessage", "Payload: $hexString")
        }
        Log.i("BleMessage", "════════════════════════════════")
    }

}
