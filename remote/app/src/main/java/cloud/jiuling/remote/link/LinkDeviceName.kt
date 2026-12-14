package cloud.jiuling.remote.link

internal fun isValidLinkDeviceName(value: String): Boolean {
    if (value.isBlank() || value.toByteArray(Charsets.UTF_8).size > 96) return false
    return value.codePoints().noneMatch { codePoint ->
        val type = Character.getType(codePoint)
        type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt()
    }
}
