package com.spyderrex.unwritten.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.spyderrex.unwritten.game.GameState
import com.spyderrex.unwritten.game.LogEntry
import com.spyderrex.unwritten.game.PAGES_TO_WIN
import com.spyderrex.unwritten.game.REWRITE_COST
import com.spyderrex.unwritten.game.STRIKE_COST
import com.spyderrex.unwritten.game.originFor
import kotlinx.coroutines.delay

@Composable
fun GameScreen(vm: GameViewModel) {
    val s = vm.game
    val scale = vm.textScale
    var showJournal by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().background(Paper)) {
        StatBar(s, scale, onJournal = { showJournal = true }, onMenu = { vm.back() })

        // ---------- story
        val log = s?.log ?: emptyList()
        val listState = rememberLazyListState()
        var seen by remember { mutableIntStateOf(0) }
        LaunchedEffect(log.size) {
            if (log.isNotEmpty()) {
                val firstNew = if (seen in 1 until log.size) {
                    (seen until log.size).firstOrNull { log[it].kind == "player" || log[it].kind == "narration" } ?: (log.size - 1)
                } else log.size - 1
                if (seen == 0) listState.scrollToItem(firstNew) else listState.animateScrollToItem(firstNew)
            }
            seen = log.size
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            itemsIndexed(log) { _, e -> LogItem(e, scale) }
        }

        // ---------- busy line
        if (vm.busy) {
            var dots by remember { mutableIntStateOf(0) }
            LaunchedEffect(Unit) {
                while (true) {
                    delay(450); dots = (dots + 1) % 4
                }
            }
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = Gold, trackColor = Surface2)
            Text(
                vm.busyText.trimEnd('.') + ".".repeat(dots),
                color = Gold, fontSize = ts(14, scale), fontStyle = FontStyle.Italic,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(8.dp),
            )
        }

        // ---------- actions
        Column(
            Modifier.fillMaxWidth().background(Surface1).padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ActionArea(vm, s, scale)
        }
    }

    if (showJournal && s != null) {
        JournalDialog(s, vm, scale) { showJournal = false }
    }
}

@Composable
private fun StatBar(s: GameState?, scale: Float, onJournal: () -> Unit, onMenu: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(Surface1).padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (s != null) {
            val stats = buildAnnotatedString {
                withStyle(SpanStyle(color = if (s.ink <= 4) RedInk else InkText)) {
                    append("INK "); withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append("${s.ink}") }
                }
                append("   ")
                withStyle(SpanStyle(color = if (s.coherence <= 3) RedInk else InkText)) {
                    append("COH "); withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append("${s.coherence}") }
                }
                append("   ")
                withStyle(SpanStyle(color = Gold)) {
                    append("PAGES "); withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append("${s.pages}/$PAGES_TO_WIN") }
                }
                withStyle(SpanStyle(color = Dim)) { append("   LORE ${s.lore}") }
            }
            Text(stats, fontSize = ts(14, scale), modifier = Modifier.weight(1f))
        } else Spacer(Modifier.weight(1f))
        TextButton(onClick = onJournal) { Text("Journal", color = InkText) }
        TextButton(onClick = onMenu) { Text("Menu", color = InkText) }
    }
}

@Composable
private fun LogItem(e: LogEntry, scale: Float) {
    when (e.kind) {
        "player" -> Text(
            "> " + e.text, color = PlayerBlue, fontStyle = FontStyle.Italic, fontSize = ts(15, scale),
        )
        "editor" -> Text(
            e.text, color = RedInk, fontStyle = FontStyle.Italic, fontFamily = FontFamily.Serif,
            fontSize = ts(17, scale), lineHeight = ts(25, scale),
        )
        "system" -> Text(e.text, color = Dim, fontSize = ts(13, scale))
        else -> Text(
            e.text, color = InkText, fontFamily = FontFamily.Serif,
            fontSize = ts(17, scale), lineHeight = ts(26, scale),
        )
    }
}

