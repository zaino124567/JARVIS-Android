
val HoloBg = Color(0xFF040914)
val HoloPanel = Color(0xFF0B162C)
val HoloCyan = Color(0xFF00E5FF)
val HoloBlue = Color(0xFF0077FF)
val HoloGreen = Color(0xFF00FF9D)
val HoloAmber = Color(0xFFFFAB00)
val HoloRed = Color(0xFFFF5252)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val context = LocalContext.current
            val viewModel: JarvisViewModel = viewModel { JarvisViewModel(context.applicationContext) }
            val state by viewModel.uiState.collectAsState()

            var hasMicPermission by remember {
                mutableStateOf(
                    ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                            PackageManager.PERMISSION_GRANTED
                )
            }

            val permissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                hasMicPermission = granted
                if (granted) viewModel.startActiveListening()
            }

            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = HoloBg,
                    surface = HoloPanel,
                    primary = HoloCyan,
                    secondary = HoloBlue,
                    onBackground = Color.White,
                    onSurface = Color.White
                )
            ) {
                JarvisMainScreen(
                    state = state,
                    onMicClick = {
                        if (!hasMicPermission) {
                            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else if (state.isListening) {
                            viewModel.stopAllVoiceActivity()
                        } else {
                            viewModel.startActiveListening()
                        }
                    },
                    onStopSpeakingClick = viewModel::stopSpeakingOnly,
                    onToggleWakeWord = {
                        if (!hasMicPermission) {
                            permissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                        } else {
                            viewModel.toggleWakeWordMode()
                        }
                    },
                    onSendText = viewModel::sendMessage,
                    onSelectLanguage = viewModel::setLanguage,
                    onClearHistory = viewModel::clearHistory,
                    onOpenMemory = { viewModel.setShowMemoryDialog(true) },
                    onOpenSettings = { viewModel.setShowSettingsDialog(true) },
                    onApproveMemory = viewModel::approveSuggestedMemory,
                    onDismissMemory = viewModel::dismissSuggestedMemory
                )

                if (state.showMemoryDialog) {
                    MemoryVaultDialog(
                        memories = state.memories,
                        onAddMemory = viewModel::addManualMemory,
                        onDeleteMemory = viewModel::deleteMemory,
                        onDismiss = { viewModel.setShowMemoryDialog(false) }
                    )
                }

                if (state.showSettingsDialog) {
                    SettingsDialog(
                        state = state,
                        onSave = viewModel::saveSettings,
                        onDismiss = { viewModel.setShowSettingsDialog(false) }
                    )
                }
            }
        }
    }
}

