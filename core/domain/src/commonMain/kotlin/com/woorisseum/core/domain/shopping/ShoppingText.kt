package com.woorisseum.core.domain.shopping

/** 서버와 같은 Unicode White_Space 정규화 및 100 코드포인트 제한. 입력을 잘라 버리지 않는다. */
object ShoppingText {
    private const val spaces = "\u0009\u000A\u000B\u000C\u000D\u0020\u0085\u00A0\u1680\u2000\u2001\u2002\u2003\u2004\u2005\u2006\u2007\u2008\u2009\u200A\u2028\u2029\u202F\u205F\u3000"
    fun normalize(value: String): String = value.trim { it in spaces }
    fun optional(value: String?): String? = value?.let(::normalize)?.takeIf { it.isNotEmpty() }
    fun valid(value: String?, required: Boolean = false): Boolean {
        val text = optional(value) ?: return !required
        var count = 0
        var index = 0
        while (index < text.length) {
            val char = text[index++]
            if (char.isHighSurrogate()) {
                if (index == text.length || !text[index++].isLowSurrogate()) return false
            } else if (char.isLowSurrogate()) return false
            if (++count > 100) return false
        }
        return true
    }
}
