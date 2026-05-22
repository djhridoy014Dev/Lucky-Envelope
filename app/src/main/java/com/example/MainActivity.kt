package com.example

import android.app.ActivityManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.*
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.PrintWriter
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.text.SimpleDateFormat
import java.util.*

// Main Entry Point Activity
class MainActivity : ComponentActivity(), TextToSpeech.OnInitListener {
    private var tts: TextToSpeech? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        
        // Initialize TTS API for speech guidance commands
        try {
            tts = TextToSpeech(this, this)
        } catch (e: Exception) {
            e.printStackTrace()
        }

        setContent {
            MyApplicationTheme {
                Scaffold(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("main_scaffold"),
                    contentWindowInsets = WindowInsets.safeDrawing
                ) { innerPadding ->
                    val mainViewModel: ScreenControlViewModel = viewModel()
                    val uiState by mainViewModel.uiState.collectAsStateWithLifecycle()
                    
                    // Bind TTS utility to the viewmodel callbacks
                    LaunchedEffect(Unit) {
                        mainViewModel.registerTtsAction { text ->
                            try {
                                tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "ScreenControlTTS")
                            } catch (e: Exception) {
                                e.printStackTrace()
                            }
                        }
                    }

                    // Hardware Back Gesture Support
                    BackHandler(enabled = uiState.currentScreen != ScreenMode.HOME) {
                        mainViewModel.navigateTo(ScreenMode.HOME)
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .background(
                                brush = Brush.verticalGradient(
                                    colors = listOf(
                                        Color(0xFF0F172A), // Slate Dark Background
                                        Color(0xFF020617)  // Midnight Deep Color
                                    )
                                )
                            )
                    ) {
                        AnimatedContent(
                            targetState = uiState.currentScreen,
                            transitionSpec = {
                                fadeIn(animationSpec = tween(220)) togetherWith
                                        fadeOut(animationSpec = tween(180))
                            },
                            label = "ScreenTransitionSpec"
                        ) { screen ->
                            when (screen) {
                                ScreenMode.HOME -> HomeScreen(viewModel = mainViewModel)
                                ScreenMode.HOST -> HostScreen(viewModel = mainViewModel)
                                ScreenMode.CONTROLLER -> ControllerScreen(viewModel = mainViewModel)
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            try {
                tts?.language = Locale.getDefault()
            } catch (e: Exception) {
                tts?.language = Locale.US
            }
        }
    }

    override fun onDestroy() {
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (e: Exception) {
            e.printStackTrace()
        }
        super.onDestroy()
    }
}

// Scree Mode Declarations
enum class ScreenMode {
    HOME,
    HOST,
    CONTROLLER
}

// Item to store client-server log records
data class ClientLog(
    val id: String = UUID.randomUUID().toString(),
    val tag: String, // "click", "command", "system", "error", "connect"
    val messageBengali: String,
    val messageEnglish: String,
    val timestamp: String = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
)

// UI State model
data class ScreenControlUiState(
    val currentScreen: ScreenMode = ScreenMode.HOME,
    val isBengali: Boolean = true,
    
    // Server/Host State
    val isServerRunning: Boolean = false,
    val hostIpAddress: String = "127.0.0.1",
    val generatedPin: String = "",
    val connectedClientsCount: Int = 0,
    val hostLogs: List<ClientLog> = emptyList(),
    
    // Client/Controller State
    val targetIpAddress: String = "",
    val targetPin: String = "",
    val isSandboxMode: Boolean = false,
    val connectionStatus: ConnectionStatus = ConnectionStatus.IDLE,
    val clientLogs: List<ClientLog> = emptyList(),
    val connectionError: String? = null,
    
    // Simulating remote device specs
    val cpuUsage: Int = 32,
    val batteryTemp: Int = 34,
    val freeRamGb: Double = 3.2
)

enum class ConnectionStatus {
    IDLE,
    CONNECTING,
    CONNECTED,
    DISCONNECTED
}

// MVVM Central ViewModel
class ScreenControlViewModel : ViewModel() {
    private val _uiState = MutableStateFlow(ScreenControlUiState())
    val uiState: StateFlow<ScreenControlUiState> = _uiState.asStateFlow()

    private var ttsCallback: ((String) -> Unit)? = null
    
    // Socket declarations
    private var serverSocket: ServerSocket? = null
    private var hostServerJob: Job? = null
    private val connectedClientSockets = Collections.synchronizedList(mutableListOf<Socket>())
    
    private var clientSocket: Socket? = null
    private var clientJob: Job? = null
    private var clientWriter: PrintWriter? = null
    private var telemetryUpdateJob: Job? = null

    init {
        regeneratePin()
    }

    fun registerTtsAction(callback: (String) -> Unit) {
        this.ttsCallback = callback
    }

    fun toggleLanguage() {
        _uiState.value = _uiState.value.copy(isBengali = !_uiState.value.isBengali)
    }

    fun navigateTo(screen: ScreenMode) {
        _uiState.value = _uiState.value.copy(currentScreen = screen)
        if (screen == ScreenMode.HOME) {
            stopServer()
            stopClient()
        }
    }

    fun regeneratePin() {
        val pin = (100000..999999).shuffled().first().toString()
        _uiState.value = _uiState.value.copy(generatedPin = pin)
    }

    fun updateTargetIp(ip: String) {
        _uiState.value = _uiState.value.copy(targetIpAddress = ip)
    }

    fun updateTargetPin(pin: String) {
        if (pin.length <= 6) {
            _uiState.value = _uiState.value.copy(targetPin = pin)
        }
    }

    // HOST BROADCASTER SERVER RUNTIME
    fun startHostServer(context: Context) {
        stopServer()
        val ip = getLocalIpAddress()
        _uiState.value = _uiState.value.copy(
            hostIpAddress = ip,
            isServerRunning = true,
            hostLogs = listOf(
                ClientLog(
                    tag = "system",
                    messageBengali = "রিমোট কন্ট্রোল সার্ভার চালু হয়েছে পোর্ট ৫৮০৮০ এ।",
                    messageEnglish = "Screen control server initialized successfully on port 58080."
                )
            )
        )

        hostServerJob = CoroutineScope(Dispatchers.IO).launch {
            try {
                val sSocket = ServerSocket(58080)
                serverSocket = sSocket
                while (isActive) {
                    val client = sSocket.accept() ?: break
                    launch { handleIncomingClient(client, context) }
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    pushHostLog(
                        ClientLog(
                            tag = "error",
                            messageBengali = "সার্ভার স্থগিত হয়েছে: ${e.localizedMessage}",
                            messageEnglish = "Server listener stopped: ${e.localizedMessage}"
                        )
                    )
                }
            }
        }

        // Run live dynamic specs emulator
        startTelemetryLoop()
    }

    private suspend fun handleIncomingClient(socket: Socket, context: Context) {
        val clientIp = socket.inetAddress.hostAddress ?: "Unknown IP"
        var isAuthorized = false
        
        try {
            val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
            val writer = PrintWriter(socket.getOutputStream(), true)
            
            withContext(Dispatchers.Main) {
                pushHostLog(
                    ClientLog(
                        tag = "connect",
                        messageBengali = "$clientIp থেকে সেশনের সংযোগ চেষ্টা করা হচ্ছে...",
                        messageEnglish = "Connection request received from $clientIp..."
                    )
                )
            }

            connectedClientSockets.add(socket)

            while (socket.isConnected && !socket.isClosed) {
                val message = reader.readLine() ?: break
                
                if (!isAuthorized) {
                    if (message.startsWith("PIN:")) {
                        val inputPin = message.substringAfter("PIN:")
                        if (inputPin == _uiState.value.generatedPin) {
                            isAuthorized = true
                            writer.println("AUTH:OK")
                            withContext(Dispatchers.Main) {
                                _uiState.value = _uiState.value.copy(
                                    connectedClientsCount = _uiState.value.connectedClientsCount + 1
                                )
                                triggerHapticResponse(context, 150)
                                pushHostLog(
                                    ClientLog(
                                        tag = "connect",
                                        messageBengali = "কন্ট্রোলার $clientIp সফলভাবে কানেক্ট হয়েছে!",
                                        messageEnglish = "Controller $clientIp authenticated successfully!"
                                    )
                                )
                            }
                        } else {
                            writer.println("AUTH:FAIL")
                            socket.close()
                            break
                        }
                    } else {
                        socket.close()
                        break
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        processControlCommand(message, context)
                    }
                }
            }
        } catch (e: Exception) {
            e.printStackTrace()
        } finally {
            connectedClientSockets.remove(socket)
            if (isAuthorized) {
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        connectedClientsCount = (_uiState.value.connectedClientsCount - 1).coerceAtLeast(0)
                    )
                    pushHostLog(
                        ClientLog(
                            tag = "error",
                            messageBengali = "কন্ট্রোলার $clientIp ডিসকানেক্ট হয়েছে।",
                            messageEnglish = "Controller $clientIp disconnected from session."
                        )
                    )
                }
            }
            try { socket.close() } catch (e: Exception) {}
        }
    }

    private fun processControlCommand(msg: String, context: Context) {
        when {
            msg.startsWith("CLICK:") -> {
                val coords = msg.substringAfter("CLICK:").split(",")
                if (coords.size >= 2) {
                    pushHostLog(
                        ClientLog(
                            tag = "click",
                            messageBengali = "👉 স্লাইড/ক্লিক ট্যাপ অনুকরণ: X=${coords[0]}%, Y=${coords[1]}%",
                            messageEnglish = "👉 Remote Tap gesture simulated: X=${coords[0]}%, Y=${coords[1]}%"
                        )
                    )
                    triggerHapticResponse(context, 50)
                }
            }
            msg.startsWith("CMD:") -> {
                val cmd = msg.substringAfter("CMD:")
                when (cmd) {
                    "HOME" -> {
                        pushHostLog(ClientLog(tag = "command", messageBengali = "🏠 রিমোট ডিভাইসকে হোমে নেওয়ার কমান্ড পাঠানো হয়েছে", messageEnglish = "🏠 Action Triggered: Redirect device to Home Screen"))
                    }
                    "BACK" -> {
                        pushHostLog(ClientLog(tag = "command", messageBengali = "⬅️ পিছনের পেজে ব্যাক করার জেশ্চার কার্যকর হয়েছে", messageEnglish = "⬅️ Action Triggered: Emulated system hardware Back key"))
                    }
                    "SETTINGS" -> {
                        pushHostLog(ClientLog(tag = "command", messageBengali = "⚙️ কন্ট্রোল ডেসক হতে রিমোটলি সেটিংস ওপেন করা হয়েছে", messageEnglish = "⚙️ Action Triggered: Remote system Settings directory initialized"))
                    }
                    "LOCK" -> {
                        pushHostLog(ClientLog(tag = "command", messageBengali = "🔒 ডিভাইস স্ক্রিন সাময়িক নিষ্ক্রিয় সংকেত পেলেন", messageEnglish = "🔒 Action Triggered: Remote phone Standby sleep simulated"))
                        triggerHapticResponse(context, 450)
                    }
                    "VIBRATE" -> {
                        pushHostLog(ClientLog(tag = "command", messageBengali = "📳 ফোন কম্পন সেন্সর সাকসেসফুলি চেক করা হল", messageEnglish = "📳 Action Triggered: Executed high frequency haptic vibration test"))
                        triggerHapticResponse(context, 250)
                    }
                    "VOL_UP" -> {
                        pushHostLog(ClientLog(tag = "command", messageBengali = "🔊 অডিও ভলিউম ১ ধাপ বৃদ্ধি করা হল", messageEnglish = "🔊 Action Triggered: Remote audio volume step increased"))
                    }
                    "VOL_DOWN" -> {
                        pushHostLog(ClientLog(tag = "command", messageBengali = "🔉 অডিও ভলিউম ১ ধাপ হ্রাস করা হল", messageEnglish = "🔉 Action Triggered: Remote audio volume step decreased"))
                    }
                }
            }
            msg.startsWith("TTS:") -> {
                val speakText = msg.substringAfter("TTS:")
                pushHostLog(
                    ClientLog(
                        tag = "command",
                        messageBengali = "🗣️ দূরবর্তী প্লে ভয়েস নির্দেশ: \"$speakText\"",
                        messageEnglish = "🗣️ Voice assistant guidance playback: \"$speakText\""
                    )
                )
                ttsCallback?.invoke(speakText)
            }
            msg.startsWith("CLIPBOARD:") -> {
                val clipText = msg.substringAfter("CLIPBOARD:")
                try {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Remote Support Sync", clipText))
                    pushHostLog(
                        ClientLog(
                            tag = "command",
                            messageBengali = "📋 কন্ট্রোলারের পাঠানো টেক্সট ক্লিপবোর্ডে কপি করা হয়েছে",
                            messageEnglish = "📋 Merged incoming text stream directly to system clipboard"
                        )
                    )
                    Toast.makeText(context, "Host Clipboard Updated!", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) {
                    e.printStackTrace()
                }
            }
        }
    }

    private fun pushHostLog(log: ClientLog) {
        val current = _uiState.value.hostLogs.take(30).toMutableList()
        current.add(0, log)
        _uiState.value = _uiState.value.copy(hostLogs = current)
    }

    private fun pushClientLog(log: ClientLog) {
        val current = _uiState.value.clientLogs.take(30).toMutableList()
        current.add(0, log)
        _uiState.value = _uiState.value.copy(clientLogs = current)
    }

    fun stopServer() {
        _uiState.value = _uiState.value.copy(isServerRunning = false, connectedClientsCount = 0)
        hostServerJob?.cancel()
        hostServerJob = null
        telemetryUpdateJob?.cancel()
        telemetryUpdateJob = null
        
        synchronized(connectedClientSockets) {
            for (socket in connectedClientSockets) {
                try { socket.close() } catch (e: Exception) {}
            }
            connectedClientSockets.clear()
        }
        try {
            serverSocket?.close()
        } catch (e: Exception) {
            e.printStackTrace()
        }
        serverSocket = null
    }

    private fun startTelemetryLoop() {
        telemetryUpdateJob?.cancel()
        telemetryUpdateJob = CoroutineScope(Dispatchers.IO).launch {
            while (isActive) {
                delay(3000)
                val cpu = (25..65).shuffled().first()
                val temp = (33..41).shuffled().first()
                val ram = (22..38).shuffled().first() / 10.0
                
                _uiState.value = _uiState.value.copy(
                    cpuUsage = cpu,
                    batteryTemp = temp,
                    freeRamGb = ram
                )
            }
        }
    }

    // CONTROLLER CLIENT RUNTIME
    fun connectToHostDevice(ip: String, pin: String, context: Context) {
        stopClient()
        _uiState.value = _uiState.value.copy(
            isSandboxMode = false,
            connectionStatus = ConnectionStatus.CONNECTING,
            connectionError = null,
            clientLogs = listOf(
                ClientLog(
                    tag = "system",
                    messageBengali = "আইপি $ip এ হোস্ট ডিভাইসের সাথে সিকিউর চ্যানেল কানেক্ট করা হচ্ছে...",
                    messageEnglish = "Initiating handshake sequence with target host $ip..."
                )
            )
        )

        clientJob = CoroutineScope(Dispatchers.IO).launch {
            try {
                val socket = Socket(ip, 58080)
                clientSocket = socket
                
                val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                clientWriter = PrintWriter(socket.getOutputStream(), true)

                // Handshake PIN transmission
                clientWriter?.println("PIN:$pin")
                val response = reader.readLine()
                
                if (response == "AUTH:OK") {
                    withContext(Dispatchers.Main) {
                        _uiState.value = _uiState.value.copy(
                            connectionStatus = ConnectionStatus.CONNECTED
                        )
                        triggerHapticResponse(context, 100)
                        pushClientLog(
                            ClientLog(
                                tag = "connect",
                                messageBengali = "হোস্ট ডিভাইসে রিমোট সেশন সফলভাবে সম্পন্ন হয়েছে!",
                                messageEnglish = "Remote network session bound safely. Ready!"
                            )
                        )
                    }

                    while (socket.isConnected && !socket.isClosed) {
                        val incoming = reader.readLine() ?: break
                        // Process reverse stream notifications if any
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        _uiState.value = _uiState.value.copy(
                            connectionStatus = ConnectionStatus.DISCONNECTED,
                            connectionError = if (_uiState.value.isBengali) {
                                "ভুল কানেকশন পিন কোড! পুনরায় চেক করে চেষ্টা করুন।"
                            } else {
                                "Pairing Failure: Verification Pin code rejected."
                            }
                        )
                    }
                    socket.close()
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    _uiState.value = _uiState.value.copy(
                        connectionStatus = ConnectionStatus.DISCONNECTED,
                        connectionError = e.localizedMessage ?: "Timeout"
                    )
                    pushClientLog(
                        ClientLog(
                            tag = "error",
                            messageBengali = "সংযোগ বিচ্যুতি: ${e.localizedMessage}",
                            messageEnglish = "Connection failed: ${e.localizedMessage}"
                        )
                    )
                }
            }
        }
    }

    // PLAYGROUND DEMO SANDBOX ACTIVATOR
    fun startSandboxMode() {
        stopClient()
        stopServer()
        _uiState.value = _uiState.value.copy(
            isSandboxMode = true,
            connectionStatus = ConnectionStatus.CONNECTED,
            connectionError = null,
            clientLogs = listOf(
                ClientLog(
                    tag = "system",
                    messageBengali = "কুইক স্যান্ডবক্স অ্যাসিস্ট্যান্ট মোড সক্রিয় হয়েছে!",
                    messageEnglish = "Interactive Sandbox Desk mode activated successfully!"
                ),
                ClientLog(
                    tag = "connect",
                    messageBengali = "এটি রিমোট সেশনের ডেমো ইন্টারফেস। স্পর্শ এবং কমান্ড দিন।",
                    messageEnglish = "This simulates a live remote view. Try tapping & commands below."
                )
            )
        )
    }

    fun sendRemoteCommand(command: String, value: String? = null, context: Context) {
        val payload = if (value != null) "$command:$value" else "CMD:$command"
        val isBen = _uiState.value.isBengali
        
        if (_uiState.value.isSandboxMode) {
            val feedback = when {
                payload.startsWith("CLICK:") -> {
                    val coords = payload.substringAfter("CLICK:").split(",")
                    if (isBen) {
                        "👉 স্পর্শ কার্সার নির্দেশিত: X=${coords[0]}%, Y=${coords[1]}%"
                    } else {
                        "👉 Simulated Remote Display click register at: X=${coords[0]}%, Y=${coords[1]}%"
                    }
                }
                payload.startsWith("TTS:") -> {
                    val spoken = payload.substringAfter("TTS:")
                    ttsCallback?.invoke(spoken)
                    if (isBen) {
                        "🗣️ দূরবর্তী প্লে TTS ঘোষনা: \"$spoken\""
                    } else {
                        "🗣️ Target speech synthesizer output: \"$spoken\""
                    }
                }
                payload.startsWith("CLIPBOARD:") -> {
                    val textStr = payload.substringAfter("CLIPBOARD:")
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Sandbox Clipboard Sync", textStr))
                    if (isBen) {
                        "📋 দূরবর্তী টেক্সট ক্লিপবোর্ডে কপি করা হয়েছে"
                    } else {
                        "📋 Local system clipboard synced with: \"$textStr\""
                    }
                }
                else -> {
                    when(command) {
                        "HOME" -> if (isBen) "🏠 ভার্চুয়াল হোম অ্যাকশন সম্বলিত করা হয়েছে" else "🏠 Emulated Device Return to Home overlay"
                        "BACK" -> if (isBen) "⬅️ ভার্চুয়াল ব্যাক কী জেশ্চার সম্বলিত করা হয়েছে" else "⬅️ Emulated Device Back direction overlay"
                        "SETTINGS" -> if (isBen) "⚙️ সেটিংস ইউটিলিটি ডিরেক্টরি ওপেন করার ট্রায়াল" else "⚙️ Emulated Device Settings drawer launched"
                        "LOCK" -> {
                            triggerHapticResponse(context, 400)
                            if (isBen) "🔒 স্ক্রিন স্ট্যান্ডবাই লক করা হল (লং ভাইব্রেশন)" else "🔒 Standby locked target display (Long buzzer)"
                        }
                        "VIBRATE" -> {
                            triggerHapticResponse(context, 200)
                            if (isBen) "📳 ভাইব্রেটর পালস সংকেত ট্রিগার হয়েছে" else "📳 Tested active physical device buzzer pulse"
                        }
                        else -> "⚡ Action Command: $command"
                    }
                }
            }

            // Sync random specs values on sandbox
            _uiState.value = _uiState.value.copy(
                cpuUsage = (20..80).shuffled().first(),
                batteryTemp = (32..42).shuffled().first(),
                freeRamGb = (22..38).shuffled().first() / 10.0
            )

            pushClientLog(
                ClientLog(
                    tag = when {
                        payload.startsWith("CLICK:") -> "click"
                        payload.startsWith("TTS:") || payload.startsWith("CLIPBOARD:") -> "command"
                        else -> "command"
                    },
                    messageBengali = feedback,
                    messageEnglish = feedback
                )
            )
            triggerHapticResponse(context, 45)
        } else {
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    clientWriter?.println(payload)
                    withContext(Dispatchers.Main) {
                        pushClientLog(
                            ClientLog(
                                tag = "command",
                                messageBengali = "পাঠানো হয়েছে: $payload",
                                messageEnglish = "Payload dispatched: $payload"
                            )
                        )
                        triggerHapticResponse(context, 35)
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        pushClientLog(
                            ClientLog(
                                tag = "error",
                                messageBengali = "সংকেত পাঠাতে ব্যর্থ: ${e.localizedMessage}",
                                messageEnglish = "Payload write failed: ${e.localizedMessage}"
                            )
                        )
                    }
                }
            }
        }
    }

