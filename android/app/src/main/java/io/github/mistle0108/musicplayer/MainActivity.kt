package io.github.mistle0108.musicplayer

import android.os.Bundle
import android.os.Build
import android.content.pm.PackageManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.media3.common.Player
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.barcode.common.Barcode
import java.text.DateFormat
import java.util.Date

private val FavoriteColor = Color(0xFFEF705F)

class MainActivity : ComponentActivity() {
    override fun onResume() {
        super.onResume()
        if (Build.VERSION.SDK_INT < 37 || checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK") == PackageManager.PERMISSION_GRANTED)
            ViewModelProvider(this)[ConnectionViewModel::class.java].checkForUpdates()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
        )
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        val model = ViewModelProvider(this)[ConnectionViewModel::class.java]
        val player = ViewModelProvider(this)[PlayerViewModel::class.java]
        model.onSettings = player::applySettings
        setContent {
            var pending by remember { mutableStateOf("sync") }
            val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
                if (allowed) when (pending) { "pair" -> model.pair(); "catalog" -> model.readCatalog(); else -> model.sync() }
                else model.permissionDenied()
            }
            val action: (String) -> Unit = { operation ->
                pending = operation
                if (operation != "pair" || model.validateInput()) {
                    if (Build.VERSION.SDK_INT >= 37 && checkSelfPermission("android.permission.ACCESS_LOCAL_NETWORK") != PackageManager.PERMISSION_GRANTED)
                        permission.launch("android.permission.ACCESS_LOCAL_NETWORK")
                    else when (operation) { "pair" -> model.pair(); "catalog" -> model.readCatalog(); else -> model.sync() }
                }
            }
            MusicPlayerApp(model, player, action, onScan = {
                GmsBarcodeScanning.getClient(this, GmsBarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build()).startScan()
                    .addOnSuccessListener { model.scanned(it.rawValue ?: "") }.addOnFailureListener { model.scanFailed() }
            })
        }
    }
}