@Composable
fun JarvisMainScreen(
    state: JarvisUiState,
    onMicClick: () -> Unit,
    onStopSpeakingClick: () -> Unit,
    onToggleWakeWord: () -> Unit,
    onSendText: (String) -> Unit,
    onSelectLanguage: (JarvisLanguage) -> Unit,
    onClearHistory: () -> Unit,
    onOpenMemory: () -> Unit,
    onOpenSettings: () -> Unit,
    onApproveMemory: () -> Unit,
    onDismissMemory: () -> Unit
) {
    var inputText by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(state.messages.size) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(state.messages.size - 1)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(HoloBg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(12.dp)
    ) {
        // --- TOP HUD BAR ---
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "J.A.R.V.I.S",
                    color = HoloCyan,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 3.sp
                )
                Text(
                    text = state.statusText,
                    color = when {
                        state.isListening -> HoloGreen
                        state.isSpeaking -> HoloAmber
                        else -> HoloCyan.copy(alpha = 0.75f)
                    },
                    fontSize = 10.sp,
                    letterSpacing = 1.sp
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                FilterChip(
                    selected = state.isWakeWordActive,
                    onClick = onToggleWakeWord,
                    label = { Text("Hey Jarvis", fontSize = 11.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = HoloCyan.copy(alpha = 0.25f),
                        selectedLabelColor = HoloCyan
                    )
                )
                IconButton(onClick = onClearHistory) {
                    Icon(Icons.Default.DeleteSweep, contentDescription = "Clear Chat", tint = HoloCyan)
                }
                IconButton(onClick = onOpenMemory) {
                    Icon(Icons.Default.Psychology, contentDescription = "Memory Vault", tint = HoloCyan)
                }
                IconButton(onClick = onOpenSettings) {
                    Icon(Icons.Default.Settings, contentDescription = "Settings", tint = HoloCyan)
                }
            }
        }

        // --- LANGUAGE SELECTOR ---
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            JarvisLanguage.entries.forEach { lang ->
                FilterChip(
                    selected = state.selectedLanguage == lang,
                    onClick = { onSelectLanguage(lang) },
                    label = {
                        Text(
                            lang.label,
                            fontSize = 11.sp,
                            maxLines = 1,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth()
                        )
                    },
                    modifier = Modifier.weight(1f),
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = HoloBlue.copy(alpha = 0.38f),
                        selectedLabelColor = Color.White
                    )
                )
            }
        }

        // --- ANIMATED HOLOGRAPHIC ARC CORE + STOP SPEAKING CONTROL ---
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(168.dp),
            contentAlignment = Alignment.Center
        ) {
            HolographicCore(
                isListening = state.isListening && !state.isWakeWordActive,
                isSpeaking = state.isSpeaking,
                isThinking = state.isThinking,
                audioLevel = state.audioRmsDb
            )

            if (state.isSpeaking) {
                Button(
                    onClick = onStopSpeakingClick,
                    colors = ButtonDefaults.buttonColors(containerColor = HoloRed.copy(alpha = 0.9f)),
                    shape = RoundedCornerShape(20.dp),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.align(Alignment.BottomEnd)
                ) {
                    Icon(Icons.Default.VolumeOff, contentDescription = "Stop Speaking", modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Stop Speaking / توقف", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                }
            }

            if (state.partialSpeechText.isNotBlank()) {
                Text(
                    text = state.partialSpeechText,
                    color = HoloGreen,
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .background(HoloBg.copy(alpha = 0.85f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 3.dp)
                )
            }
        }

        // --- RECOGNITION / SYSTEM ERROR BANNER ---
        state.speechErrorBanner?.let { err ->
            Card(
                colors = CardDefaults.cardColors(containerColor = HoloRed.copy(alpha = 0.18f)),
                border = BorderStroke(1.dp, HoloRed),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp)
            ) {
                Text(
                    text = err,
                    color = Color.White,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(8.dp)
                )
            }
        }

        // --- MEMORY APPROVAL BANNER ---
        state.pendingMemorySuggestion?.let { suggestion ->
            Card(
                colors = CardDefaults.cardColors(containerColor = HoloPanel),
                border = BorderStroke(1.dp, HoloGreen),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp)
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Commit to Memory Vault?", color = HoloGreen, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        Text(suggestion, color = Color.White, fontSize = 13.sp)
                    }
                    IconButton(onClick = onApproveMemory) {
                        Icon(Icons.Default.Check, contentDescription = "Approve", tint = HoloGreen)
                    }
                    IconButton(onClick = onDismissMemory) {
                        Icon(Icons.Default.Close, contentDescription = "Dismiss", tint = HoloRed)
                    }
                }
            }
        }

        // --- CONVERSATION STREAM ---
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .border(1.dp, HoloCyan.copy(alpha = 0.25f), RoundedCornerShape(12.dp))
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(state.messages, key = { it.id }) { msg ->
                ChatBubble(msg)
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // --- TEXT & MICROPHONE INPUT BAR ---
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = inputText,
                onValueChange = { inputText = it },
                placeholder = { Text("Speak or type in Dari / English...", fontSize = 13.sp) },
                modifier = Modifier.weight(1f),
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = HoloCyan,
                    unfocusedBorderColor = HoloBlue.copy(alpha = 0.5f)
                )
            )

            IconButton(
                onClick = {
                    if (inputText.isNotBlank() && !state.isThinking) {
                        onSendText(inputText)
                        inputText = ""
                    }
                },
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(HoloPanel)
                    .border(1.dp, HoloCyan, CircleShape)
            ) {
                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "Send", tint = HoloCyan)
            }

            IconButton(
                onClick = onMicClick,
                modifier = Modifier
                    .size(54.dp)
                    .clip(CircleShape)
                    .background(
                        if (state.isListening && !state.isWakeWordActive) HoloGreen.copy(alpha = 0.25f)
                        else HoloCyan.copy(alpha = 0.2f)
                    )
                    .border(
                        2.dp,
                        if (state.isListening && !state.isWakeWordActive) HoloGreen else HoloCyan,
                        CircleShape
                    )
            ) {
                Icon(
                    imageVector = if (state.isListening && !state.isWakeWordActive) Icons.Default.Stop else Icons.Default.Mic,
                    contentDescription = "Microphone",
                    tint = if (state.isListening && !state.isWakeWordActive) HoloGreen else HoloCyan,
                    modifier = Modifier.size(28.dp)
                )
            }
        }
    }
}

