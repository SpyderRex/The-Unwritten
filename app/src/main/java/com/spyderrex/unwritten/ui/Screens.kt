package com.spyderrex.unwritten.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.spyderrex.unwritten.game.ORIGINS
import com.spyderrex.unwritten.game.Prompts

// ------------------------------------------------------------------ title
@Composable
fun TitleScreen(vm: GameViewModel) {
    val scale = vm.textScale
    Column(
        Modifier.fillMaxSize().background(Paper).padding(28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            "THE\nUNWRITTEN", color = Gold, fontSize = 46.sp, lineHeight = 52.sp,
            fontWeight = FontWeight.Bold, fontFamily = FontFamily.Serif, textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(14.dp))
        Text(
            "You woke up inside an unfinished novel.\nOne author wants you erased. One wants to see what you do.",
            color = Dim, fontSize = ts(15, scale), textAlign = TextAlign.Center, fontFamily = FontFamily.Serif,
        )
        Spacer(Modifier.height(36.dp))
        val btn = Modifier.fillMaxWidth().height(52.dp)
        Button(onClick = { vm.continueGame() }, enabled = vm.hasSave, modifier = btn) {
            Text("Continue the story", fontSize = ts(16, scale))
        }
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = { vm.go(Screen.NEW) }, modifier = btn,
            colors = ButtonDefaults.buttonColors(containerColor = Surface2, contentColor = InkText),
        ) { Text("Begin a new story", fontSize = ts(16, scale)) }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(onClick = { vm.go(Screen.SETTINGS) }, modifier = btn) {
            Text("Settings and API key", color = InkText, fontSize = ts(16, scale))
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(onClick = { vm.go(Screen.HELP) }, modifier = btn) {
            Text("How to play", color = InkText, fontSize = ts(16, scale))
        }
        Spacer(Modifier.height(24.dp))
        Text(
            (if (vm.apiKey.isBlank()) "API key: not set" else "API key: set") +
                "   |   calls today: ${vm.usedToday} / ${vm.dailyLimit}",
            color = if (vm.apiKey.isBlank()) RedInk else Dim, fontSize = 13.sp, textAlign = TextAlign.Center,
        )
    }
}

// ------------------------------------------------------------------ new game
@Composable
fun NewGameScreen(vm: GameViewModel) {
    val scale = vm.textScale
    var name by remember { mutableStateOf("") }
    var origin by remember { mutableStateOf("margin") }
    var confirm by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().background(Paper).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Who are you?", color = Gold, fontSize = ts(20, scale), fontWeight = FontWeight.Bold)
        OutlinedTextField(
            value = name, onValueChange = { name = it.take(40) }, singleLine = true,
            placeholder = { Text("Your character's name") }, modifier = Modifier.fillMaxWidth(),
        )
        Text("Where did you come from?", color = Gold, fontSize = ts(20, scale), fontWeight = FontWeight.Bold)
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            for (o in ORIGINS) {
                val selected = o.key == origin
                Column(
                    Modifier.fillMaxWidth()
                        .background(if (selected) Color(0xFF4A3214) else Surface1, RoundedCornerShape(10.dp))
                        .border(1.dp, if (selected) Gold else Color.Transparent, RoundedCornerShape(10.dp))
                        .clickable { origin = o.key }
                        .padding(14.dp),
                ) {
                    Text(o.title, color = if (selected) Gold else InkText, fontWeight = FontWeight.Bold, fontSize = ts(17, scale))
                    Text(o.blurb, color = InkText, fontSize = ts(14, scale))
                    Text(
                        "Starts with ${o.ink} Ink, ${o.coherence} Coherence" + (if (o.lore > 0) ", ${o.lore} Lore" else ""),
                        color = Dim, fontSize = ts(12, scale),
                    )
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = { vm.back() }, modifier = Modifier.weight(0.4f).height(52.dp)) {
                Text("Back", color = InkText)
            }
            Button(
                onClick = { if (vm.hasSave) confirm = true else vm.startNewGame(name, origin) },
                modifier = Modifier.weight(0.6f).height(52.dp),
            ) { Text("Open the book", fontSize = ts(16, scale)) }
        }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Start over?") },
            text = { Text("Your saved story will be replaced.") },
            confirmButton = {
                TextButton(onClick = { confirm = false; vm.startNewGame(name, origin) }) { Text("Yes, start over", color = RedInk) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
            containerColor = Surface1,
        )
    }
}

