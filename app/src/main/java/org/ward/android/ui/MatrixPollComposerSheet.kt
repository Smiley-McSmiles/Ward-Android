package org.ward.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MatrixPollComposerSheet(
    onDismiss: () -> Unit,
    onCreatePoll: (question: String, answers: List<String>, kind: String, maxSelections: Int) -> Unit
) {
    var question by remember { mutableStateOf("") }
    var answers by remember { mutableStateOf(listOf("", "")) }
    var undisclosed by remember { mutableStateOf(false) }
    var multiSelect by remember { mutableStateOf(false) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text("Create Matrix Poll", style = MaterialTheme.typography.titleLarge)
            OutlinedTextField(
                value = question,
                onValueChange = { question = it },
                label = { Text("Question") },
                modifier = Modifier.fillMaxWidth()
            )
            Text("Options", style = MaterialTheme.typography.labelLarge)
            answers.forEachIndexed { idx, ans ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = ans,
                        onValueChange = { next -> answers = answers.toMutableList().also { it[idx] = next } },
                        label = { Text("Option ${idx + 1}") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    if (answers.size > 2) {
                        IconButton(onClick = { answers = answers.toMutableList().also { it.removeAt(idx) } }) {
                            Icon(Icons.Filled.Delete, contentDescription = "Remove option")
                        }
                    }
                }
            }
            if (answers.size < 20) {
                TextButton(onClick = { answers = answers + "" }) {
                    Icon(Icons.Filled.Add, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("Add option")
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = undisclosed, onCheckedChange = { undisclosed = it })
                Text("Undisclosed poll (hide results until closed)")
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = multiSelect, onCheckedChange = { multiSelect = it })
                Text("Allow multiple selections")
            }
            val validAnswers = answers.map { it.trim() }.filter { it.isNotEmpty() }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDismiss) { Text("Cancel") }
                Spacer(Modifier.width(8.dp))
                Button(
                    enabled = question.isNotBlank() && validAnswers.size >= 2,
                    onClick = {
                        onCreatePoll(
                            question.trim(),
                            validAnswers,
                            if (undisclosed) "undisclosed" else "disclosed",
                            if (multiSelect) validAnswers.size else 1
                        )
                        onDismiss()
                    }
                ) {
                    Text("Create Poll")
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