@Composable
fun ChatBubble(message: ChatMessage) {
    val alignment = if (message.isUser) Alignment.CenterEnd else Alignment.CenterStart
    val bubbleColor = when {
        message.isError -> HoloRed.copy(alpha = 0.18f)
        message.isUser -> HoloBlue.copy(alpha = 0.28f)
        else -> HoloPanel
    }
    val borderColor = when {
        message.isError -> HoloRed
        message.isUser -> HoloBlue
        else -> HoloCyan.copy(alpha = 0.6f)
    }

    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = alignment) {
        Column(
            modifier = Modifier
                .widthIn(max = 310.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(bubbleColor)
                .border(1.dp, borderColor, RoundedCornerShape(14.dp))
                .padding(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = if (message.isUser) "USER" else "J.A.R.V.I.S",
                    color = when {
                        message.isError -> HoloRed
                        message.isUser -> HoloBlue
                        else -> HoloCyan
                    },
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp
                )
                Text(
                    text = if (message.language == JarvisLanguage.DARI) "دری" else "EN",
                    color = Color.Gray,
                    fontSize = 10.sp
                )
            }
            Spacer(modifier = Modifier.height(3.dp))
            Text(text = message.text, color = Color.White, fontSize = 14.sp, lineHeight = 20.sp)
        }
    }
}

@Composable
fun HolographicCore(
    isListening: Boolean,
    isSpeaking: Boolean,
    isThinking: Boolean,
    audioLevel: Float
) {
    val infiniteTransition = rememberInfiniteTransition(label = "JarvisCore")
    val outerAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(if (isThinking) 2200 else 10000, easing = LinearEasing)),
        label = "OuterRing"
    )
    val innerAngle by infiniteTransition.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(tween(if (isThinking) 1600 else 6500, easing = LinearEasing)),
        label = "InnerRing"
    )
    val scale by animateFloatAsState(
        targetValue = when {
            isListening -> 1f + (audioLevel / 28f)
            isSpeaking -> 1.15f
            isThinking -> 1.08f
            else -> 1f
        },
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "CoreScale"
    )

    Canvas(modifier = Modifier.size(152.dp)) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val radius = (size.minDimension / 2.3f) * scale
        val activeColor = when {
            isListening -> HoloGreen
            isSpeaking -> HoloAmber
            else -> HoloCyan
        }

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(activeColor.copy(alpha = 0.35f), Color.Transparent),
                center = center,
                radius = radius * 1.4f
            ),
            radius = radius * 1.4f,
            center = center
        )

        rotate(outerAngle, center) {
            for (i in 0 until 4) {
                drawArc(
                    color = activeColor,
                    startAngle = i * 90f + 10f,
                    sweepAngle = 70f,
                    useCenter = false,
                    topLeft = Offset(center.x - radius, center.y - radius),
                    size = Size(radius * 2, radius * 2),
                    style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round)
                )
            }
        }

        val innerR = radius * 0.72f
        rotate(innerAngle, center) {
            for (i in 0 until 6) {
                drawArc(
                    color = HoloBlue,
                    startAngle = i * 60f + 6f,
                    sweepAngle = 42f,
                    useCenter = false,
                    topLeft = Offset(center.x - innerR, center.y - innerR),
                    size = Size(innerR * 2, innerR * 2),
                    style = Stroke(width = 2.5.dp.toPx())
                )
            }
        }

        drawCircle(color = activeColor, radius = radius * 0.34f, center = center)
    }
}

