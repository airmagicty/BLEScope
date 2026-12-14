package com.athanas.blescope.ble

/**
 * Последний увиденный рекламный пакет устройства в текущей сессии.
 * Нужен, когда карточка открыта из избранного/недавних без EXTRA_RAW,
 * а DeviceBook ещё не сохранил rawHex: клон и профиль не должны терять
 * рекламные данные только из-за способа открытия.
 */
object ScanCache {

    private const val MAX = 1000
    private val raws = LinkedHashMap<String, ByteArray>()
    private val names = LinkedHashMap<String, String>()

    @Synchronized
    fun update(address: String, name: String?, raw: ByteArray?) {
        if (raw != null && raw.isNotEmpty()) {
            raws.remove(address)
            raws[address] = raw.copyOf()
            while (raws.size > MAX) {
                val oldest = raws.keys.firstOrNull() ?: break
                raws.remove(oldest)
            }
        }
        if (!name.isNullOrBlank()) {
            names.remove(address)
            names[address] = name
            while (names.size > MAX) {
                val oldest = names.keys.firstOrNull() ?: break
                names.remove(oldest)
            }
        }
    }

    @Synchronized
    fun raw(address: String): ByteArray? = raws[address]?.copyOf()

    @Synchronized
    fun name(address: String): String? = names[address]

    @Synchronized
    fun clear() {
        raws.clear()
        names.clear()
    }
}
