package com.don

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets

object ProtobufCodec {

    fun writeVarint(out: ByteArrayOutputStream, value: Int) {
        var v = value
        while ((v and 0x7F.inv()) != 0) {
            out.write((v and 0x7F) or 0x80)
            v = v ushr 7
        }
        out.write(v and 0x7F)
    }

    fun writeTag(out: ByteArrayOutputStream, fieldNumber: Int, wireType: Int) {
        writeVarint(out, (fieldNumber shl 3) or wireType)
    }

    fun writeIntField(out: ByteArrayOutputStream, fieldNumber: Int, value: Int) {
        writeTag(out, fieldNumber, 0)
        writeVarint(out, value)
    }

    fun writeStringField(out: ByteArrayOutputStream, fieldNumber: Int, value: String) {
        val bytes = value.toByteArray(StandardCharsets.UTF_8)
        writeBytesField(out, fieldNumber, bytes)
    }

    fun writeBytesField(out: ByteArrayOutputStream, fieldNumber: Int, value: ByteArray) {
        writeTag(out, fieldNumber, 2)
        writeVarint(out, value.size)
        out.write(value)
    }

    fun frameMessage(payload: ByteArray): ByteArray {
        val framed = ByteArrayOutputStream()
        writeVarint(framed, payload.size)
        framed.write(payload)
        return framed.toByteArray()
    }

    fun readVarint(input: InputStream): Int {
        var result = 0
        var shift = 0
        while (shift < 32) {
            val b = input.read()
            if (b == -1) return -1
            result = result or ((b and 0x7F) shl shift)
            if ((b and 0x80) == 0) {
                return result
            }
            shift += 7
        }
        throw IllegalStateException("Malformed varint")
    }

    fun readFramedMessage(input: InputStream): ByteArray? {
        val length = readVarint(input)
        if (length <= 0) return null
        val buffer = ByteArray(length)
        var readTotal = 0
        while (readTotal < length) {
            val count = input.read(buffer, readTotal, length - readTotal)
            if (count == -1) return null
            readTotal += count
        }
        return buffer
    }

    // Pairing Protocol (Port 6467)
    fun buildPairingRequest(serviceName: String, clientName: String): ByteArray {
        val req = ByteArrayOutputStream().apply {
            writeStringField(this, 1, serviceName)
            writeStringField(this, 2, clientName)
        }.toByteArray()

        val msg = ByteArrayOutputStream().apply {
            writeIntField(this, 1, 2)
            writeIntField(this, 2, 200)
            writeBytesField(this, 10, req)
        }.toByteArray()
        return frameMessage(msg)
    }

    fun buildPairingOption(): ByteArray {
        val encoding = ByteArrayOutputStream().apply {
            writeIntField(this, 1, 3)
            writeIntField(this, 2, 6)
        }.toByteArray()

        val option = ByteArrayOutputStream().apply {
            writeBytesField(this, 1, encoding)
            writeIntField(this, 3, 1)
        }.toByteArray()

        val msg = ByteArrayOutputStream().apply {
            writeIntField(this, 1, 2)
            writeIntField(this, 2, 200)
            writeBytesField(this, 20, option)
        }.toByteArray()
        return frameMessage(msg)
    }

    fun buildPairingConfiguration(): ByteArray {
        val encoding = ByteArrayOutputStream().apply {
            writeIntField(this, 1, 3)
            writeIntField(this, 2, 6)
        }.toByteArray()

        val config = ByteArrayOutputStream().apply {
            writeBytesField(this, 1, encoding)
            writeIntField(this, 2, 1)
        }.toByteArray()

        val msg = ByteArrayOutputStream().apply {
            writeIntField(this, 1, 2)
            writeIntField(this, 2, 200)
            writeBytesField(this, 30, config)
        }.toByteArray()
        return frameMessage(msg)
    }

    fun buildPairingSecret(secretHash: ByteArray): ByteArray {
        val secret = ByteArrayOutputStream().apply {
            writeBytesField(this, 1, secretHash)
        }.toByteArray()

        val msg = ByteArrayOutputStream().apply {
            writeIntField(this, 1, 2)
            writeIntField(this, 2, 200)
            writeBytesField(this, 40, secret)
        }.toByteArray()
        return frameMessage(msg)
    }

    // Remote Control Protocol (Port 6466)
    fun buildRemoteConfigure(clientName: String, packageName: String): ByteArray {
        val deviceInfo = ByteArrayOutputStream().apply {
            writeStringField(this, 1, clientName)
            writeStringField(this, 2, "OmniRemote")
            writeIntField(this, 3, 1)
            writeStringField(this, 4, "1")
            writeStringField(this, 5, packageName)
            writeStringField(this, 6, "2.0.0")
        }.toByteArray()

        val configure = ByteArrayOutputStream().apply {
            writeIntField(this, 1, 622)
            writeBytesField(this, 2, deviceInfo)
        }.toByteArray()

        val msg = ByteArrayOutputStream().apply {
            writeBytesField(this, 1, configure)
        }.toByteArray()
        return frameMessage(msg)
    }

    fun buildRemoteSetActive(): ByteArray {
        val setActive = ByteArrayOutputStream().apply {
            writeIntField(this, 1, 622)
        }.toByteArray()

        val msg = ByteArrayOutputStream().apply {
            writeBytesField(this, 2, setActive)
        }.toByteArray()
        return frameMessage(msg)
    }

    fun buildPingResponse(val1: Int): ByteArray {
        val pong = ByteArrayOutputStream().apply {
            writeIntField(this, 1, val1)
        }.toByteArray()

        val msg = ByteArrayOutputStream().apply {
            writeBytesField(this, 9, pong)
        }.toByteArray()
        return frameMessage(msg)
    }

    fun buildKeyInject(keyCode: Int, direction: Int): ByteArray {
        val keyInject = ByteArrayOutputStream().apply {
            writeIntField(this, 1, keyCode)
            writeIntField(this, 2, direction)
        }.toByteArray()

        val msg = ByteArrayOutputStream().apply {
            writeBytesField(this, 10, keyInject)
        }.toByteArray()
        return frameMessage(msg)
    }

    fun buildImeBatchEdit(text: String): ByteArray {
        val imeObj = ByteArrayOutputStream().apply {
            writeIntField(this, 1, 0)
            writeIntField(this, 2, 0)
            writeStringField(this, 3, text)
        }.toByteArray()

        val editInfo = ByteArrayOutputStream().apply {
            writeIntField(this, 1, 1)
            writeBytesField(this, 2, imeObj)
        }.toByteArray()

        val batchEdit = ByteArrayOutputStream().apply {
            writeIntField(this, 1, 1)
            writeIntField(this, 2, 1)
            writeBytesField(this, 3, editInfo)
        }.toByteArray()

        val msg = ByteArrayOutputStream().apply {
            writeBytesField(this, 20, batchEdit)
        }.toByteArray()
        return frameMessage(msg)
    }

    // RemoteAppLinkLaunchRequest (field 90 in RemoteMessage) for One-Touch OTT App Launch
    fun buildAppLinkLaunch(deepLinkUrl: String): ByteArray {
        val launchReq = ByteArrayOutputStream().apply {
            writeStringField(this, 1, deepLinkUrl)
        }.toByteArray()

        val msg = ByteArrayOutputStream().apply {
            writeBytesField(this, 90, launchReq)
        }.toByteArray()
        return frameMessage(msg)
    }
}
