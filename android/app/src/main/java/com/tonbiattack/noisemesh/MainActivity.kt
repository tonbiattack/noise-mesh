package com.tonbiattack.noisemesh

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tonbiattack.noisemesh.measurement.MeasurementService
import com.tonbiattack.noisemesh.measurement.SensorPhase
import com.tonbiattack.noisemesh.measurement.SensorStateStore
import com.tonbiattack.noisemesh.measurement.SensorUiState
import com.tonbiattack.noisemesh.event.DetectedEvent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private var hasMicPermission by mutableStateOf(false)

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            val micGranted = results[Manifest.permission.RECORD_AUDIO] ?: hasMicPermission
            hasMicPermission = micGranted
            if (micGranted) {
                MeasurementService.start(this)
            } else {
                SensorStateStore.update {
                    it.copy(
                        phase = SensorPhase.PERMISSION_REQUIRED,
                        message = "マイク権限が拒否されました。設定から権限を許可してください。",
                    )
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hasMicPermission = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        setContent {
            MaterialTheme {
                val state by SensorStateStore.state.collectAsStateWithLifecycle()
                Surface(modifier = Modifier.fillMaxSize()) {
                    SensorScreen(
                        state = state,
                        hasMicPermission = hasMicPermission,
                        onStart = ::onStartPressed,
                        onStop = { MeasurementService.stop(this) },
                    )
                }
            }
        }
    }

    private fun onStartPressed() {
        if (hasMicPermission) {
            MeasurementService.start(this)
        } else {
            val requests = mutableListOf(Manifest.permission.RECORD_AUDIO)
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                requests += Manifest.permission.POST_NOTIFICATIONS
            }
            permissionLauncher.launch(requests.toTypedArray())
        }
    }
}

@Composable
private fun SensorScreen(
    state: SensorUiState,
    hasMicPermission: Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
) {
    val running = state.phase == SensorPhase.RUNNING || state.phase == SensorPhase.STARTING
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Noise Mesh Sensor", style = MaterialTheme.typography.headlineSmall)
        StatusCard(state, hasMicPermission)

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = onStart,
                enabled = !running,
                modifier = Modifier.weight(1f),
            ) { Text("計測開始") }
            Button(
                onClick = onStop,
                enabled = running,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                ),
                modifier = Modifier.weight(1f),
            ) { Text("計測停止") }
        }

        LevelCard(state)
        EventsCard(state)
        AudioConfigCard(state)
    }
}

@Composable
private fun EventsCard(state: SensorUiState) {
    val timeFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text("検出イベント（未校正 dBFS）", fontWeight = FontWeight.Bold)
            if (state.recentEvents.isEmpty()) {
                Text("まだイベントはありません。")
            } else {
                Text("検出件数: ${state.eventCount} 件（直近 ${state.recentEvents.size} 件を表示）")
                state.recentEvents.forEach { event ->
                    Text(
                        text = formatEvent(event, timeFormat),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            Text("閾値: 開始 ${"%.1f".format(com.tonbiattack.noisemesh.event.EventThresholds().startDbfs)} dBFS / 終了 ${"%.1f".format(com.tonbiattack.noisemesh.event.EventThresholds().endDbfs)} dBFS（設定可能）", style = MaterialTheme.typography.bodySmall)
            Text("イベントは音源や人物を特定しません。", style = MaterialTheme.typography.bodySmall)
        }
    }
}

private fun formatEvent(event: DetectedEvent, timeFormat: SimpleDateFormat): String {
    val start = timeFormat.format(Date(event.startedAtMs))
    val end = event.endedAtMs?.let { timeFormat.format(Date(it)) } ?: "継続中"
    val flags = event.qualityFlags.joinToString(", ") { it.wireName }.ifEmpty { "なし" }
    return "$start–$end ピーク ${"%.1f".format(event.peakDbfs)} dBFS / 閾値 ${"%.1f".format(event.thresholdDbfs)} dBFS / 品質 $flags"
}

@Composable
private fun StatusCard(state: SensorUiState, hasMicPermission: Boolean) {
    val timeFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    val label = when (state.phase) {
        SensorPhase.IDLE -> "待機中"
        SensorPhase.PERMISSION_REQUIRED -> "マイク権限が必要です"
        SensorPhase.STARTING -> "計測を開始しています…"
        SensorPhase.RUNNING -> "計測中（画面消灯後も継続します）"
        SensorPhase.STOPPED -> "停止しました"
        SensorPhase.MIC_UNAVAILABLE -> "マイクを使用できません"
        SensorPhase.READ_ERROR -> "マイクの読み取りが中断されました"
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text("状態: $label", fontWeight = FontWeight.Bold)
            if (!hasMicPermission) {
                Text("RECORD_AUDIO 権限が必要です。計測開始ボタンから許可できます。")
            }
            state.message?.let { Text(it) }
            state.sessionId?.let { Text("session: $it") }
            if (state.measurementsCaptured > 0) {
                Text("取得した 1 秒値: ${state.measurementsCaptured} 件")
                state.latest?.let {
                    Text("マイク音源を開いていた時刻: ${timeFormat.format(Date(it.capturedAtMs))}")
                }
            }
            Text("停止・権限拒否・マイク競合の状態がここに表示されます。", style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun LevelCard(state: SensorUiState) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text("最新の音量（未校正の相対値 dBFS）", fontWeight = FontWeight.Bold)
            val latest = state.latest
            if (latest == null) {
                Text("まだ計測値はありません。")
            } else {
                val flags = latest.qualityFlags.joinToString(", ") { it.wireName }.ifEmpty { "なし" }
                Text("RMS: ${"%.1f".format(latest.rmsDbfs)} dBFS")
                Text("ピーク: ${"%.1f".format(latest.peakDbfs)} dBFS")
                Text("品質フラグ: $flags")
                Text("この値は dB SPL / dBA ではありません（未校正）。", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun AudioConfigCard(state: SensorUiState) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text("音源設定", fontWeight = FontWeight.Bold)
            val config = state.audioConfig
            if (config == null) {
                Text("計測開始時に実際の音源設定、サンプリングレート、処理可否を記録します。")
            } else {
                Text("音源: ${config.sourceName}")
                Text("サンプリングレート: ${config.sampleRateHz} Hz")
                Text("チャンネル: mono, ${config.encoding}")
                Text("処理: ${config.inputProcessing}（OS の AGC/ノイズ抑制が完全に無いとは限りません）")
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text("PCM はメモリ内で処理後に破棄され、録音や音声送信は行いません。", style = MaterialTheme.typography.bodySmall)
        }
    }
}
