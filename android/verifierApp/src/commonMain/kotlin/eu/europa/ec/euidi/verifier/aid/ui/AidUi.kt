// A6: wspólne elementy naszych ekranów: duże przyciski, formatowanie czasu.
package eu.europa.ec.euidi.verifier.aid.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

internal object AidColors {
    val Green = Color(0xFF1B7F3B)
    val Red = Color(0xFFB3261E)
    val Yellow = Color(0xFFB98900)
}

/** Duży przycisk akcji (obsługa w rękawiczkach, w terenie). */
@Composable
internal fun AidBigButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = true,
) {
    val m = modifier.fillMaxWidth().heightIn(min = 64.dp)
    val label = @Composable {
        Text(text, fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
    }
    if (primary) {
        Button(onClick = onClick, modifier = m, enabled = enabled) { label() }
    } else {
        OutlinedButton(onClick = onClick, modifier = m, enabled = enabled) { label() }
    }
}

@Composable
internal fun AidSectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
}

@OptIn(ExperimentalTime::class)
internal object AidTime {

    fun now(): Instant = Clock.System.now()

    private fun parse(iso: String?): Instant? = iso?.let { runCatching { Instant.parse(it) }.getOrNull() }

    /** „14:32” w strefie telefonu. */
    fun clock(iso: String): String {
        val t = parse(iso) ?: return iso
        val l = t.toLocalDateTime(TimeZone.currentSystemDefault())
        return "${l.hour.toString().padStart(2, '0')}:${l.minute.toString().padStart(2, '0')}"
    }

    /** „06.12 14:32” w strefie telefonu. */
    fun dayClock(iso: String): String {
        val t = parse(iso) ?: return iso
        val l = t.toLocalDateTime(TimeZone.currentSystemDefault())
        return "${l.day.toString().padStart(2, '0')}.${l.month.ordinal.plus(1).toString().padStart(2, '0')} ${clock(iso)}"
    }

    /** „nigdy” / „przed chwilą” / „25 min temu” / „7 h temu”. */
    fun ago(iso: String?, now: Instant = now()): String {
        val t = parse(iso) ?: return "nigdy"
        val min = (now - t).inWholeMinutes
        return when {
            min < 1 -> "przed chwilą"
            min < 60 -> "$min min temu"
            else -> "${min / 60} h temu"
        }
    }
}
