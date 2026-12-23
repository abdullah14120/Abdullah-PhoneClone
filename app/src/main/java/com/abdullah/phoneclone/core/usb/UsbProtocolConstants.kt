package com.abdullah.phoneclone.core.usb

object UsbProtocolConstants {
    // معرّفات Android Open Accessory (AOA) الخاصة بتطبيقنا
    const val AOA_MANUFACTURER = "com.abdullah.phoneclone"
    const val AOA_MODEL = "PHONECLONE_USB"
    const val AOA_DESCRIPTION = "PhoneClone Direct USB-C Transfer"
    const val AOA_VERSION = "1.0"
    const val AOA_URI = "https://github.com/abdullah14120"
    const val AOA_SERIAL = "PC-USB-01"

    // أوامر بروتوكول AOA القياسية
    const val AOA_REQ_GET_PROTOCOL = 51 // 0x33
    const val AOA_REQ_SEND_STRING = 52  // 0x34
    const val AOA_REQ_START = 53        // 0x35

    // معرّفات Google AOA القياسية بعد تحوّل الهاتف الثاني إلى وضع Accessory
    const val GOOGLE_VID = 0x18D1
    val AOA_PIDS = setOf(0x2D00, 0x2D01, 0x2D04, 0x2D05)

    // الحد الأقصى لحزمة نواة أندرويد f_accessory (مستخلص من UsbHostDispatcher و UsbAccessoryDispatcher = 0x4000)
    const val MAX_USB_PACKET_SIZE = 16384
    const val FRAME_HEADER_SIZE = 12
    const val MAX_FRAME_PAYLOAD_SIZE = MAX_USB_PACKET_SIZE - FRAME_HEADER_SIZE // 16372 bytes

    // ترويسة التأطير الثنائي للجسر (TCP-over-USB Multiplexer)
    const val FRAME_MAGIC: Short = 0x5043 // "PC"

    const val TYPE_HELLO: Byte = 1
    const val TYPE_OPEN: Byte = 2
    const val TYPE_OPEN_OK: Byte = 3
    const val TYPE_OPEN_FAIL: Byte = 4
    const val TYPE_DATA: Byte = 5
    const val TYPE_CLOSE: Byte = 6
    const val TYPE_PING: Byte = 7
    const val TYPE_PONG: Byte = 8

    // مهلة القراءة/الكتابة لـ bulkTransfer (مللي ثانية)
    const val BULK_READ_TIMEOUT_MS = 1500
    const val BULK_WRITE_TIMEOUT_MS = 10_000
}
