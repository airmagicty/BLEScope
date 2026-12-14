package com.athanas.blescope.ble

/** Человекочитаемая расшифровка кодов GATT/соединения для журнала. */
object GattStatus {

    fun describe(status: Int): String = when (status) {
        0 -> "успех"
        133 -> "GATT_ERROR (133): устройство разорвало связь или отклонило операцию"
        137 -> "GATT_ERROR (137): устройство перестало отвечать"
        143 -> "GATT_ERROR (143): таймаут стека BLE"
        8 -> "нужна авторизация (insufficient authorization)"
        5 -> "нужно сопряжение (insufficient authentication)"
        2 -> "чтение запрещено устройством"
        3 -> "запись запрещена устройством"
        19 -> "недостаточно ресурсов стека"
        else -> "код $status"
    }
}