@Composable
private fun ActionArea(vm: GameViewModel, s: GameState?, scale: Float) {
    if (vm.busy) {
        OutlinedButton(onClick = { vm.cancel() }, modifier = Modifier.fillMaxWidth()) {
            Text("Cancel", color = InkText)
        }
        return
    }

    val err = vm.error
    if (err != null) {
        Text(err, color = ErrOrange, fontSize = ts(14, scale))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (vm.canRetry) {
                Button(onClick = { vm.retry() }, modifier = Modifier.weight(1f)) { Text("Try again") }
            }
            if (vm.errorIsKey) {
                Button(onClick = { vm.go(Screen.SETTINGS) }, modifier = Modifier.weight(1f)) { Text("Settings") }
            }
            OutlinedButton(onClick = { vm.dismissError() }, modifier = Modifier.weight(1f)) {
                Text(if (vm.canRetry) "Dismiss" else "OK", color = InkText)
            }
        }
        if (vm.canRetry || s == null) return
    }
    if (s == null) return

    if (s.gameOver) {
        Text(vm.scoreLine(), color = Gold, fontSize = ts(14, scale), modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
        Button(onClick = { vm.endAndStartOver() }, modifier = Modifier.fillMaxWidth()) { Text("Begin a new story") }
        return
    }

    val rev = s.pendingRevision
    if (rev != null) {
        Column(
            Modifier.fillMaxWidth().background(EditorBg, RoundedCornerShape(10.dp)).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text("THE EDITOR WRITES IN THE MARGIN", color = Dim, fontSize = ts(12, scale), fontWeight = FontWeight.Bold)
            Text(rev.note, color = RedInk, fontStyle = FontStyle.Italic, fontFamily = FontFamily.Serif, fontSize = ts(16, scale))
            Text("Revision: " + rev.revision, color = InkText, fontSize = ts(14, scale))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { vm.resolveRevision(true) }, modifier = Modifier.weight(1f)) { Text("Accept (+1 Lore)") }
            Button(
                onClick = { vm.resolveRevision(false) },
                enabled = s.ink >= STRIKE_COST + 1,
                colors = ButtonDefaults.buttonColors(containerColor = RedInk, contentColor = androidx.compose.ui.graphics.Color.Black),
                modifier = Modifier.weight(1f),
            ) { Text("Strike out (-$STRIKE_COST Ink)") }
        }
        return
    }

    for (c in s.choices.take(3)) {
        Button(
            onClick = { vm.sendAction(c, false) },
            colors = ButtonDefaults.buttonColors(containerColor = ChoiceBg, contentColor = PlayerBlue),
            shape = RoundedCornerShape(8.dp),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
            modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp),
        ) {
            Text(c, fontSize = ts(15, scale), modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Start)
        }
    }

    var text by remember { mutableStateOf("") }
    var rewrite by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val canRewrite = s.ink >= REWRITE_COST + 1
    if (!canRewrite && rewrite) rewrite = false
    fun send() {
        if (text.isBlank()) return
        vm.sendAction(text, rewrite)
        text = ""; rewrite = false
        focus.clearFocus()
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it.take(400) },
            placeholder = {
                Text(
                    if (rewrite) "Edit reality: \"The guard was always asleep\"" else "Or write your own action...",
                    fontSize = ts(14, scale),
                )
            },
            textStyle = androidx.compose.ui.text.TextStyle(fontSize = ts(15, scale), color = InkText),
            maxLines = 3,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { send() }),
            modifier = Modifier.weight(1f),
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Button(
                onClick = { rewrite = !rewrite },
                enabled = canRewrite,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (rewrite) RedInk else Surface2,
                    contentColor = if (rewrite) androidx.compose.ui.graphics.Color.Black else InkText,
                ),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier.width(84.dp),
            ) { Text("Rewrite\n-$REWRITE_COST Ink", fontSize = 11.sp, textAlign = TextAlign.Center, lineHeight = 13.sp) }
            Button(
                onClick = { send() },
                enabled = text.isNotBlank(),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                modifier = Modifier.width(84.dp),
            ) { Text("Send") }
        }
    }
}

private val ErrOrange = androidx.compose.ui.graphics.Color(0xFFFFB347)

@Composable
private fun JournalDialog(s: GameState, vm: GameViewModel, scale: Float, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        confirmButton = { TextButton(onClick = onClose) { Text("Close") } },
        title = { Text("${s.name}, ${originFor(s.origin).title}", color = Gold) },
        text = {
            Box(Modifier.heightIn(max = 460.dp)) {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val body = ts(15, scale)
                    Text("Location: ${s.location.ifEmpty { "unknown" }}", fontSize = body)
                    Text("Turn ${s.turn}   |   Lost Pages ${s.pages}/7   |   Lore ${s.lore}", fontSize = body)
                    Text("Carrying", color = Gold, fontWeight = FontWeight.Bold, fontSize = body)
                    Text(if (s.inventory.isEmpty()) "(nothing)" else s.inventory.joinToString("\n") { "- $it" }, fontSize = body)
                    Text("The story so far", color = Gold, fontWeight = FontWeight.Bold, fontSize = body)
                    Text(s.summary.ifEmpty { "The Archivist hasn't filed anything yet." }, fontSize = body, fontFamily = FontFamily.Serif)
                    Text("Voices last heard", color = Gold, fontWeight = FontWeight.Bold, fontSize = body)
                    Text(
                        if (s.modelsUsed.isEmpty()) "(none yet)"
                        else s.modelsUsed.entries.joinToString("\n") { "${it.key.replaceFirstChar { c -> c.uppercase() }}: ${it.value}" },
                        fontSize = ts(13, scale), color = Dim,
                    )
                    Text("Calls today: ${vm.usedToday} / ${vm.dailyLimit}", fontSize = ts(13, scale), color = Dim)
                }
            }
        },
        containerColor = Surface1,
    )
}