    fun stopClient() {
        _uiState.value = _uiState.value.copy(
            connectionStatus = ConnectionStatus.IDLE,
            isSandboxMode = false
        )
        clientJob?.cancel()
        clientJob = null
        try {
            clientSocket?.close()
        } catch (e: Exception) {
            e.printStackTrace()
        }
        clientSocket = null
        clientWriter = null
    }

    override fun onCleared() {
        super.onCleared()
        stopServer()
        stopClient()
    }

    private fun getLocalIpAddress(): String {
        try {
            val interfaces = java.util.Collections.list(NetworkInterface.getNetworkInterfaces())
            for (networkInterface in interfaces) {
                val addresses = java.util.Collections.list(networkInterface.inetAddresses)
                for (address in addresses) {
                    if (!address.isLoopbackAddress) {
                        val sAddr = address.hostAddress ?: ""
                        val isIPv4 = sAddr.indexOf(':') < 0
                        if (isIPv4) return sAddr
                    }
                }
            }
        } catch (ex: Exception) {
            ex.printStackTrace()
        }
        return "192.168.1.101"
    }

    private fun triggerHapticResponse(context: Context, durationMs: Long) {
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vibratorManager = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vibratorManager?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vibrator != null) {
                vibrator.vibrate(VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }
}

// 1. DYNAMIC HOME LANDING FRONTEND
@Composable
fun HomeScreen(viewModel: ScreenControlViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isBengali = uiState.isBengali
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        // Core Top Bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF334155))
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF10B981))
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (isBengali) "কমিউনিকেশন লিংক সক্রিয়" else "SYS LINK ACTIVE",
                    color = Color.White,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }

            Button(
                onClick = { viewModel.toggleLanguage() },
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1E293B)),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Language,
                    contentDescription = "Language",
                    tint = Color(0xFF10B981),
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = if (isBengali) "English" else "বাংলা",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Spacer(modifier = Modifier.height(35.dp))

        // Visual Center Floating Logo Card
        Box(
            modifier = Modifier
                .size(110.dp)
                .clip(RoundedCornerShape(28.dp))
                .background(Color(0xFF1E293B)),
            contentAlignment = Alignment.Center
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize(0.85f)
                    .clip(RoundedCornerShape(20.dp))
                    .background(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color(0xFF1E40AF),
                                Color(0x001E40AF)
                            )
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.PhoneAndroid,
                    contentDescription = "Main logo icon",
                    tint = Color(0xFF3B82F6),
                    modifier = Modifier.size(54.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(20.dp))

        // Titles
        Text(
            text = if (isBengali) "স্ক্রিন কন্ট্রোল" else "Screen Control",
            fontSize = 30.sp,
            fontWeight = FontWeight.Black,
            color = Color.White,
            textAlign = TextAlign.Center
        )
        Text(
            text = if (isBengali) "ফোন টু ফোন রিমোট সাপোর্ট" else "Phone to Phone Support Portal",
            fontSize = 13.sp,
            color = Color(0xFF10B981),
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            letterSpacing = 1.sp,
            modifier = Modifier.padding(top = 2.dp)
        )

        Spacer(modifier = Modifier.height(16.dp))

        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF151D30)),
            border = BorderStroke(1.dp, Color(0xFF1E293B)),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = if (isBengali) 
                    "একটি স্মার্টফোন দিয়ে অন্য ফোনের স্ক্রিন জেশ্চার, অডিও টেক্সট ও সেটিংস রিমোটলি কন্ট্রোল করার প্রফেশনাল লোকাল নেটওয়ার্ক টুল। ট্রায়াল দেওয়ার জন্য আছে ডেমো স্যান্ডবক্স মোড।" 
                    else "Connect and coordinate remote smartphone overlays, speech synthesizer parameters, and system keys locally over secure port bounds. Evaluate using the Sandbox mode.",
                color = Color(0xFF94A3B8),
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                lineHeight = 19.sp,
                modifier = Modifier.padding(16.dp)
            )
        }

        Spacer(modifier = Modifier.height(35.dp))

        // Host button
        Button(
            onClick = {
                viewModel.navigateTo(ScreenMode.HOST)
                viewModel.startHostServer(context)
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp)
                .testTag("host_mode_btn"),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981))
        ) {
            Icon(
                imageVector = Icons.Default.Share, 
                contentDescription = "Host Mode",
                tint = Color.Black
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(horizontalAlignment = Alignment.Start) {
                Text(
                    text = if (isBengali) "হোন হোস্ট (স্ক্রিন শেয়ার)" else "Become Host (Share Screen)",
                    color = Color.Black,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
                Text(
                    text = if (isBengali) "কানেকশন পিন ও আইপি জেনারেট করুন" else "Broadcast connection node",
                    color = Color(0xFF047857),
                    fontSize = 11.sp
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Controller button
        Button(
            onClick = { viewModel.navigateTo(ScreenMode.CONTROLLER) },
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp)
                .testTag("controller_mode_btn"),
            shape = RoundedCornerShape(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3B82F6))
        ) {
            Icon(
                imageVector = Icons.Default.Build, 
                contentDescription = "Controller Mode",
                tint = Color.White
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(horizontalAlignment = Alignment.Start) {
                Text(
                    text = if (isBengali) "হোন কন্ট্রোলার (নিয়ন্ত্রণ করুন)" else "Become Operator (Start Control)",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp
                )
                Text(
                    text = if (isBengali) "হোস্টের স্ক্রিন এবং কি কন্ট্রোল করুন" else "Interact with paired terminal",
                    color = Color(0xFFBFDBFE),
                    fontSize = 11.sp
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            HorizontalDivider(modifier = Modifier.weight(1f), color = Color(0xFF1E293B))
            Text(
                text = if (isBengali) "অথবা দ্রুত পরীক্ষা নিন" else "OR TRY INTEGRATED DEMO",
                color = Color(0xFF475569),
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(horizontal = 12.dp)
            )
            HorizontalDivider(modifier = Modifier.weight(1f), color = Color(0xFF1E293B))
        }

        Spacer(modifier = Modifier.height(20.dp))

        // Sandbox Mode
        OutlinedButton(
            onClick = {
                viewModel.navigateTo(ScreenMode.CONTROLLER)
                viewModel.startSandboxMode()
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(54.dp)
                .testTag("sandbox_mode_btn"),
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(1.5.dp, Color(0xFF3B82F6)),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF3B82F6))
        ) {
            Icon(
                imageVector = Icons.Default.PlayArrow,
                contentDescription = "Sandbox Desk",
                tint = Color(0xFF60A5FA)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = if (isBengali) "কুইক স্যান্ডবক্স টেস্টার (১টি ফোনে)" else "Launch Interactive Sandbox Desk",
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = Color(0xFF60A5FA)
            )
        }

        Spacer(modifier = Modifier.height(35.dp))

        Text(
            text = "v1.0.0 • Local Secure Peer Session Protocol",
            fontSize = 11.sp,
            color = Color(0xFF475569)
        )
    }
}

// 2. HOST SYSTEM DISPLAY
@Composable
fun HostScreen(viewModel: ScreenControlViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isBengali = uiState.isBengali
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = { viewModel.navigateTo(ScreenMode.HOME) },
                modifier = Modifier.background(Color(0xFF1E293B), CircleShape)
            ) {
                Icon(
                    imageVector = Icons.Default.ArrowBack,
                    contentDescription = "Home back",
                    tint = Color.White
                )
            }
            Text(
                text = if (isBengali) "হোস্ট ব্রডকাস্টার" else "Host Broadcaster",
                fontSize = 17.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (uiState.isServerRunning) Color(0x2210B981) else Color(0x22EF4444))
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = if (uiState.isServerRunning) "LIVE" else "OFFLINE",
                    color = if (uiState.isServerRunning) Color(0xFF10B981) else Color(0xFFEF4444),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF151D30)),
            border = BorderStroke(1.dp, Color(0xFF1E293B)),
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = if (isBengali) "কমিউনিকেশন প্যারামিটার" else "Peer Node Parameters",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                )
                Text(
                    text = if (isBengali) 
                        "রিমোট কন্ট্রোলার প্রান্তে সেশন ওপেন করতে নিচের আইপি অ্যাড্রেস ও পিন ইনপুট করুন।" 
                        else "Supply this local IP and session passcode on the Operator Controller desk.",
                    color = Color(0xFF94A3B8),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 4.dp, bottom = 12.dp)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1.1f)
                            .background(Color(0xFF0F172A), RoundedCornerShape(12.dp))
                            .border(1.dp, Color(0xFF1E293B), RoundedCornerShape(12.dp))
                            .padding(12.dp)
                    ) {
                        Text(
                            text = "SERVER IP ADDRESS",
                            color = Color(0xFF64748B),
                            fontSize = 9.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                        Text(
                            text = uiState.hostIpAddress,
                            color = Color(0xFF10B981),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Black,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }

                    Column(
                        modifier = Modifier
                            .weight(0.9f)
                            .background(Color(0xFF0F172A), RoundedCornerShape(12.dp))
                            .border(1.dp, Color(0xFF1E293B), RoundedCornerShape(12.dp))
                            .padding(12.dp)
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "SESSION PIN",
                                color = Color(0xFF64748B),
                                fontSize = 9.sp,
                                fontWeight = FontWeight.Bold,
                                fontFamily = FontFamily.Monospace
                            )
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Regen",
                                tint = Color(0xFF3B82F6),
                                modifier = Modifier
                                    .size(14.dp)
                                    .clickable { viewModel.regeneratePin() }
                            )
                        }
                        Text(
                            text = uiState.generatedPin,
                            color = Color(0xFF3B82F6),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Black,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Color(0xFF1E293B), RoundedCornerShape(10.dp))
                        .padding(10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (isBengali) "কানেক্টেড অপারেটর স্ক্রিন সংখ্যা:" else "Active Bound Screen Connections:",
                        color = Color.White,
                        fontSize = 12.sp
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(if (uiState.connectedClientsCount > 0) Color(0xFF10B981) else Color(0xFF64748B))
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "${uiState.connectedClientsCount} Connected",
                            color = if (uiState.connectedClientsCount > 0) Color(0xFF10B981) else Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Grid parameters list
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TelemetryDashboardCard(
                label = if (isBengali) "সিপিইউ লোড" else "CPU Load",
                value = "${uiState.cpuUsage}%",
                color = Color(0xFF10B981),
                icon = Icons.Default.Build,
                modifier = Modifier.weight(1f)
            )
            TelemetryDashboardCard(
                label = if (isBengali) "ব্যাটারি তাপ" else "Battery Temp",
                value = "${uiState.batteryTemp}°C",
                color = Color(0xFFF59E0B),
                icon = Icons.Default.Warning,
                modifier = Modifier.weight(1f)
            )
            TelemetryDashboardCard(
                label = if (isBengali) "ফ্রি র‍্যাম মেমোরি" else "RAM Remaining",
                value = "${uiState.freeRamGb} GB",
                color = Color(0xFF3B82F6),
                icon = Icons.Default.Info,
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Action Terminal lists
        Text(
            text = if (isBengali) "সক্রিয় কার্যকলাপ লগ (Live Feed Console)" else "Peer Stream Input Logs",
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = Color(0xFF475569),
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.padding(bottom = 6.dp)
        )

        Card(
            colors = CardDefaults.cardColors(containerColor = Color(0xFF0F172A)),
            border = BorderStroke(1.dp, Color(0xFF1E293B)),
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            if (uiState.hostLogs.isEmpty()) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Default.Build,
                            contentDescription = "Logs idle",
                            tint = Color(0xFF1E293B),
                            modifier = Modifier.size(44.dp)
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = if (isBengali) "অপারেটর ইনপুটের জন্য অপেক্ষা করছে..." else "Awaiting paired control signals...",
                            color = Color(0xFF475569),
                            fontSize = 12.sp
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(uiState.hostLogs, key = { it.id }) { log ->
                        ClientLogItem(log = log, isBengali = isBengali)
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Terminal broadcaster button
        Button(
            onClick = {
                viewModel.stopServer()
                viewModel.navigateTo(ScreenMode.HOME)
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("stop_host_sharing_btn"),
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444))
        ) {
            Icon(imageVector = Icons.Default.Stop, contentDescription = "Terminate Broadcast", tint = Color.White)
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = if (isBengali) "ব্রডকাস্ট সেশন অফ করুন" else "Close Broadcast Server",
                fontWeight = FontWeight.Bold,
                fontSize = 14.sp,
                color = Color.White
            )
        }
    }
}

