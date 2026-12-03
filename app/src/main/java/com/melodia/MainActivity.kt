package com.melodia

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.melodia.audio.Decoder
import com.melodia.audio.FeatureCache
import com.melodia.audio.Library
import com.melodia.audio.TrackRef
import com.melodia.net.Catalog
import com.melodia.net.OnlineEngine
import com.melodia.net.SongRef
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.ui.text.input.ImeAction
import com.melodia.dsp.Analyzer
import com.melodia.dsp.Match
import com.melodia.dsp.MatchMode
import com.melodia.dsp.Matcher
import com.melodia.dsp.Norm
import com.melodia.dsp.TrackFeatures
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

val Ink = Color(0xFF14101F)
val Surface1 = Color(0xFF1E1A2E)
val Violet = Color(0xFF7C5CFF)
val Coral = Color(0xFFFF7A59)
val Cream = Color(0xFFF6F2FF)
val Muted = Color(0xFFA79FC4)

class Lang { var arabic by mutableStateOf(true) }

@Composable
fun t(en: String, ar: String): String = if (rememberLang().arabic) ar else en

val LocalLang = compositionLocalOf { Lang() }

@Composable
fun rememberLang(): Lang = LocalLang.current

class MainActivity : ComponentActivity() {
    private var pendingUri: Uri? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingUri = intent?.let { i ->
            if (i.action == Intent.ACTION_SEND) i.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
            else if (i.action == Intent.ACTION_VIEW) i.data
            else null
        }
        setContent {
            val lang = remember { Lang() }
            val arabic = lang.arabic
            CompositionLocalProvider(LocalLang provides lang, LocalLayoutDirection provides if (arabic) LayoutDirection.Rtl else LayoutDirection.Ltr) {
                MelodiaApp(initialUri = pendingUri)
            }
        }
    }
}

data class UiState(
    val tracks: List<TrackRef> = emptyList(),
    val features: Map<String, TrackFeatures> = emptyMap(),
    val scanning: Boolean = false,
    val scanDone: Int = 0,
    val scanTotal: Int = 0,
    val analyzing: String? = null,
    val query: TrackFeatures? = null,
    val matches: List<Match> = emptyList(),
    val mode: MatchMode = MatchMode.VIBE,
    val tolerance: Double = 1.0,
    val error: String? = null,
    val permissionAsked: Boolean = false,
    val online: Boolean = true,
    val linkText: String = "",
    val onlineBusy: Boolean = false,
    val onlineStatus: String = "",
    val onlineQuery: String? = null,
    val onlineResults: List<Pair<SongRef, Double>> = emptyList()
)