@Composable
private fun MusicPlayerApp(model: ConnectionViewModel, player: PlayerViewModel, action: (String) -> Unit, onScan: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var queue by rememberSaveable { mutableStateOf(false) }
    var playlistId by rememberSaveable { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
    var titleSort by rememberSaveable { mutableStateOf(false) }
    val library = model.library
    val current = library.tracks.firstOrNull { it.id == player.currentId }
    BackHandler(expanded || queue || playlistId != null) { when { queue -> queue = false; expanded -> expanded = false; else -> playlistId = null } }
    MaterialTheme(colorScheme = lightColorScheme(
        primary = Color(0xFF3C78B5), onPrimary = Color.White,
        primaryContainer = Color(0xFFE4EDF6), onPrimaryContainer = Color(0xFF213D58),
        inversePrimary = Color(0xFFA8CFF6),
        secondary = Color(0xFF516579), onSecondary = Color.White,
        secondaryContainer = Color(0xFFDDE7F0), onSecondaryContainer = Color(0xFF263B50),
        tertiary = Color(0xFF526879), onTertiary = Color.White,
        tertiaryContainer = Color(0xFFDFEAF3), onTertiaryContainer = Color(0xFF293F50),
        background = Color(0xFFF6F8FB), onBackground = Color(0xFF252D39),
        surface = Color(0xFFF6F8FB), onSurface = Color(0xFF252D39),
        surfaceVariant = Color(0xFFE7EDF3), onSurfaceVariant = Color(0xFF697789),
        surfaceTint = Color(0xFF3C78B5),
        outline = Color(0xFF7D8796), outlineVariant = Color(0xFFD9E1EA),
        inverseSurface = Color(0xFF2D3642), inverseOnSurface = Color(0xFFF6F8FB),
        surfaceBright = Color(0xFFF6F8FB), surfaceDim = Color(0xFFDCE3EB),
        surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF0F4F8),
        surfaceContainer = Color(0xFFEBF0F5), surfaceContainerHigh = Color(0xFFE5ECF3),
        surfaceContainerHighest = Color(0xFFDFE7EF),
    )) {
        Scaffold(modifier = Modifier.fillMaxSize(), bottomBar = {
            if (!expanded && !queue) Column {
                if (player.currentId != null) Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth().clickable { expanded = true }) {
                    Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Cover(current?.artwork, Modifier.size(44.dp))
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Text(player.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                            Text(player.artist, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                        }
                        Action(if (player.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (player.playing) "일시정지" else "재생", player::toggle)
                        Action(Icons.Rounded.SkipNext, "다음 곡", player::next)
                    }
                }
                NavigationBar {
                    listOf("모든 음악" to Icons.Rounded.LibraryMusic, "즐겨찾기" to Icons.Rounded.FavoriteBorder, "플리" to Icons.Rounded.QueueMusic, "PC 연동" to Icons.Rounded.Computer).forEachIndexed { index, item ->
                        NavigationBarItem(selected = tab == index, onClick = { tab = index; playlistId = null; search = "" }, icon = { Icon(item.second, item.first, tint = if (index == 1) FavoriteColor else LocalContentColor.current) }, label = { Text(item.first) })
                    }
                }
            }
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding)) {
                player.error?.let { Text(it, Modifier.fillMaxWidth().padding(12.dp), color = MaterialTheme.colorScheme.error) }
                when {
                    queue -> {
                        PageTitle("재생 대기열", "${player.queue.size}곡", back = { queue = false })
                        val byId = library.tracks.associateBy { it.id }
                        LazyColumn { itemsIndexed(player.queue) { i, id ->
                            ListItem(headlineContent = { Text(byId[id]?.title ?: "라이브러리에서 제외된 음악", maxLines = 1) }, supportingContent = { Text(byId[id]?.artist ?: "") },
                                leadingContent = { Text(if (i == player.queueIndex) "▶" else "${i + 1}") }, modifier = Modifier.clickable { player.jump(i) })
                        } }
                    }
                    expanded -> {
                        PageTitle("지금 재생 중", "폰에 저장된 음악", back = { expanded = false })
                        Column(Modifier.fillMaxSize().padding(horizontal = 24.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                val coverSize = minOf(maxWidth * .85f, maxHeight)
                                Cover(current?.artwork, Modifier.size(coverSize))
                            }
                            Spacer(Modifier.height(16.dp))
                            Text(player.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(8.dp))
                            Text(player.artist, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                                if (player.currentId in library.favorites) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Rounded.Favorite, "PC 즐겨찾기", Modifier.size(14.dp), tint = FavoriteColor)
                                        Spacer(Modifier.width(6.dp))
                                        Text("PC 즐겨찾기", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                } else Spacer(Modifier.width(1.dp))
                                IconButton(onClick = { queue = true }) { Icon(Icons.Rounded.QueueMusic, "재생 대기열 · ${player.queue.size}곡") }
                            }
                            PlaybackProgress(player)
                            Spacer(Modifier.height(12.dp))
                            PlaybackControls(player)
                            Spacer(Modifier.height(12.dp))
                        }
                    }
                    tab == 3 -> PcScreen(model, action, onScan)
                    tab == 2 && playlistId == null -> {
                        PageTitle("플레이리스트", "PC와 같은 순서 · ${library.playlists.size}개")
                        if (library.playlists.isEmpty()) Empty("플레이리스트가 없습니다", "PC에서 플리를 만든 뒤 동기화해주세요.")
                        val tracksById = remember(library.tracks) { library.tracks.associateBy { it.id } }
                        LazyColumn { itemsIndexed(library.playlists) { _, p ->
                            val playable = p.trackIds.mapNotNull(tracksById::get).filter(model::ready)
                            ListItem(headlineContent = { Text(p.name, fontWeight = FontWeight.SemiBold) }, supportingContent = { Text("${p.trackIds.size}곡 · PC 플레이리스트") },
                                leadingContent = { Icon(Icons.Rounded.QueueMusic, null) },
                                trailingContent = {
                                    FilledIconButton(onClick = { player.play(playable) }, enabled = playable.isNotEmpty()) {
                                        Icon(Icons.Rounded.PlayArrow, "${p.name} 바로 재생")
                                    }
                                }, modifier = Modifier.clickable { playlistId = p.id })
                        } }
                    }
                    else -> {
                        val playlist = library.playlists.firstOrNull { it.id == playlistId }
                        val tracks = if (playlist != null) playlist.trackIds.mapNotNull { id -> library.tracks.firstOrNull { it.id == id } }
                            else library.tracks.filter { tab != 1 || it.id in library.favorites }.filter { search.isBlank() || it.title.contains(search, true) || it.artist.contains(search, true) }
                                .let { if (titleSort) it.sortedBy { t -> t.title.lowercase() } else it }
                        val ready = tracks.filter(model::ready)
                        PageTitle(playlist?.name ?: if (tab == 1) "즐겨찾기" else "모든 음악", "${tracks.size}곡 · 폰에 저장 ${ready.size}곡", if (playlist != null) ({ playlistId = null }) else null)
                        if (playlist == null) OutlinedTextField(search, { search = it }, modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                            placeholder = { Text("제목, 아티스트 검색") }, leadingIcon = { Icon(Icons.Rounded.Search, null) }, singleLine = true, shape = RoundedCornerShape(16.dp))
                        Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Button(onClick = { player.play(ready) }, enabled = ready.isNotEmpty()) { Icon(Icons.Rounded.PlayArrow, null); Text("전체 재생") }
                            if (playlist == null) TextButton(onClick = { titleSort = !titleSort }) { Text(if (titleSort) "제목순 ↕" else "PC 순서 ↕") }
                        }
                        if (tracks.isEmpty()) Empty("아직 음악이 없습니다", if (tab == 1) "PC의 즐겨찾기가 여기에 표시됩니다." else "PC 연동에서 음악을 동기화해주세요.")
                        LazyColumn(Modifier.weight(1f)) { itemsIndexed(tracks) { index, track ->
                            TrackRow(track, model.ready(track), track.id in library.favorites, track.id == player.currentId,
                                play = { player.play(ready, tracks.take(index).count(model::ready)) }, next = { player.next(track) })
                        } }
                    }
                }
            }
        }
    }
}