@Composable
fun MemoryVaultDialog(
    memories: List<String>,
    onAddMemory: (String) -> Unit,
    onDeleteMemory: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var newFact by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HoloPanel,
        title = { Text("J.A.R.V.I.S Memory Vault", color = HoloCyan) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newFact,
                        onValueChange = { newFact = it },
                        placeholder = { Text("Add user fact or preference...", fontSize = 12.sp) },
                        modifier = Modifier.weight(1f),
                        singleLine = true
                    )
                    IconButton(onClick = {
                        onAddMemory(newFact)
                        newFact = ""
                    }) {
                        Icon(Icons.Default.Add, contentDescription = "Add", tint = HoloGreen)
                    }
                }
                if (memories.isEmpty()) {
                    Text("No memories stored in vault.", color = Color.Gray, fontSize = 13.sp)
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 220.dp)) {
                        items(memories) { item ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("• $item", color = Color.White, fontSize = 13.sp, modifier = Modifier.weight(1f))
                                IconButton(onClick = { onDeleteMemory(item) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete", tint = HoloRed)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("CLOSE", color = HoloCyan) }
        }
    )
}

@Composable
fun SettingsDialog(
    state: JarvisUiState,
    onSave: (String, String, Boolean, Boolean, Float) -> Unit,
    onDismiss: () -> Unit
) {
    var urlInput by remember { mutableStateOf(state.backendUrl) }
    var tokenInput by remember { mutableStateOf(state.apiAuthToken) }
    var voiceEnabled by remember { mutableStateOf(state.voiceEnabled) }
    var cloudTts by remember { mutableStateOf(state.useNeuralCloudTts) }
    var speed by remember { mutableFloatStateOf(state.voiceSpeed) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HoloPanel,
        title = { Text("J.A.R.V.I.S Configuration", color = HoloCyan) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Secure Backend API URL:", color = Color.White, fontSize = 12.sp)
                OutlinedTextField(
                    value = urlInput,
                    onValueChange = { urlInput = it },
                    placeholder = { Text("https://your-server.com/api/v1/jarvis/chat", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("Client Bearer Secret Token:", color = Color.White, fontSize = 12.sp)
                OutlinedTextField(
                    value = tokenInput,
                    onValueChange = { tokenInput = it },
                    placeholder = { Text("Bearer secret...", fontSize = 11.sp) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Male Voice Output (TTS)", color = Color.White, fontSize = 13.sp)
                    Switch(checked = voiceEnabled, onCheckedChange = { voiceEnabled = it })
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("Neural Cloud Dari/EN Voice", color = Color.White, fontSize = 13.sp)
                    Switch(checked = cloudTts, onCheckedChange = { cloudTts = it })
                }

                Column {
                    Text(
                        text = "Voice Speech Rate: ${String.format(Locale.US, "%.2fx", speed)}",
                        color = HoloCyan,
                        fontSize = 12.sp
                    )
                    Slider(
                        value = speed,
                        onValueChange = { speed = it },
                        valueRange = 0.6f..1.5f
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onSave(urlInput, tokenInput, voiceEnabled, cloudTts, speed)
                onDismiss()
            }) { Text("SAVE", color = HoloGreen) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("CANCEL", color = Color.Gray) }
        }
    )
}