@Composable
fun MelodiaApp(initialUri: Uri?) {
    val ctx = LocalContext.current
    val lang = rememberLang()
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf(UiState()) }

    fun audioPermissionGranted(): Boolean {
        val p = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
        return ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED
    }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        state = state.copy(permissionAsked = true)
        if (res.values.any { it }) scanLibrary(ctx, scope) { state = it }
    }
    val pickLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) analyzeOne(ctx, scope, uri, null) { state = it }
    }

    LaunchedEffect(Unit) {
        state = state.copy(features = FeatureCache.load(ctx))
        if (initialUri != null) {
            analyzeOne(ctx, scope, initialUri, null) { state = it }
        } else if (audioPermissionGranted()) {
            scanLibrary(ctx, scope) { state = it }
        }
    }

    fun recompute(q: TrackFeatures?, lib: Map<String, TrackFeatures>, mode: MatchMode, tol: Double): List<Match> {
        if (q == null) return emptyList()
        val pool = lib.values.filter { !it.unanalyzable }
        if (pool.size < 2) return emptyList()
        val norm = Norm.of(pool)
        return Matcher.rank(q, pool, norm, mode, tol)
    }

    val q = state.query
    if (q != null) {
        BackHandler { state = state.copy(query = null, matches = emptyList()) }
    }

    Surface(color = Ink, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            TopBar(
                title = if (q == null) t("Melodia", "ميلوديا") else t("Closest matches", "أقرب أغاني"),
                arabic = lang.arabic,
                online = state.online,
                onToggleOnline = { state = state.copy(online = !state.online) },
                onToggleLang = { lang.arabic = !lang.arabic },
                onBack = if (q != null) ({ state = state.copy(query = null, matches = emptyList()) }) else if (state.onlineResults.isNotEmpty()) ({ state = state.copy(onlineResults = emptyList(), onlineQuery = null) }) else null
            )
            if (state.onlineResults.isNotEmpty()) {
                OnlineResultsScreen(
                    queryTitle = state.onlineQuery ?: "",
                    results = state.onlineResults,
                    onOpen = { url -> runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } }
                )
            } else if (q != null) {
                ResultsScreen(
                    query = q,
                    matches = state.matches,
                    mode = state.mode,
                    tolerance = state.tolerance,
                    onMode = { m -> state = state.copy(mode = m, matches = recompute(q, state.features, m, state.tolerance)) },
                    onTolerance = { v -> state = state.copy(tolerance = v, matches = recompute(q, state.features, state.mode, v)) }
                )
            } else {
                LibraryScreen(
                    state = state,
                    onLinkChange = { state = state.copy(linkText = it) },
                    onFind = {
                        val text = state.linkText.trim()
                        if (text.isNotEmpty()) {
                            state = state.copy(onlineBusy = true, onlineStatus = "")
                            scope.launch {
                                val engine = OnlineEngine(ctx)
                                val song = withContext(Dispatchers.IO) {
                                    Catalog.linkKind(text)?.let { Catalog.resolveLink(text) } ?: Catalog.searchOnline(text, 1).firstOrNull()
                                }
                                if (song == null) {
                                    state = state.copy(onlineBusy = false, onlineStatus = "notfound")
                                    return@launch
                                }
                                state = state.copy(onlineStatus = song.artist + " - " + song.title)
                                val res = withContext(Dispatchers.IO) { runCatching { engine.findSimilar(song) }.getOrDefault(null to emptyList<Pair<SongRef, Double>>()) }
                                state = state.copy(
                                    onlineBusy = false,
                                    onlineQuery = song.artist + " - " + song.title,
                                    onlineResults = res.second,
                                    onlineStatus = if (res.second.isEmpty()) "empty" else ""
                                )
                            }
                        }
                    },
                    hasPermission = audioPermissionGranted(),
                    onScan = {
                        if (audioPermissionGranted()) scanLibrary(ctx, scope) { state = it }
                        else permLauncher.launch(arrayOf(
                            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE))
                    },
                    onPick = { pickLauncher.launch(arrayOf("audio/*")) },
                    onRecord = { recordSnippet(ctx, scope) { state = it } },
                    onOpen = { tr ->
                        val key = tr.uri.toString()
                        val cached = state.features[key]
                        if (cached != null) {
                            state = state.copy(query = cached, matches = recompute(cached, state.features, state.mode, state.tolerance))
                        } else {
                            analyzeOne(ctx, scope, tr.uri, tr.title) { st ->
                                state = st
                                val nq = st.query
                                if (nq != null) state = state.copy(matches = recompute(nq, state.features, state.mode, state.tolerance))
                            }
                        }
                    }
                )
            }
        }
    }
}

fun scanLibrary(ctx: android.content.Context, scope: kotlinx.coroutines.CoroutineScope, update: (UiState) -> Unit) {
    var current = UiState()
    update(current.copy(scanning = true, error = null))
    scope.launch {
        val list = withContext(Dispatchers.IO) { runCatching { Library.scan(ctx) }.getOrDefault(emptyList()) }
        val cached = withContext(Dispatchers.IO) { FeatureCache.load(ctx) }
        current = current.copy(tracks = list, features = cached, scanning = false, scanDone = 0, scanTotal = list.size)
        update(current)
        val missing = list.filter { cached[it.uri.toString()] == null }
        val acc = HashMap(cached)
        for ((i, tr) in missing.withIndex()) {
            val feats = withContext(Dispatchers.IO) {
                runCatching {
                    // a 45 s window is enough to index a library track; the query track gets the full 3 minutes
                    val audio = Decoder.decode(ctx, tr.uri, maxSeconds = 45)
                    Analyzer.analyze(audio, tr.uri.toString(), tr.title, maxSeconds = 45.0)
                }.getOrNull()
            }
            if (feats != null) acc[tr.uri.toString()] = feats
            current = current.copy(features = HashMap(acc), scanning = true, scanDone = i + 1)
            update(current)
        }
        withContext(Dispatchers.IO) { FeatureCache.save(ctx, acc) }
        current = current.copy(scanning = false, features = acc)
        update(current)
    }
}