@Composable
private fun PcScreen(model: ConnectionViewModel, action: (String) -> Unit, onScan: () -> Unit) {
    var confirmDisconnect by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("PC 연동", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text("음악을 폰에 저장하고 어디서든 들어보세요.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(if (model.address == null) "PC에 연결하기" else "연결된 PC", style = MaterialTheme.typography.titleMedium)
            model.address?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            Text(model.status)
            if (model.busy) { LinearProgressIndicator(progress = { model.progress }, modifier = Modifier.fillMaxWidth()); OutlinedButton(onClick = model::cancel) { Text("작업 취소") } }
            if (model.address == null) {
                Text("PC와 같은 네트워크에서 연결해주세요. 로컬 네트워크 접근 권한이 필요합니다.", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = onScan, enabled = !model.busy) { Icon(Icons.Rounded.QrCodeScanner, null); Text("연결 QR 스캔") }
                OutlinedTextField(model.code, { model.code = it.take(4096) }, modifier = Modifier.fillMaxWidth(), label = { Text("수동 연결 정보") }, maxLines = 3, enabled = !model.busy,
                    supportingText = { Text("PC의 ‘수동 연결 정보 복사’로 복사한 전체 내용을 붙여넣으세요.") })
                Button(onClick = { action("pair") }, enabled = !model.busy && model.code.isNotBlank()) { Text("PC에 연결") }
            } else OutlinedButton(onClick = { confirmDisconnect = true }, enabled = !model.busy) { Text("연결 해제") }
        } }
        if (model.address != null) Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("동기화", style = MaterialTheme.typography.titleMedium)
            Text(if (model.library.syncedAt == 0L) "아직 동기화하지 않았습니다." else "최근 동기화 · ${DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(model.library.syncedAt))}", style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) { Switch(model.wholeLibrary, { model.wholeLibrary = it }, enabled = !model.busy); Spacer(Modifier.width(10.dp)); Text(if (model.wholeLibrary) "전체 음악" else "선택한 플레이리스트") }
            if (!model.wholeLibrary) {
                TextButton(onClick = { action("catalog") }, enabled = !model.busy) { Text("PC 플레이리스트 목록 불러오기") }
                model.catalog.playlists.forEach { p ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(p.id in model.selectedPlaylists, { checked -> model.selectedPlaylists = if (checked) model.selectedPlaylists + p.id else model.selectedPlaylists - p.id }, enabled = !model.busy)
                        Text("${p.name} · ${p.trackIds.size}곡", Modifier.weight(1f))
                    }
                }
            }
            Button(onClick = { action("sync") }, enabled = !model.busy, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Rounded.Sync, null); Spacer(Modifier.width(8.dp)); Text("지금 동기화") }
            Text("새로 추가되거나 변경된 음악을 내려받습니다. 즐겨찾기·플리·셔플·반복의 PC 변경도 반영됩니다.", style = MaterialTheme.typography.bodySmall)
        } }
        Text("폰에 저장된 음악은 PC가 꺼져 있어도 재생할 수 있습니다. 플리와 즐겨찾기는 PC에서 편집해주세요.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (confirmDisconnect) AlertDialog(onDismissRequest = { confirmDisconnect = false }, title = { Text("PC 연결을 해제할까요?") }, text = { Text("다운로드한 음악은 폰에 남습니다. PC에서도 등록 기기를 해제할 수 있습니다.") },
        confirmButton = { TextButton(onClick = { model.forget(); confirmDisconnect = false }) { Text("연결 해제") } }, dismissButton = { TextButton(onClick = { confirmDisconnect = false }) { Text("취소") } })
}