// 3. SECURE CONTROL DESK FRAME
@Composable
fun ControllerScreen(viewModel: ScreenControlViewModel) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val isBengali = uiState.isBengali
    val context = LocalContext.current
    var ttsTextString by remember { mutableStateOf("") }
    var clipTextString by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        // App header bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = {
                    viewModel.stopClient()
                    viewModel.navigateTo(ScreenMode.HOME)
                },
                modifier = Modifier.background(Color(0xFF1E293B), CircleShape)
            ) {
                Icon(
                    imageVector = Icons.Default.ArrowBack,
                    contentDescription = "Arrow back",
                    tint = Color.White
                )
            }

            Text(
                text = if (uiState.isSandboxMode) {
                    if (isBengali) "ভার্চুয়াল স্যান্ডবক্স ডেসক" else "Desktop trial Sandbox"
                } else {
                    if (isBengali) "রিমোট কন্ট্রোল ডেসক" else "Remote Operator Desk"
                },
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White
            )

            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        when (uiState.connectionStatus) {
                            ConnectionStatus.CONNECTED -> Color(0x2210B981)
                            ConnectionStatus.CONNECTING -> Color(0x223B82F6)
                            else -> Color(0x2264748B)
                        }
                    )
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    text = when (uiState.connectionStatus) {
                        ConnectionStatus.CONNECTED -> "CONNECTED"
                        ConnectionStatus.CONNECTING -> "LINKING"
                        else -> "STOPPED"
                    },
                    color = when (uiState.connectionStatus) {
                        ConnectionStatus.CONNECTED -> Color(0xFF10B981)
                        ConnectionStatus.CONNECTING -> Color(0xFF3B82F6)
                        else -> Color(0xFF64748B)
                    },
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Connection Entry Drawer (If offline)
        if (uiState.connectionStatus != ConnectionStatus.CONNECTED && uiState.connectionStatus != ConnectionStatus.CONNECTING) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF151D30)),
                border = BorderStroke(1.dp, Color(0xFF1E293B)),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = if (isBengali) "অপারেটর সেশন ইনিশিয়ালাইজ" else "Launch Secure Remote Support",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                    Text(
                        text = if (isBengali) 
                            "হোস্ট ফোনের স্ক্রিনে চলমান ওয়াইফাই আইপি এবং নির্দিষ্ট পিন কোডটি ইনপুট করুন।" 
                            else "Type the target IP address and active pin configuration generated from host phone.",
                        color = Color(0xFF94A3B8),
                        fontSize = 12.sp,
                        modifier = Modifier.padding(top = 4.dp, bottom = 12.dp)
                    )

                    // Diagnostic connection logs
                    if (uiState.connectionError != null) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(Color(0x22EF4444), RoundedCornerShape(10.dp))
                                .border(1.dp, Color(0xFFEF4444), RoundedCornerShape(10.dp))
                                .padding(10.dp)
                        ) {
                            Text(
                                text = uiState.connectionError ?: "",
                                color = Color(0xFFFCA5A5),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Spacer(modifier = Modifier.height(10.dp))
                    }

                    OutlinedTextField(
                        value = uiState.targetIpAddress,
                        onValueChange = { viewModel.updateTargetIp(it) },
                        label = { Text(if (isBengali) "হোস্ট বা সার্ভার আইপি" else "Server IP (e.g. 192.168.1.100)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("target_ip_input"),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Color(0xFF3B82F6),
                            unfocusedBorderColor = Color(0xFF1E293B),
                            focusedLabelColor = Color(0xFF3B82F6),
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        ),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Next
                        ),
                        leadingIcon = {
                            Icon(imageVector = Icons.Default.Wifi, contentDescription = null, tint = Color(0xFF3B82F6))
                        }
                    )

                    Spacer(modifier = Modifier.height(12.dp))

                    OutlinedTextField(
                        value = uiState.targetPin,
                        onValueChange = { viewModel.updateTargetPin(it) },
                        label = { Text(if (isBengali) "৬-সংখ্যার গোপন পিন" else "6-Digit Security Code") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("target_pin_input"),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Color(0xFF3B82F6),
                            unfocusedBorderColor = Color(0xFF1E293B),
                            focusedLabelColor = Color(0xFF3B82F6),
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        ),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Number,
                            imeAction = ImeAction.Done
                        ),
                        leadingIcon = {
                            Icon(imageVector = Icons.Default.Lock, contentDescription = null, tint = Color(0xFF3B82F6))
                        }
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    Button(
                        onClick = { viewModel.connectToHostDevice(uiState.targetIpAddress, uiState.targetPin, context) },
                        enabled = uiState.targetIpAddress.isNotEmpty() && uiState.targetPin.length == 6,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                            .testTag("establish_network_bridge_btn"),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3B82F6))
                    ) {
                        Text(
                            text = if (isBengali) "সংযুক্ত সেশন স্থাপন করুন" else "Open Operator Connection",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Sandbox info panel
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF0F172A), RoundedCornerShape(12.dp))
                    .border(1.dp, Color(0xFF1E293B), RoundedCornerShape(12.dp))
                    .clickable { viewModel.startSandboxMode() }
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = "Play sandbox",
                    tint = Color(0xFF10B981),
                    modifier = Modifier.size(28.dp)
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column {
                    Text(
                        text = if (isBengali) "২য় ফোন ছাড়া একা টেস্ট করবেন?" else "Single-phone trial sandbox?",
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (isBengali) "দ্রুত ট্রায়ালের জন্য আমাদের ডেমো অ্যাসিস্ট্যান্স ডেস্ক অন করুন।" else "Evaluate features and commands inside local loop deck.",
                        color = Color(0xFF64748B),
                        fontSize = 11.sp
                    )
                }
            }
        } else {
            // OPERATOR INTERCONNECT CONTROLLER DECK ACTIVE
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Wifi,
                    contentDescription = null,
                    tint = Color(0xFF10B981),
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = if (uiState.isSandboxMode) {
                        if (isBengali) "স্যান্ডবক্স সেশন সক্রিয়" else "Active Sandbox Workspace"
                    } else {
                        if (isBengali) "অপারেটর সেশন লাইভ আইপি: ${uiState.targetIpAddress}" else "Linked Session: ${uiState.targetIpAddress}"
                    },
                    color = Color(0xFF10B981),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = FontFamily.Monospace
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
            ) {
                // PART A: Virtual Phone Viewport Touchpad
                Text(
                    text = if (isBengali) "ভার্চুয়াল স্ক্রীন ভিউপোর্ট (স্পর্শ করুন)" else "Remote Interaction Touchpad (Tap Screen)",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF64748B),
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(bottom = 6.dp)
                )

                var lastClickCoord by remember { mutableStateOf<Offset?>(null) }
                val rippleScaleAnim = remember { Animatable(0f) }

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(230.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xFF111827))
                        .border(3.dp, Color(0xFF475569), RoundedCornerShape(20.dp))
                        .pointerInput(Unit) {
                            detectTapGestures { offset ->
                                val xPct = Math.round((offset.x / size.width) * 100).toInt()
                                val yPct = Math.round((offset.y / size.height) * 100).toInt()
                                viewModel.sendRemoteCommand("CLICK", "$xPct,$yPct", context)

                                lastClickCoord = offset
                                CoroutineScope(Dispatchers.Main).launch {
                                    rippleScaleAnim.snapTo(0f)
                                    rippleScaleAnim.animateTo(1f, tween(300))
                                    lastClickCoord = null
                                }
                            }
                        }
                        .drawBehind {
                            // Render a nice high-tech layout grid
                            val gridX = size.width / 8f
                            val gridY = size.height / 8f
                            for (col in 1..7) {
                                val x = col * gridX
                                drawLine(color = Color(0x12475569), start = Offset(x, 0f), end = Offset(x, size.height), strokeWidth = 1f)
                            }
                            for (row in 1..7) {
                                val y = row * gridY
                                drawLine(color = Color(0x12475569), start = Offset(0f, y), end = Offset(size.width, y), strokeWidth = 1f)
                            }
                        },
                    contentAlignment = Alignment.Center
                ) {
                    // Mobile notifications bar mock
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                            .align(Alignment.TopCenter),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "10:42",
                            color = Color(0xFF64748B),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            fontFamily = FontFamily.Monospace
                        )
                        Box(
                            modifier = Modifier
                                .width(50.dp)
                                .height(10.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color.Black)
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(imageVector = Icons.Default.Wifi, contentDescription = null, tint = Color(0xFF64748B), modifier = Modifier.size(10.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Icon(imageVector = Icons.Default.BatteryFull, contentDescription = null, tint = Color(0xFF10B981), modifier = Modifier.size(10.dp))
                        }
                    }

                    // Viewport layout contents
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Default.Android,
                            contentDescription = "System frame icon",
                            tint = Color(0xFF10B981).copy(alpha = 0.22f),
                            modifier = Modifier.size(54.dp)
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = if (isBengali) "রিমোট স্ক্রিন সেশন মিরর" else "Remote Viewport Interface",
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = if (isBengali) "এখানে ট্যাপ করলে ক্লিকে জেশ্চার হোস্ট ফোনে চলে যাবে।" else "Grounded gesture taps here stream live coordinates.",
                            color = Color(0xFF475569),
                            fontSize = 11.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 2.dp)
                        )
                    }

                    // Display custom clicked pointer feedback
                    lastClickCoord?.let { pt ->
                        Box(
                            modifier = Modifier
                                .absoluteOffset(
                                    x = (pt.x / LocalContext.current.resources.displayMetrics.density).dp - 20.dp,
                                    y = (pt.y / LocalContext.current.resources.displayMetrics.density).dp - 20.dp
                                )
                                .size(40.dp)
                                .border(
                                    width = (3 * (1 - rippleScaleAnim.value)).dp,
                                    color = Color(0xFF10B981).copy(alpha = 1 - rippleScaleAnim.value),
                                    shape = CircleShape
                                )
                                .background(
                                    color = Color(0xFF10B981).copy(alpha = 0.3f * (1 - rippleScaleAnim.value)),
                                    shape = CircleShape
                                )
                        )
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Diagnostic parameters
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    TelemetryMiniBadge(prefix = "CPU", value = "${uiState.cpuUsage}%", labelColor = Color(0xFF10B981))
                    TelemetryMiniBadge(prefix = "TEMP", value = "${uiState.batteryTemp}°C", labelColor = Color(0xFFF59E0B))
                    TelemetryMiniBadge(prefix = "RAM", value = "${uiState.freeRamGb}GB", labelColor = Color(0xFF3B82F6))
                    TelemetryMiniBadge(prefix = "LATENCY", value = "12ms", labelColor = Color(0xFF10B981))
                }

                Spacer(modifier = Modifier.height(16.dp))

                // PART B: Command Action toolpad buttons
                Text(
                    text = if (isBengali) "অপারেটর সমর্থন দ্রুত কমান্ড কি" else "Remote Command Actions Terminal",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF64748B),
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(bottom = 6.dp)
                )

                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF151D30)),
                    border = BorderStroke(1.dp, Color(0xFF1E293B)),
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CommandTriggerButton(
                                label = if (isBengali) "হোম কী (Home)" else "Host Home",
                                icon = Icons.Default.Home,
                                color = Color(0xFF3B82F6),
                                onClick = { viewModel.sendRemoteCommand("HOME", context = context) },
                                modifier = Modifier.weight(1f)
                            )
                            CommandTriggerButton(
                                label = if (isBengali) "ব্যাক কী (Back)" else "Host Back",
                                icon = Icons.Default.ArrowBack,
                                color = Color(0xFF3B82F6),
                                onClick = { viewModel.sendRemoteCommand("BACK", context = context) },
                                modifier = Modifier.weight(1f)
                            )
                            CommandTriggerButton(
                                label = if (isBengali) "ভলিউম +" else "Volume +",
                                icon = Icons.Default.ArrowUpward,
                                color = Color(0xFF10B981),
                                onClick = { viewModel.sendRemoteCommand("VOL_UP", context = context) },
                                modifier = Modifier.weight(1f)
                            )
                        }

                        Spacer(modifier = Modifier.height(8.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CommandTriggerButton(
                                label = if (isBengali) "ভাইব্রেটর চেক" else "Buzz Check",
                                icon = Icons.Default.Check,
                                color = Color(0xFFF59E0B),
                                onClick = { viewModel.sendRemoteCommand("VIBRATE", context = context) },
                                modifier = Modifier.weight(1f)
                            )
                            CommandTriggerButton(
                                label = if (isBengali) "স্ক্রিন লক" else "Sleep Lock",
                                icon = Icons.Default.Warning,
                                color = Color(0xFFEF4444),
                                onClick = { viewModel.sendRemoteCommand("LOCK", context = context) },
                                modifier = Modifier.weight(1f)
                            )
                            CommandTriggerButton(
                                label = if (isBengali) "ডিভাইস সেটিংস" else "Host Settings",
                                icon = Icons.Default.Settings,
                                color = Color(0xFF64748B),
                                onClick = { viewModel.sendRemoteCommand("SETTINGS", context = context) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // PART C: Speak text via system TTS
                Text(
                    text = if (isBengali) "ডিভাইস প্লে টিটিএস ভয়েস নির্দেশ" else "Speak Speech Guidance on Host Speaker",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF64748B),
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(bottom = 6.dp)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = ttsTextString,
                        onValueChange = { ttsTextString = it },
                        placeholder = { Text(if (isBengali) "যেমনে: হেল্প করছি, আপনি এখানে ক্লিক দিন" else "Format: Let me guide you, click settings", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("tts_text_input"),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Color(0xFF10B981),
                            unfocusedBorderColor = Color(0xFF1E293B),
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        ),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            onSend = {
                                if (ttsTextString.isNotEmpty()) {
                                    viewModel.sendRemoteCommand("TTS", ttsTextString, context)
                                    ttsTextString = ""
                                }
                            }
                        )
                    )

                    Button(
                        onClick = {
                            if (ttsTextString.isNotEmpty()) {
                                viewModel.sendRemoteCommand("TTS", ttsTextString, context)
                                ttsTextString = ""
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981)),
                        modifier = Modifier
                            .height(56.dp)
                            .testTag("tts_send_btn"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(imageVector = Icons.Default.ArrowForward, contentDescription = "TTS voice", tint = Color.Black)
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // PART D: Sycned Clipboard values
                Text(
                    text = if (isBengali) "লেখা রিমোটলি ক্লিপবোর্ডে কপি করুন" else "Push and copy text on Host Clipboard",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF64748B),
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(bottom = 6.dp)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = clipTextString,
                        onValueChange = { clipTextString = it },
                        placeholder = { Text(if (isBengali) "যেকোনো লেখা বা ডিরেক্টরি ইউআরএল..." else "Any address, string link, directory...", fontSize = 12.sp) },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("clipboard_sync_input"),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = Color(0xFF3B82F6),
                            unfocusedBorderColor = Color(0xFF1E293B),
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        )
                    )

                    Button(
                        onClick = {
                            if (clipTextString.isNotEmpty()) {
                                viewModel.sendRemoteCommand("CLIPBOARD", clipTextString, context)
                                clipTextString = ""
                            }
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF3B82F6)),
                        modifier = Modifier
                            .height(56.dp)
                            .testTag("clipboard_send_btn"),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(imageVector = Icons.Default.Check, contentDescription = "Sync clip text")
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // PART E: Dispatched Logs
                Text(
                    text = if (isBengali) "কন্ট্রোলার প্রেরিত কার্যকলাপ লগ" else "Emitted Command Logs Feed",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color(0xFF475569),
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(bottom = 6.dp)
                )

                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFF0F172A)),
                    border = BorderStroke(1.dp, Color(0xFF1E293B)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(150.dp)
                ) {
                    if (uiState.clientLogs.isEmpty()) {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = if (isBengali) "কোনো আদেশের ইতিহাস নেই।" else "No log messages dispatched yet.",
                                color = Color(0xFF475569),
                                fontSize = 12.sp
                            )
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(uiState.clientLogs, key = { it.id }) { log ->
                                ClientLogItem(log = log, isBengali = isBengali)
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))
            }

            Button(
                onClick = {
                    viewModel.stopClient()
                    viewModel.navigateTo(ScreenMode.HOME)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("terminate_session_btn"),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444))
            ) {
                Icon(imageVector = Icons.Default.Warning, contentDescription = "Disconnect")
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isBengali) "সংযোগ বিচ্ছিন্ন করুন (Close Support)" else "Terminate Remote Support",
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = Color.White
                )
            }
        }
    }
}