fun analyzeOne(ctx: android.content.Context, scope: kotlinx.coroutines.CoroutineScope, uri: Uri, title: String?, update: (UiState) -> Unit) {
    scope.launch {
        update(UiState(analyzing = title ?: uri.lastPathSegment ?: "audio", features = FeatureCache.load(ctx)))
        val feats = withContext(Dispatchers.IO) {
            runCatching {
                val audio = Decoder.decode(ctx, uri)
                Analyzer.analyze(audio, uri.toString(), title ?: uri.lastPathSegment ?: "audio")
            }.getOrNull()
        }
        if (feats == null) {
            update(UiState(error = "decode"))
            return@launch
        }
        val lib = HashMap(FeatureCache.load(ctx))
        lib[feats.id] = feats
        withContext(Dispatchers.IO) { FeatureCache.save(ctx, lib) }
        val pool = lib.values.filter { !it.unanalyzable }
        val norm = Norm.of(pool)
        val matches = Matcher.rank(feats, pool, norm, MatchMode.VIBE, 1.0)
        update(UiState(features = lib, query = feats, matches = matches))
    }
}

fun recordSnippet(ctx: android.content.Context, scope: kotlinx.coroutines.CoroutineScope, update: (UiState) -> Unit) {
    scope.launch {
        val out = File(ctx.cacheDir, "snippet.m4a")
        @Suppress("DEPRECATION")
        val rec = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(ctx) else MediaRecorder()
        runCatching {
            rec.setAudioSource(MediaRecorder.AudioSource.MIC)
            rec.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            rec.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            rec.setOutputFile(out.absolutePath)
            rec.prepare()
            rec.start()
        }.onFailure { update(UiState(error = "record")); return@launch }
        update(UiState(analyzing = "recording"))
        kotlinx.coroutines.delay(12000)
        runCatching { rec.stop() }
        rec.release()
        analyzeOne(ctx, scope, Uri.fromFile(out), "snippet", update)
    }
}

@Composable
fun TopBar(title: String, arabic: Boolean, online: Boolean, onToggleOnline: () -> Unit, onToggleLang: () -> Unit, onBack: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().background(Surface1).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) TextButton(onClick = onBack) { Text(t("Back", "رجوع"), color = Coral) }
        Text(title, color = Cream, fontWeight = FontWeight.Bold, fontSize = 19.sp, modifier = Modifier.weight(1f))
        Text(t(if (online) "Online" else "Offline", if (online) "أونلاين" else "أوفلاين"), color = Muted, fontSize = 12.sp)
        Switch(checked = online, onCheckedChange = { onToggleOnline() }, colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = Violet))
        TextButton(onClick = onToggleLang) { Text(if (arabic) "EN" else "AR", color = Violet, fontWeight = FontWeight.Bold) }
    }
}

