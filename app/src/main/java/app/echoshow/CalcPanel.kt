package app.echoshow

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.math.BigDecimal
import java.math.MathContext

/** Pure arithmetic for the calculator page. No eval, no network: only + - × ÷, brackets and decimals. */
object Calc {
    /** Returns the value, or null when the text is incomplete, invalid, or divides by zero. */
    fun eval(s: String): Double? {
        if (s.isBlank()) return null
        val p = Parser(s)
        return try {
            val v = p.expr()
            if (p.atEnd() && v.isFinite()) v else null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** Up to 10 significant digits, no trailing zeros, no exponent. */
    fun format(v: Double): String {
        if (!v.isFinite()) return "Error"
        return BigDecimal(v).round(MathContext(10)).stripTrailingZeros().toPlainString()
    }

    /** Recursive-descent parser. Throws IllegalArgumentException on anything it does not understand. */
    private class Parser(val s: String) {
        var i = 0
        fun atEnd() = i >= s.length
        private fun peek(): Char? = if (i < s.length) s[i] else null

        fun expr(): Double {
            var v = term()
            while (peek() == '+' || peek() == '-') {
                val op = s[i++]
                val r = term()
                v = if (op == '+') v + r else v - r
            }
            return v
        }

        fun term(): Double {
            var v = factor()
            while (peek() == '×' || peek() == '÷') {
                val op = s[i++]
                val r = factor()
                if (op == '÷') {
                    if (r == 0.0) throw IllegalArgumentException("divide by zero")
                    v /= r
                } else {
                    v *= r
                }
            }
            return v
        }

        fun factor(): Double {
            if (peek() == '-') { i++; return -factor() }
            if (peek() == '(') {
                i++
                val v = expr()
                if (peek() != ')') throw IllegalArgumentException("missing )")
                i++
                return v
            }
            return number()
        }

        fun number(): Double {
            val start = i
            while (peek()?.let { it.isDigit() || it == '.' } == true) i++
            if (start == i) throw IllegalArgumentException("number expected")
            return s.substring(start, i).toDouble()   // NumberFormatException is an IllegalArgumentException
        }
    }
}

private val KeyColor = Color(0xFF1E2630)
private val OpColor = Color(0xFF2B3A4A)
private val AccentColor = Color(0xFF1565C0)

/** Calculator page: display on the left, keypad on the right. Typing is one tap per key. */
@Composable
fun CalcPanel() {
    var expr by remember { mutableStateOf("") }
    var fresh by remember { mutableStateOf(false) }   // true right after "=": the next digit starts over
    val live = remember(expr) { Calc.eval(expr)?.let { Calc.format(it) } ?: "" }

    fun press(key: String) {
        when (key) {
            "C" -> { expr = ""; fresh = false }
            "⌫" -> { if (!fresh) expr = expr.dropLast(1) }
            "=" -> {
                Calc.eval(expr)?.let { expr = Calc.format(it); fresh = true }
            }
            "+", "-", "×", "÷" -> {
                if (fresh) { expr = live.ifEmpty { "0" }; fresh = false }
                expr += key
            }
            else -> {
                if (fresh) { expr = ""; fresh = false }
                expr += key
            }
        }
    }

    val rows = listOf(
        listOf("C", "(", ")", "÷"),
        listOf("7", "8", "9", "×"),
        listOf("4", "5", "6", "-"),
        listOf("1", "2", "3", "+"),
        listOf("⌫", "0", ".", "="),
    )

    Row(
        Modifier.fillMaxSize().background(Color(0xFF0B0F14)).padding(start = 20.dp, top = 20.dp, end = 20.dp, bottom = 36.dp),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Column(
            Modifier.weight(1f).fillMaxHeight(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.End,
        ) {
            Text(
                text = expr.ifEmpty { "0" },
                color = Color(0xFF8A97A5),
                fontSize = 26.sp,
                textAlign = TextAlign.End,
                maxLines = 2,
            )
            Text(
                text = if (fresh || live.isEmpty()) " " else "= $live",
                color = Color.White,
                fontSize = 46.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.End,
                maxLines = 1,
            )
        }
        Column(Modifier.weight(1.2f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            rows.forEach { row ->
                Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEach { key ->
                        val color = when (key) {
                            "=" -> AccentColor
                            "+", "-", "×", "÷", "C", "⌫" -> OpColor
                            else -> KeyColor
                        }
                        Box(
                            Modifier.weight(1f).fillMaxHeight()
                                .clip(RoundedCornerShape(14.dp))
                                .background(color)
                                .clickable { press(key) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(key, color = Color.White, fontSize = 30.sp)
                        }
                    }
                }
            }
        }
    }
}