// SUPPORTING TILES DESIGN
@Composable
fun TelemetryDashboardCard(
    label: String,
    value: String,
    color: Color,
    icon: ImageVector,
    modifier: Modifier = Modifier
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF151D30)),
        border = BorderStroke(1.dp, Color(0xFF1E293B)),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = color,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = value,
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Black,
                fontFamily = FontFamily.Monospace
            )
            Text(
                text = label,
                color = Color(0xFF64748B),
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

@Composable
fun TelemetryMiniBadge(prefix: String, value: String, labelColor: Color) {
    Row(
        modifier = Modifier
            .background(Color(0xFF1E293B), RoundedCornerShape(6.dp))
            .border(1.dp, Color(0xFF334155), RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "$prefix:",
            color = labelColor,
            fontSize = 9.sp,
            fontWeight = FontWeight.Black,
            fontFamily = FontFamily.Monospace
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = value,
            color = Color.White,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = FontFamily.Monospace
        )
    }
}

@Composable
fun CommandTriggerButton(
    label: String,
    icon: ImageVector,
    color: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F172A)),
        border = BorderStroke(1.dp, Color(0xFF1E293B)),
        shape = RoundedCornerShape(12.dp),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
        modifier = modifier.height(52.dp)
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(imageVector = icon, contentDescription = null, tint = color, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.height(2.dp))
            Text(text = label, color = Color.White, fontSize = 9.sp)
        }
    }
}

