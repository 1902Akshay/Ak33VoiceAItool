package com.ak33.voiceai.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.ak33.voiceai.memory.MemoryFact
import com.ak33.voiceai.model.ModelSlot
import com.ak33.voiceai.pipeline.AssistantStage
import com.ak33.voiceai.pipeline.AssistantUiState
import com.ak33.voiceai.pipeline.ChatTurn
import com.ak33.voiceai.pipeline.VoiceAssistantController
import com.ak33.voiceai.service.VoiceAssistantService

class MainActivity : ComponentActivity() {

    private lateinit var controller: VoiceAssistantController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = VoiceAssistantController(applicationContext)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Ak33App(controller = controller)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (isFinishing) {
            VoiceAssistantService.stop(this)
            controller.releaseAll()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Ak33App(controller: VoiceAssistantController) {
    val context = LocalContext.current
    val state by controller.state.collectAsState()
    var selectedTab by remember { mutableIntStateOf(0) }
    var pendingModelSlot by remember { mutableStateOf<ModelSlot?>(null) }

    val requiredPermissions = remember {
        buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }.toTypedArray()
    }

    var hasAudioPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        hasAudioPermission = grants[Manifest.permission.RECORD_AUDIO] == true
    }

    // Import .txt knowledge notes
    val txtImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
                    controller.importKnowledgeText(reader.readText(), fileName = "IMPORTED_TXT")
                }
            }
        }
    }

    // Mobile-only: pick single model file (.litertlm / .onnx) from phone storage
    val modelFilePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        val slot = pendingModelSlot
        if (uri != null && slot != null) {
            controller.importModelFile(uri, slot)
        }
    }

    // Mobile-only: pick unzipped ASR or TTS folder from phone storage
    val modelFolderPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { treeUri ->
        val slot = pendingModelSlot
        if (treeUri != null && slot != null) {
            controller.importModelFolder(treeUri, slot)
        }
    }

    LaunchedEffect(Unit) {
        if (!hasAudioPermission) {
            permissionLauncher.launch(requiredPermissions)
        }
        controller.refreshModelChecks()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Ak33", fontWeight = FontWeight.Bold)
                        Text(
                            "Offline Human AI • Say \"Ak\" • ${state.memories.size} memories",
                            style = MaterialTheme.typography.labelSmall,
                            color = Color(0xFF81C784)
                        )
                    }
                },
                actions = {
                    if (selectedTab == 0 && state.messages.isNotEmpty()) {
                        IconButton(onClick = { controller.clearChat() }) {
                            Icon(Icons.Default.Delete, contentDescription = "Clear chat")
                        }
                    }
                }
            )
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    icon = { Icon(Icons.Default.GraphicEq, contentDescription = null) },
                    label = { Text("Ak33") }
                )
                NavigationBarItem(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    icon = { Icon(Icons.Default.Psychology, contentDescription = null) },
                    label = { Text("Memory") }
                )
                NavigationBarItem(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    icon = { Icon(Icons.Default.Fingerprint, contentDescription = null) },
                    label = { Text("Voice Lock") }
                )
                NavigationBarItem(
                    selected = selectedTab == 3,
                    onClick = {
                        controller.refreshModelChecks()
                        selectedTab = 3
                    },
                    icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                    label = { Text("Models") }
                )
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
        ) {
            when (selectedTab) {
                0 -> AssistantTab(
                    state = state,
                    hasPermission = hasAudioPermission,
                    onRequestPermission = { permissionLauncher.launch(requiredPermissions) },
                    onInitialize = { controller.initializeEngines() },
                    onToggleListen = {
                        if (state.isListening) {
                            controller.stopListening()
                            VoiceAssistantService.stop(context)
                        } else {
                            VoiceAssistantService.start(context)
                            controller.startListening()
                        }
                    },
                    onStopSpeaking = { controller.stopSpeakingNow() }
                )

                1 -> MemoryTab(
                    state = state,
                    onToggleAutoLearn = { controller.setAutoSelfLearning(it) },
                    onToggleCuriosity = { controller.setProactiveCuriosity(it) },
                    onAddFact = { controller.addManualMemory(it) },
                    onImportTxt = { txtImportLauncher.launch(arrayOf("text/plain")) },
                    onDeleteFact = { controller.deleteMemory(it) },
                    onClearAll = { controller.clearAllMemories() }
                )

                2 -> VoiceLockTab(
                    state = state,
                    hasPermission = hasAudioPermission,
                    onRequestPermission = { permissionLauncher.launch(requiredPermissions) },
                    onRecordSample = { controller.recordEnrollmentSample() },
                    onTestVoice = { controller.testVoiceLockNow() },
                    onResetVoice = { controller.resetVoiceprint() },
                    onThresholdChange = { controller.updateThreshold(it) },
                    onToggleWakeWord = { controller.setRequireAkWakeWord(it) }
                )

                3 -> ModelsTab(
                    state = state,
                    onRefresh = { controller.refreshModelChecks() },
                    onInitialize = { controller.initializeEngines() },
                    onImportFile = { slot ->
                        pendingModelSlot = slot
                        modelFilePicker.launch(arrayOf("*/*"))
                    },
                    onImportFolder = { slot ->
                        pendingModelSlot = slot
                        modelFolderPicker.launch(null)
                    }
                )
            }
        }
    }
}

