package com.miui.home.widget

import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.*
import org.json.JSONArray
import org.json.JSONObject

/** Expression grammar used by theme attributes. Values come only from the current widget. */
internal class MamlExpression(private val source: String, private val variables: Map<String, Any>) {
    private var index = 0
    private var depth = 0

    fun evaluate(): Any {
        require(source.length <= 8192)
        val value = expression()
        space()
        require(index == source.length)
        return value
    }

    fun evaluateList(): List<Any> {
        require(source.length <= 8192)
        val results = mutableListOf<Any>()
        do {
            require(results.size < 256)
            results.add(expression())
        } while (take(","))
        space()
        require(index == source.length)
        return results
    }

    private fun space() {
        while (index < source.length && source[index].isWhitespace()) index++
    }

    private fun take(token: String): Boolean {
        space()
        if (!source.startsWith(token, index)) return false
        index += token.length
        return true
    }

    private fun expression(precedence: Int = 0): Any {
        require(++depth <= 48)
        var left = primary()
        while (true) {
            space()
            val op = operators.keys.firstOrNull { source.startsWith(it, index) } ?: break
            val level = operators.getValue(op)
            if (level < precedence) break
            index += op.length
            val right = expression(level + 1)
            val a = number(left)
            val b = number(right)
            left = when (op) {
                "+" -> if (left is String || right is String) text(left) + text(right) else a + b
                "-" -> a - b
                "*" -> a * b
                "/" -> if (b != 0.0) a / b else 0.0
                "%" -> if (b != 0.0) a % b else 0.0
                "&" -> (a.toLong() and b.toLong()).toDouble()
                "|" -> (a.toLong() or b.toLong()).toDouble()
                "^" -> (a.toLong() xor b.toLong()).toDouble()
                "<<" -> (a.toLong() shl b.toInt()).toDouble()
                ">>" -> (a.toLong() shr b.toInt()).toDouble()
                "{", "<" -> truth(a < b)
                "}", ">" -> truth(a > b)
                "{=", "<=" -> truth(a <= b)
                "}=", ">=" -> truth(a >= b)
                "==" -> truth(text(left) == text(right))
                "!=" -> truth(text(left) != text(right))
                "||" -> truth(a != 0.0 || b != 0.0)
                "&&", "**" -> truth(a != 0.0 && b != 0.0)
                else -> error("Unknown operator")
            }
            if (left is String) require(left.length <= 8192)
        }
        depth--
        return left
    }

    private fun primary(): Any {
        if (take("(")) {
            val value = expression()
            require(take(")"))
            return value
        }
        if (take("-")) return -number(expression(8))
        if (take("+")) return number(expression(8))
        if (take("!")) return truth(number(expression(8)) == 0.0)
        space()
        if (source[index] == '\'' || source[index] == '"') {
            val quote = source[index++]
            return buildString {
                while (index < source.length && source[index] != quote) {
                    if (source[index] == '\\' && index + 1 < source.length) index++
                    append(source[index++])
                }
                require(index < source.length)
                index++
            }
        }
        val prefix = source[index]
        if (prefix == '#' || prefix == '@') index++
        if (prefix == '$') {
            index++
            if (source.getOrNull(index) == '$') index++
        }
        val start = index
        while (index < source.length && (source[index].isLetterOrDigit() || source[index] in "_.")) index++
        require(index > start)
        val token = source.substring(start, index)
        if (take("(")) {
            val args = mutableListOf<Any>()
            if (!take(")")) {
                do { args += expression() } while (take(","))
                require(take(")"))
            }
            return call(token, args)
        }
        val value = variables[token] ?: when {
            prefix == '@' || prefix == '$' -> ""
            token == "true" -> 1.0
            token.startsWith("0x", true) -> token.drop(2).toLongOrNull(16)?.toDouble() ?: 0.0
            else -> token.toDoubleOrNull() ?: 0.0
        }
        val resolved = if (take("[")) {
            val position = number(expression()).toInt()
            require(take("]"))
            (value as? List<*>)?.getOrNull(position) ?: 0.0
        } else value
        return if (resolved is Number) resolved.toDouble() else resolved
    }