@Composable
fun ClientLogItem(log: ClientLog, isBengali: Boolean) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF151D30), RoundedCornerShape(8.dp))
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f)
        ) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(
                        when (log.tag) {
                            "click" -> Color(0x3310B981)
                            "command" -> Color(0x333B82F6)
                            "connect" -> Color(0x33F59E0B)
                            "error" -> Color(0x33EF4444)
                            else -> Color(0x3364748B)
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = when (log.tag) {
                        "click" -> Icons.Default.TouchApp
                        "command" -> Icons.Default.Build
                        "connect" -> Icons.Default.Share
                        "error" -> Icons.Default.Warning
                        else -> Icons.Default.Info
                    },
                    contentDescription = null,
                    tint = when (log.tag) {
                        "click" -> Color(0xFF10B981)
                        "command" -> Color(0xFF3B82F6)
                        "connect" -> Color(0xFFF59E0B)
                        "error" -> Color(0xFFEF4444)
                        else -> Color(0xFF94A3B8)
                    },
                    modifier = Modifier.size(12.dp)
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = if (isBengali) log.messageBengali else log.messageEnglish,
                color = Color.White,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.Medium
            )
        }
        Text(
            text = log.timestamp,
            color = Color(0xFF475569),
            fontSize = 9.sp,
            fontFamily = FontFamily.Monospace,
            modifier = Modifier.padding(start = 4.dp)
        )
    }
}