// ------------------------------------------------------------------ settings
@Composable
fun SettingsScreen(vm: GameViewModel) {
    val scale = vm.textScale
    var keyText by remember { mutableStateOf(vm.apiKey) }
    var showKey by remember { mutableStateOf(false) }
    var limitText by remember { mutableStateOf(vm.dailyLimit.toString()) }
    var picking by remember { mutableStateOf<String?>(null) }
    val small = ts(13, scale)

    Column(Modifier.fillMaxSize().background(Paper)) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionTitle("OpenRouter API key", scale)
            Text(
                "Paste your key (it starts with sk-or-). It is stored only on this phone, in the app's private storage.",
                color = Dim, fontSize = small,
            )
            OutlinedTextField(
                value = keyText, onValueChange = { keyText = it }, singleLine = true,
                placeholder = { Text("sk-or-v1-...") },
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = showKey, onCheckedChange = { showKey = it })
                Text("Show key", color = Dim, fontSize = small)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { vm.saveKey(keyText) }, modifier = Modifier.weight(1f)) { Text("Save key") }
                Button(
                    onClick = { vm.testKey(keyText) }, modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(containerColor = Surface2, contentColor = InkText),
                ) { Text("Test key") }
            }
            if (vm.keyStatus.isNotEmpty()) {
                Text(
                    vm.keyStatus, fontSize = ts(14, scale),
                    color = when {
                        vm.keyStatus.startsWith("Key works") -> Color(0xFF7DDC7D)
                        vm.keyStatus.startsWith("Key saved") || vm.keyStatus.startsWith("Checking") -> InkText
                        else -> RedInk
                    },
                )
            }

            HorizontalDivider(color = Surface2)
            SectionTitle("Daily call limit", scale)
            Text(
                "Used today: ${vm.usedToday} of ${vm.dailyLimit}. Resets at midnight UTC (6 pm Central). " +
                    "Keep this at or below your OpenRouter allowance.",
                color = Dim, fontSize = small,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = limitText, onValueChange = { v -> limitText = v.filter { it.isDigit() }.take(6) },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = { vm.saveLimit(limitText) }) { Text("Set limit") }
            }

            HorizontalDivider(color = Surface2)
            SectionTitle("The three voices", scale)
            Text(
                "${vm.models.size} free models known. Each voice falls back on the others if its model fails. " +
                    "Gemma and Nemotron models are skipped.",
                color = Dim, fontSize = small,
            )
            if (vm.modelStatus.isNotEmpty()) Text(vm.modelStatus, color = InkText, fontSize = small)
            OutlinedButton(onClick = { vm.refreshModels() }, modifier = Modifier.fillMaxWidth()) {
                Text("Refresh free models from OpenRouter", color = InkText)
            }
            for ((role, label) in listOf(
                "narrator" to "Narrator (writes the world)",
                "editor" to "Editor (the rival who revises you)",
                "archivist" to "Archivist (memory and epilogues)",
            )) {
                Text(label, color = InkText, fontSize = ts(14, scale))
                OutlinedButton(onClick = { picking = role }, modifier = Modifier.fillMaxWidth()) {
                    Text(vm.roles[role].orEmpty().ifEmpty { "(choose a model)" }, color = PlayerBlue, fontSize = 13.sp)
                }
            }

            HorizontalDivider(color = Surface2)
            SectionTitle("Text size", scale)
            Slider(
                value = vm.textScale, onValueChange = { vm.changeTextScale(it) },
                valueRange = 0.8f..1.5f, steps = 13,
            )
            Text("The story reads like this.", fontFamily = FontFamily.Serif, fontSize = ts(17, scale), color = InkText)
        }
        Button(
            onClick = { vm.back() },
            modifier = Modifier.fillMaxWidth().padding(10.dp).height(50.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Surface2, contentColor = InkText),
        ) { Text("Back") }
    }

    val role = picking
    if (role != null) {
        AlertDialog(
            onDismissRequest = { picking = null },
            title = { Text("Choose the ${role.replaceFirstChar { it.uppercase() }}'s model") },
            text = {
                LazyColumn(Modifier.heightIn(max = 420.dp)) {
                    items(vm.models) { m ->
                        Text(
                            m,
                            color = if (vm.roles[role] == m) Gold else InkText,
                            fontSize = 14.sp,
                            modifier = Modifier.fillMaxWidth()
                                .clickable { vm.setRole(role, m); picking = null }
                                .padding(vertical = 12.dp),
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { picking = null }) { Text("Close") } },
            containerColor = Surface1,
        )
    }
}

@Composable
private fun SectionTitle(text: String, scale: Float) {
    Text(text, color = Gold, fontSize = ts(18, scale), fontWeight = FontWeight.Bold)
}

// ------------------------------------------------------------------ help
@Composable
fun HelpScreen(vm: GameViewModel) {
    Column(Modifier.fillMaxSize().background(Paper)) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(18.dp)) {
            Text("THE UNWRITTEN", color = Gold, fontSize = ts(22, vm.textScale), fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            Text(Prompts.HELP, color = InkText, fontSize = ts(15, vm.textScale), lineHeight = ts(22, vm.textScale))
        }
        Button(
            onClick = { vm.back() },
            modifier = Modifier.fillMaxWidth().padding(10.dp).height(50.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Surface2, contentColor = InkText),
        ) { Text("Back") }
    }
}