    private fun call(function: String, args: List<Any>): Any {
        fun n(i: Int) = number(args.getOrNull(i))
        fun s(i: Int) = text(args.getOrNull(i))
        return when (function) {
            "ifelse" -> {
                for (i in 0 until args.lastIndex step 2) if (n(i) != 0.0) return args[i + 1]
                args.lastOrNull() ?: 0.0
            }
            "min" -> args.minOfOrNull(::number) ?: 0.0
            "max" -> args.maxOfOrNull(::number) ?: 0.0
            "abs" -> abs(n(0))
            "sin" -> sin(n(0))
            "cos" -> cos(n(0))
            "floor" -> floor(n(0))
            "ceil" -> ceil(n(0))
            "round" -> round(n(0))
            "int" -> n(0).toInt().toDouble()
            "float", "double", "num" -> n(0)
            "sign" -> sign(n(0))
            "log" -> ln(n(0))
            "log10" -> log10(n(0))
            "tan" -> tan(n(0))
            "asin" -> asin(n(0))
            "acos" -> acos(n(0))
            "atan" -> atan(n(0))
            "atan2" -> atan2(n(0), n(1))
            "clamp" -> n(0).coerceIn(n(1), n(2))
            "rand" -> Math.random()
            "argb" -> {
                fun channel(index: Int) = n(index).toInt().coerceIn(0, 255)
                ((channel(0) shl 24) or (channel(1) shl 16) or (channel(2) shl 8) or channel(3)).toDouble()
            }
            "pow" -> n(0).pow(n(1))
            "sqrt" -> sqrt(n(0).coerceAtLeast(0.0))
            "eq" -> truth(n(0) == n(1))
            "ne" -> truth(n(0) != n(1))
            "eqs" -> truth(s(0) == s(1))
            "lt" -> truth(n(0) < n(1))
            "le" -> truth(n(0) <= n(1))
            "gt" -> truth(n(0) > n(1))
            "ge" -> truth(n(0) >= n(1))
            "not" -> truth(n(0) == 0.0)
            "and" -> truth(args.all { number(it) != 0.0 })
            "or" -> truth(args.any { number(it) != 0.0 })
            "strLen", "len" -> ((args.firstOrNull() as? List<*>)?.size ?: s(0).length).toDouble()
            "strTrim" -> s(0).trim()
            "strStartsWith" -> truth(s(0).startsWith(s(1)))
            "strEndsWith" -> truth(s(0).endsWith(s(1)))
            "strIndexOf" -> s(0).indexOf(s(1)).toDouble()
            "strLastIndexOf" -> s(0).lastIndexOf(s(1)).toDouble()
            "strReplaceFirst" -> s(0).replaceFirst(s(1), s(2)).take(8192)
            "strReplace", "strReplaceAll" -> {
                val text = s(0).take(8192)
                val needle = s(1)
                val replacement = s(2)
                if (needle.isEmpty()) return text
                require(text.length.toLong() / needle.length * replacement.length <= 65536)
                text.replace(needle, replacement).take(8192)
            }
            "substr" -> {
                val input = s(0)
                val offset = n(1).toInt()
                val start = (if (offset < 0) input.length + offset else offset).coerceIn(0, input.length)
                if (args.size == 2) input.substring(start)
                else input.substring(start, start + n(2).toInt().coerceIn(0, input.length - start))
            }
            "isnull" -> truth(args.firstOrNull() == null || s(0).isEmpty())
            "strToJson" -> runCatching { JSONObject(s(0).take(8192)) }.getOrNull() ?: ""
            "jsonGetInt" -> (args.firstOrNull() as? JSONObject)?.optInt(s(1), 0)?.toDouble() ?: 0.0
            "jsonGetString" -> (args.firstOrNull() as? JSONObject)?.optString(s(1), "").orEmpty()
            "jsonGetBoolean" -> truth((args.firstOrNull() as? JSONObject)?.optBoolean(s(1), false) == true)
            "jsonGetObject" -> (args.firstOrNull() as? JSONObject)?.optJSONObject(s(1)) ?: ""
            "jsonGetArray" -> (args.firstOrNull() as? JSONObject)?.optJSONArray(s(1)) ?: ""
            "jsonArrayGetIndex" -> (args.firstOrNull() as? JSONArray)?.opt(n(1).toInt()) ?: ""
            "strContains" -> truth(s(0).contains(s(1)))
            "strToUpperCase" -> s(0).uppercase(Locale.getDefault())
            "strToLowerCase" -> s(0).lowercase(Locale.getDefault())
            "strIsEmpty" -> truth(s(0).isEmpty())
            "formatDate" -> SimpleDateFormat(s(0).take(128), Locale.getDefault()).format(Date(n(1).toLong()))
            "formatFloat", "formatInt" -> DecimalFormat(s(0).take(64)).format(n(1))
            "digit" -> (abs(n(0)).toLong() / 10.0.pow((n(1) - 1).coerceIn(0.0, 12.0)).toLong() % 10).toDouble()
            else -> 0.0
        }
    }

    companion object {
        private val operators = linkedMapOf(
            "||" to 1, "&&" to 2, "**" to 2, "!=" to 3, "==" to 3, "<=" to 4, ">=" to 4,
            "<<" to 4, ">>" to 4, "&" to 2, "|" to 1, "^" to 2,
            "{=" to 4, "}=" to 4, "{" to 4, "}" to 4, "<" to 4, ">" to 4,
            "+" to 5, "-" to 5, "*" to 6, "/" to 6, "%" to 6
        )

        fun number(value: Any?): Double = when (value) {
            is Number -> value.toDouble()
            is String -> value.toDoubleOrNull() ?: 0.0
            else -> 0.0
        }

        fun text(value: Any?): String = when {
            value == null -> ""
            value is Double && value == value.toLong().toDouble() -> value.toLong().toString()
            else -> value.toString()
        }

        private fun truth(value: Boolean) = if (value) 1.0 else 0.0
    }
}