@Composable
private fun AssistantTab(
    state: AssistantUiState,
    hasPermission: Boolean,
    onRequestPermission: () -> Unit,
    onInitialize: () -> Unit,
    onToggleListen: () -> Unit,
    onStopSpeaking: () -> Unit
) {
    val orbColor = when (state.stage) {
        AssistantStage.WAITING_FOR_AK -> Color(0xFF26A69A)
        AssistantStage.ACTIVE_LISTENING -> Color(0xFF4CAF50)
        AssistantStage.VERIFYING_VOICE, AssistantStage.TRANSCRIBING -> Color(0xFF29B6F6)
        AssistantStage.THINKING, AssistantStage.LEARNING, AssistantStage.IMPORTING_MODEL -> Color(0xFFFFB74D)
        AssistantStage.SPEAKING -> Color(0xFFAB47BC)
        AssistantStage.STRANGER_BLOCKED, AssistantStage.ERROR -> Color(0xFFEF5350)
        else -> Color(0xFF546E7A)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(
                    modifier = Modifier
                        .size(84.dp)
                        .clip(CircleShape)
                        .background(orbColor.copy(alpha = 0.25f)),
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        modifier = Modifier
                            .size(56.dp)
                            .clip(CircleShape)
                            .background(orbColor),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (state.isListening) Icons.Default.Mic else Icons.Default.MicOff,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                Text(
                    text = state.stage.name.replace('_', ' '),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = state.statusDetail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                state.lastSimilarityScore?.let { score ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Voice match: ${(score * 100).toInt()}% (lock ${(state.verificationThreshold * 100).toInt()}%)",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (score >= state.verificationThreshold) Color(0xFF81C784) else Color(0xFFEF9A9A)
                    )
                }

                Spacer(Modifier.height(16.dp))

                if (!hasPermission) {
                    Button(onClick = onRequestPermission) {
                        Text("Grant Microphone Permission")
                    }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (state.stage == AssistantStage.NEEDS_MODELS || state.stage == AssistantStage.ERROR) {
                            Button(onClick = onInitialize, enabled = !state.isImportingModel) {
                                Text("Load Ak33 Models")
                            }
                        } else {
                            Button(
                                onClick = onToggleListen,
                                enabled = state.stage != AssistantStage.LOADING && !state.isImportingModel
                            ) {
                                Text(if (state.isListening) "Stop Ak33" else "Start Ak33")
                            }
                        }

                        if (state.stage == AssistantStage.SPEAKING || state.stage == AssistantStage.THINKING) {
                            FilledTonalButton(onClick = onStopSpeaking) {
                                Icon(Icons.Default.Stop, contentDescription = null)
                                Spacer(Modifier.width(4.dp))
                                Text("Stop")
                            }
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(state.messages) { turn -> ChatBubble(turn) }
        }
    }
}

@Composable
private fun ChatBubble(turn: ChatTurn) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (turn.isUser) Alignment.End else Alignment.Start
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = if (turn.isUser) Color(0xFF1E88E5) else MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.widthIn(max = 310.dp)
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text(
                    text = if (turn.isUser) "You" else "Ak33",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (turn.isUser) Color(0xFFBBDEFB) else Color(0xFF81C784),
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = turn.text.ifBlank { "..." },
                    color = if (turn.isUser) Color.White else MaterialTheme.colorScheme.onSurface
                )
                if (!turn.isUser && turn.learnedCount > 0) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "+ Learned ${turn.learnedCount} new fact(s) offline",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFFFD54F)
                    )
                }
            }
        }
    }
}

@Composable
private fun MemoryTab(
    state: AssistantUiState,
    onToggleAutoLearn: (Boolean) -> Unit,
    onToggleCuriosity: (Boolean) -> Unit,
    onAddFact: (String) -> Unit,
    onImportTxt: () -> Unit,
    onDeleteFact: (String) -> Unit,
    onClearAll: () -> Unit
) {
    var manualNote by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Ak33 Self-Learning Brain", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Auto-Collect Information", fontWeight = FontWeight.Medium)
                        Text(
                            "Automatically extracts & saves new facts from your voice chats",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = state.autoSelfLearningEnabled, onCheckedChange = onToggleAutoLearn)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Proactive Curiosity Questions", fontWeight = FontWeight.Medium)
                        Text(
                            "Ak33 asks smart follow-ups to learn more about you on its own",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = state.proactiveCuriosityEnabled, onCheckedChange = onToggleCuriosity)
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = manualNote,
                        onValueChange = { manualNote = it },
                        placeholder = { Text("Teach Ak33 a fact or note...") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    FilledIconButton(
                        onClick = {
                            if (manualNote.isNotBlank()) {
                                onAddFact(manualNote)
                                manualNote = ""
                            }
                        }
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "Save fact")
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onImportTxt) {
                        Icon(Icons.Default.UploadFile, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("Import .TXT Notes")
                    }
                    if (state.memories.isNotEmpty()) {
                        TextButton(onClick = onClearAll) {
                            Text("Clear All", color = Color(0xFFEF9A9A))
                        }
                    }
                }
            }
        }

        Text(
            text = "Collected Offline Memories (${state.memories.size})",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold
        )

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(state.memories, key = { it.id }) { fact ->
                MemoryCard(fact = fact, onDelete = { onDeleteFact(fact.id) })
            }
        }
    }
}

