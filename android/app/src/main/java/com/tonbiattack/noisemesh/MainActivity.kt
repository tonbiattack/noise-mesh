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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import com.tonbiattack.noisemesh.sync.SyncManager
import com.tonbiattack.noisemesh.sync.SyncUiState
import com.tonbiattack.noisemesh.sync.defaultAudioConfig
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
                val syncState by SyncManager.state.collectAsStateWithLifecycle()
                Surface(modifier = Modifier.fillMaxSize()) {
                    SensorScreen(
                        state = state,
                        syncState = syncState,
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
    syncState: SyncUiState,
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
        SyncCard(syncState, state)
    }
}

@Composable
private fun SyncCard(syncState: SyncUiState, sensorState: SensorUiState) {
    var baseUrl by remember { mutableStateOf(syncState.baseUrl) }
    var room by remember { mutableStateOf(syncState.room) }
    var displayName by remember { mutableStateOf(syncState.displayName) }
    var code by remember { mutableStateOf("") }
    val timeFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("サーバー接続・登録", fontWeight = FontWeight.Bold)
            OutlinedTextField(
                value = baseUrl,
                onValueChange = { baseUrl = it },
                label = { Text("サーバー URL（https://…、localhost のみ http://）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = room,
                onValueChange = { room = it },
                label = { Text("部屋名") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = displayName,
                onValueChange = { displayName = it },
                label = { Text("表示名（任意）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = code,
                onValueChange = { code = it },
                label = { Text("登録コード（XXXX-XXXX）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { SyncManager.register(code, baseUrl, room, displayName, sensorState.audioConfig ?: defaultAudioConfig()) },
                    enabled = !syncState.pairingInProgress,
                    modifier = Modifier.weight(1f),
                ) { Text(if (syncState.pairingInProgress) "登録中…" else "登録") }
                OutlinedButton(
                    onClick = { SyncManager.updateSettings(baseUrl, room, displayName) },
                    enabled = !syncState.pairingInProgress,
                    modifier = Modifier.weight(1f),
                ) { Text("設定を保存") }
            }
            if (syncState.paired) {
                OutlinedButton(
                    onClick = { SyncManager.forgetSensor() },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text("この端末の登録情報を削除") }
            }
            syncState.pairingMessage?.let { Text(it) }
            Text(
                if (syncState.paired) "状態: 登録済み" else "状態: 未登録",
                fontWeight = FontWeight.Bold,
            )
            syncState.sensorId?.let { Text("センサー ID: $it") }
            syncState.lastSuccessAtMs?.let {
                Text("最終送信成功: ${timeFormat.format(Date(it))}")
            }
            Text("未送信キュー: ${syncState.queueSize} 件")
            if (syncState.droppedCount > 0) {
                val at = syncState.lastDroppedAtMs?.let { "（最終破棄 ${timeFormat.format(Date(it))}）" } ?: ""
                Text("保持上限超過などで破棄: ${syncState.droppedCount} 件$at")
            }
            if (syncState.offline) {
                Text("接続状態: オフライン（送信を再試行しています）", fontWeight = FontWeight.Bold)
            } else if (syncState.paired) {
                Text("接続状態: オンライン")
            }
            syncState.lastError?.let {
                Text("送信エラー: $it", style = MaterialTheme.typography.bodySmall)
            }
            syncState.thresholds?.let { t ->
                Text(
                    "サーバー閾値: 開始 ${"%.1f".format(t.startDbfs)} / 終了 ${"%.1f".format(t.endDbfs)} dBFS, 開始保持 ${t.startHoldMs} ms, 終了保持 ${t.endHoldMs} ms, 結合 ${t.mergeGapMs} ms, クールダウン ${t.cooldownMs} ms",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text(
                "1 秒値は最大 30 秒ごとにまとめて送信し、heartbeat は 60 秒ごとです。未送信分は端末内に最大 24 時間保持し、復帰後に重複なく再送します。音声そのものは送信しません。",
                style = MaterialTheme.typography.bodySmall,
            )
        }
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