@Composable
fun OnlineResultsScreen(queryTitle: String, results: List<Pair<SongRef, Double>>, onOpen: (String) -> Unit) {
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Column(Modifier.fillMaxWidth().background(Surface1, RoundedCornerShape(16.dp)).padding(14.dp)) {
            Text(queryTitle, color = Cream, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Text(t("Similar songs, ranked by what they sound like", "أغاني شبهها، مرتبة حسب شكلها الموسيقي"), color = Muted, fontSize = 12.sp)
        }
        Spacer(Modifier.height(12.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(results) { row ->
                val song = row.first
                val score = row.second
                Row(Modifier.fillMaxWidth().background(Surface1, RoundedCornerShape(14.dp)).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(song.title, color = Cream, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Text(song.artist + (song.bpm?.let { " - ${it.roundToInt()} BPM" } ?: ""), color = Muted, fontSize = 12.sp)
                    }
                    Text("${(score * 100).roundToInt()}%", color = Coral, fontWeight = FontWeight.Bold)
                    if (song.link != null) {
                        TextButton(onClick = { onOpen(song.link) }) { Text(t("Open", "افتح"), color = Violet, fontSize = 13.sp) }
                    }
                }
            }
        }
    }
}

@Composable
fun LibraryScreen(state: UiState, onLinkChange: (String) -> Unit, onFind: () -> Unit, hasPermission: Boolean, onScan: () -> Unit, onPick: () -> Unit, onRecord: () -> Unit, onOpen: (TrackRef) -> Unit) {
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text(t("Find music that feels like this", "لاقي أغاني شبه اللي معاك"),
            color = Cream, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text(t("Pick a song, share one to Melodia, or record a few seconds. Everything is analysed on your phone - nothing is uploaded, and it works offline.",
               "اختار أغنية، أو ابعت واحدة للتطبيق، أو سجّل كام ثانية. كل التحليل على تليفونك - مفيش أي حاجة بتترفع، والتطبيق شغال أوفلاين."),
            color = Muted, fontSize = 13.sp)
        Spacer(Modifier.height(12.dp))
        if (state.online) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = state.linkText,
                    onValueChange = onLinkChange,
                    singleLine = true,
                    placeholder = { Text(t("Paste a song link or type a name", "الصق لينك أغنية أو اكتب اسمها"), color = Muted, fontSize = 13.sp) },
                    modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Cream, unfocusedTextColor = Cream)
                )
                Spacer(Modifier.width(8.dp))
                Button(onClick = onFind, enabled = !state.onlineBusy, colors = ButtonDefaults.buttonColors(containerColor = Coral)) {
                    Text(t("Find", "دوّر"))
                }
            }
            if (state.onlineBusy) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = Coral)
                Text(t("Analysing the song and its neighbours...", "بحلل الأغنية والأغاني القريبة منها..."), color = Muted, fontSize = 12.sp)
            }
            if (state.onlineStatus == "notfound") {
                Text(t("Could not find that song online.", "مش لاقي الأغنية دي أونلاين."), color = Color(0xFFFF6B6B), fontSize = 13.sp)
            } else if (state.onlineStatus == "empty") {
                Text(t("Found the song but no similar previews. Try another.", "لقيت الأغنية بس مفيش معاينات شبهها. جرّب غيرها."), color = Muted, fontSize = 13.sp)
            } else if (state.onlineStatus.isNotBlank()) {
                Text(t("Now: ", "دلوقتي: ") + state.onlineStatus, color = Cream, fontSize = 13.sp)
            }
            Spacer(Modifier.height(10.dp))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onScan, colors = ButtonDefaults.buttonColors(containerColor = Violet)) {
                Text(t(if (hasPermission) "Scan my music" else "Allow music access", if (hasPermission) "افحص مكتبتي" else "اسمح بالوصول للموسيقى"))
            }
            OutlinedButton(onClick = onPick) { Text(t("Open file", "افتح ملف"), color = Coral) }
            OutlinedButton(onClick = onRecord) { Text(t("Record", "سجّل"), color = Coral) }
        }
        Spacer(Modifier.height(14.dp))
        if (state.scanning) {
            LinearProgressIndicator(
                progress = { if (state.scanTotal > 0) state.scanDone.toFloat() / state.scanTotal else 0f },
                modifier = Modifier.fillMaxWidth(), color = Violet
            )
            Text(t("Analysing ${state.scanDone} of ${state.scanTotal}", "بتحليل ${state.scanDone} من ${state.scanTotal}"), color = Muted, fontSize = 12.sp)
            Spacer(Modifier.height(8.dp))
        }
        if (state.error != null) {
            Text(t("Could not read that audio. Try another file.", "مش قادر أقرأ الصوت ده. جرّب ملف تاني."), color = Color(0xFFFF6B6B), fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
        }
        val analysed = state.features.values.filter { !it.unanalyzable }
        if (analysed.isEmpty() && !state.scanning) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Filled.PlayArrow, null, tint = Violet, modifier = Modifier.size(48.dp))
                    Spacer(Modifier.height(8.dp))
                    Text(t("No music analysed yet", "مفيش موسيقى اتحللت لسه"), color = Cream, fontWeight = FontWeight.Bold)
                    Text(t("Tap Scan my music, or open a file.", "دوس افحص مكتبتي أو افتح ملف."), color = Muted, fontSize = 13.sp)
                }
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(analysed.sortedBy { it.title.lowercase() }) { f ->
                    Row(
                        Modifier.fillMaxWidth().background(Surface1, RoundedCornerShape(14.dp))
                            .clickable { onOpen(TrackRef(Uri.parse(f.id), f.title, "", 0)) }
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(f.title, color = Cream, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                            Text("${f.bpm.roundToInt()} BPM - ${keyName(f)} - ${moodName(f)}", color = Muted, fontSize = 12.sp)
                        }
                        Text(t("Matches", "شبهها"), color = Coral, fontSize = 13.sp)
                    }
                }
            }
        }
    }
}