@Composable
private fun TrackRow(track: MusicTrack, ready: Boolean, favorite: Boolean, current: Boolean, play: () -> Unit, next: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf(false) }
    ListItem(headlineContent = { Text(track.title, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium) },
        supportingContent = { Text(if (ready) track.artist.ifBlank { "알 수 없는 아티스트" } else "${track.artist} · 다운로드 대기", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingContent = { Cover(track.artwork, Modifier.size(48.dp)) }, trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (favorite) Icon(Icons.Rounded.Favorite, "PC 즐겨찾기", tint = FavoriteColor, modifier = Modifier.size(14.dp))
                Text(time(track.duration.toLong()), Modifier.padding(start = 6.dp), style = MaterialTheme.typography.labelSmall)
                Box { Action(Icons.Rounded.MoreVert, "음악 메뉴", { menu = true })
                    DropdownMenu(menu, { menu = false }) {
                        DropdownMenuItem(text = { Text("지금 재생") }, enabled = ready, onClick = { menu = false; play() })
                        DropdownMenuItem(text = { Text("다음에 재생") }, enabled = ready, onClick = { menu = false; next() })
                        DropdownMenuItem(text = { Text("곡 정보") }, onClick = { menu = false; info = true })
                    }
                }
            }
        }, modifier = Modifier.clickable(enabled = ready, onClick = play))
    if (info) AlertDialog(onDismissRequest = { info = false }, title = { Text(track.title) }, text = { Text("${track.artist}\n${track.album}\n${time(track.duration.toLong())} · ${"%.1f".format(track.size / 1048576.0)} MB\n${if (ready) "폰에 저장됨" else "다운로드 대기"}") }, confirmButton = { TextButton(onClick = { info = false }) { Text("확인") } })
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun PlaybackProgress(player: PlayerViewModel) {
    var seeking by remember(player.currentId, player.queueIndex) { mutableStateOf<Float?>(null) }
    val interactions = remember { MutableInteractionSource() }
    val dragged by interactions.collectIsDraggedAsState()
    val pressed by interactions.collectIsPressedAsState()
    val active = dragged || pressed
    val thumbSize by animateDpAsState(if (active) 20.dp else 12.dp, label = "재생 위치 손잡이")
    val maximum = player.duration.toFloat().coerceAtLeast(1f)
    val value = if (player.duration > 0) (seeking ?: player.position.toFloat()).coerceIn(0f, maximum) else 0f
    val fraction = value / maximum
    val primary = MaterialTheme.colorScheme.primary
    val inactive = MaterialTheme.colorScheme.outlineVariant
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Column(Modifier.fillMaxWidth()) {
        // Reserve the time label's space so beginning a drag does not move the controls.
        BoxWithConstraints(Modifier.fillMaxWidth().height(32.dp)) {
            if (active && seeking != null) {
                val physicalFraction = if (rtl) 1f - fraction else fraction
                val center = 12.dp + (maxWidth - 24.dp) * physicalFraction
                val left = (center - 34.dp).coerceIn(0.dp, (maxWidth - 68.dp).coerceAtLeast(0.dp))
                Box(Modifier.absoluteOffset(x = left).width(68.dp).height(32.dp)
                    .background(primary, RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                    Text(time(value.toLong() / 1000), color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        Slider(
            value = value, onValueChange = { seeking = it },
            onValueChangeFinished = { seeking?.let { player.seek(it.toLong()) }; seeking = null },
            valueRange = 0f..maximum, enabled = player.duration > 0,
            interactionSource = interactions,
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { contentDescription = "재생 위치" },
            thumb = {
                Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                    if (active) Canvas(Modifier.size(24.dp)) { drawCircle(primary.copy(alpha = .10f), radius = 24.dp.toPx()) }
                    Box(Modifier.size(thumbSize).background(primary, CircleShape))
                }
            },
            track = { state ->
                Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                    val progress = ((state.value - state.valueRange.start) / (state.valueRange.endInclusive - state.valueRange.start)).coerceIn(0f, 1f)
                    val radius = CornerRadius(size.height / 2)
                    drawRoundRect(inactive, cornerRadius = radius)
                    val width = size.width * progress
                    if (width > 0) drawRoundRect(primary, topLeft = Offset(if (rtl) size.width - width else 0f, 0f), size = Size(width, size.height), cornerRadius = radius)
                }
            },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(time(value.toLong() / 1000), style = MaterialTheme.typography.bodySmall, color = if (active) primary else MaterialTheme.colorScheme.onSurfaceVariant)
            Text(time(player.duration / 1000), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun PlaybackControls(player: PlayerViewModel) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        Action(Icons.Rounded.Shuffle, if (player.shuffle) "셔플 켜짐" else "셔플 꺼짐", player::toggleShuffle, player.shuffle)
        Action(Icons.Rounded.SkipPrevious, "이전 곡", player::previous)
        FilledIconButton(onClick = player::toggle, modifier = Modifier.size(64.dp)) { Icon(if (player.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, if (player.playing) "일시정지" else "재생", Modifier.size(36.dp)) }
        Action(Icons.Rounded.SkipNext, "다음 곡", player::next)
        Action(if (player.repeat == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
            when (player.repeat) { Player.REPEAT_MODE_ONE -> "한 곡 반복"; Player.REPEAT_MODE_ALL -> "전체 반복"; else -> "반복 꺼짐" }, player::toggleRepeat, player.repeat != Player.REPEAT_MODE_OFF)
    }
}

@Composable
private fun Cover(artwork: String?, modifier: Modifier) {
    val bitmap = remember(artwork) {
        try { artwork?.substringAfter("base64,", "")?.let {
            val bytes = android.util.Base64.decode(it, android.util.Base64.DEFAULT)
            android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 })?.asImageBitmap()
        } } catch (_: Exception) { null }
    }
    Box(modifier.clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.primaryContainer), contentAlignment = Alignment.Center) {
        if (bitmap != null) Image(bitmap, "앨범 커버", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.Rounded.MusicNote, null, Modifier.fillMaxSize(.45f), tint = MaterialTheme.colorScheme.primary)
    }
}

@Composable
private fun Action(icon: ImageVector, label: String, click: () -> Unit, active: Boolean = false) {
    IconButton(onClick = click) { Icon(icon, label, tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant) }
}
@Composable
private fun PageTitle(title: String, subtitle: String, back: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(20.dp), verticalAlignment = Alignment.CenterVertically) {
        if (back != null) Action(Icons.Rounded.ArrowBack, "뒤로", back)
        Column(Modifier.weight(1f)) { Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold); Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}
@Composable
private fun Empty(title: String, message: String) {
    Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Icons.Rounded.LibraryMusic, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
        Text(title, style = MaterialTheme.typography.titleMedium); Text(message, style = MaterialTheme.typography.bodySmall)
    }
}
private fun time(seconds: Long) = "%d:%02d".format(seconds.coerceAtLeast(0) / 60, seconds.coerceAtLeast(0) % 60)