@Composable
private fun MemoryCard(fact: MemoryFact, onDelete: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${fact.category} • ${fact.source.name.replace('_', ' ')}",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF90CAF9)
                )
                Spacer(Modifier.height(2.dp))
                Text(text = fact.content, style = MaterialTheme.typography.bodyMedium)
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Default.Delete, contentDescription = "Delete memory", tint = Color(0xFFEF9A9A))
            }
        }
    }
}

@Composable
private fun VoiceLockTab(
    state: AssistantUiState,
    hasPermission: Boolean,
    onRequestPermission: () -> Unit,
    onRecordSample: () -> Unit,
    onTestVoice: () -> Unit,
    onResetVoice: () -> Unit,
    onThresholdChange: (Float) -> Unit,
    onToggleWakeWord: (Boolean) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Owner Voiceprint Lock", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    text = if (state.isEnrolled) {
                        "Active: Ak33 is locked to your voiceprint. Say \"Ak\" to start talking — other voices are ignored."
                    } else {
                        "Record 3 voice samples (3.5 seconds each) in a quiet room. Example: \"Ak, start the AI system and remember my voice.\""
                    },
                    style = MaterialTheme.typography.bodySmall
                )

                Text(text = state.statusDetail, style = MaterialTheme.typography.labelLarge, color = Color(0xFF81C784))

                if (!hasPermission) {
                    Button(onClick = onRequestPermission) { Text("Grant Microphone Permission") }
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(onClick = onRecordSample, enabled = !state.isRecordingEnrollment) {
                            Text(
                                if (state.isRecordingEnrollment) "Recording..."
                                else "Record Sample (${state.enrollmentSamplesCollected}/3)"
                            )
                        }
                        if (state.isEnrolled) {
                            OutlinedButton(onClick = onTestVoice) { Text("Test Lock") }
                        }
                    }

                    if (state.isEnrolled) {
                        TextButton(onClick = onResetVoice) {
                            Text("Reset & Re-enroll Voiceprint", color = Color(0xFFEF9A9A))
                        }
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp)) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Require \"Ak\" Wake Word", fontWeight = FontWeight.Bold)
                        Text(
                            "Stay in standby until YOU say \"Ak\" (auto-locks after 30s silence)",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(checked = state.requireAkWakeWord, onCheckedChange = onToggleWakeWord)
                }

                HorizontalDivider()

                Text(
                    text = "Voice Lock Strictness: ${(state.verificationThreshold * 100).toInt()}%",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
                Slider(
                    value = state.verificationThreshold,
                    onValueChange = onThresholdChange,
                    valueRange = 0.55f..0.90f
                )
            }
        }
    }
}

@Composable
private fun ModelsTab(
    state: AssistantUiState,
    onRefresh: () -> Unit,
    onInitialize: () -> Unit,
    onImportFile: (ModelSlot) -> Unit,
    onImportFolder: (ModelSlot) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("Import Models on Phone", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text(
                    text = if (state.isImportingModel) "Copying files... keep app open" else "No PC needed — pick files from Downloads",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.isImportingModel) Color(0xFFFFB74D) else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onRefresh) {
                Icon(Icons.Default.Refresh, contentDescription = "Refresh")
            }
        }

        if (state.isImportingModel) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(state.modelChecks) { item ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = if (item.isReady) Icons.Default.CheckCircle else Icons.Default.Error,
                                contentDescription = null,
                                tint = if (item.isReady) Color(0xFF66BB6A) else Color(0xFFEF5350)
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(item.name, fontWeight = FontWeight.SemiBold)
                                Text(
                                    item.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }

                        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                            FilledTonalButton(
                                enabled = !state.isImportingModel,
                                onClick = {
                                    if (item.isFolderImport) onImportFolder(item.slot)
                                    else onImportFile(item.slot)
                                }
                            ) {
                                Icon(
                                    imageVector = if (item.isFolderImport) Icons.Default.FolderOpen else Icons.Default.UploadFile,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(if (item.isFolderImport) "Import Folder" else "Import File")
                            }
                        }
                    }
                }
            }
        }

        Button(
            onClick = onInitialize,
            enabled = !state.isImportingModel,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Initialize Ak33 Offline Engines")
        }
    }
}