fun keyName(f: TrackFeatures): String {
    val names = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
    return names[f.keyPc.coerceIn(0, 11)] + (if (f.isMajor) " major" else " minor")
}

fun moodName(f: TrackFeatures): String {
    val calm = f.arousal < 0.45
    val happy = f.valence >= 0.5
    return when {
        calm && happy -> "calm / warm"
        calm -> "calm / sad"
        happy -> "energetic / happy"
        else -> "tense / dark"
    }
}

@Composable
fun ResultsScreen(query: TrackFeatures, matches: List<Match>, mode: MatchMode, tolerance: Double, onMode: (MatchMode) -> Unit, onTolerance: (Double) -> Unit) {
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Column(Modifier.fillMaxWidth().background(Surface1, RoundedCornerShape(16.dp)).padding(14.dp)) {
            Text(query.title, color = Cream, fontWeight = FontWeight.Bold, fontSize = 17.sp)
            Text("${query.bpm.roundToInt()} BPM - ${keyName(query)} - ${moodName(query)}", color = Muted, fontSize = 13.sp)
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ModeChip(t("Same vibe", "نفس الجو"), mode == MatchMode.VIBE) { onMode(MatchMode.VIBE) }
            ModeChip(t("Same tempo", "نفس الإيقاع"), mode == MatchMode.TEMPO) { onMode(MatchMode.TEMPO) }
            ModeChip(t("Same key", "نفس المقام"), mode == MatchMode.KEY) { onMode(MatchMode.KEY) }
        }
        Spacer(Modifier.height(6.dp))
        Text(t("Tempo tolerance: ${(tolerance * 100).roundToInt()}%", "سماحية الإيقاع: ${(tolerance * 100).roundToInt()}%"), color = Muted, fontSize = 12.sp)
        Slider(value = tolerance.toFloat(), onValueChange = { onTolerance(it.toDouble()) }, valueRange = 0.02f..1f, colors = SliderDefaults.colors(thumbColor = Coral, activeTrackColor = Violet))
        if (matches.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(t("Add more music and scan again to compare.", "ضيف موسيقى أكتر وافحص تاني عشان تقارن."), color = Muted)
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(matches) { m ->
                    Column(Modifier.fillMaxWidth().background(Surface1, RoundedCornerShape(14.dp)).padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(m.track.title, color = Cream, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), fontSize = 15.sp)
                            Text("${(m.score * 100).roundToInt()}%", color = Coral, fontWeight = FontWeight.Bold)
                        }
                        Text("${m.track.bpm.roundToInt()} BPM - ${keyName(m.track)}", color = Muted, fontSize = 12.sp)
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (w in m.why) {
                                Box(Modifier.background(Violet.copy(alpha = 0.18f), RoundedCornerShape(8.dp)).padding(horizontal = 8.dp, vertical = 3.dp)) {
                                    Text(t(w, when (w) { "tempo" -> "الإيقاع"; "timbre" -> "الصوت"; "harmony" -> "المقام"; "energy" -> "الطاقة"; else -> "الملمس" }), color = Violet, fontSize = 11.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ModeChip(label: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.background(if (selected) Violet else Surface1, RoundedCornerShape(20.dp))
            .clickable { onClick() }.padding(horizontal = 14.dp, vertical = 8.dp)
    ) { Text(label, color = if (selected) Color.White else Muted, fontSize = 13.sp) }
}
