/*
 * Copyright (c) 2026 OMEGA Song (أوميجا سونج). All rights reserved.
 * This file is part of Melodia, proprietary software.
 * Copying, modification or distribution without written permission is prohibited.
 * See the LICENSE file in the repository root. Contact: omegasong9@gmail.com
 */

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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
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
    val onlineProgress: Int = 0,
    val onlineTotal: Int = 0,
    val provisional: Boolean = false,
    val onlineQuery: String? = null,
    val onlineResults: List<Pair<SongRef, Double>> = emptyList(),
    val onlineDiag: String = ""
)

/** Plays the seed while the analysis runs, so the screen is never silent. */
object SeedPlayer {
  private var mp: android.media.MediaPlayer? = null

  private fun attrs(): android.media.AudioAttributes =
    android.media.AudioAttributes.Builder()
      .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
      .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
      .build()

  fun play(url: String) {
    stop()
    runCatching {
      val p = android.media.MediaPlayer()
      p.setAudioAttributes(attrs())
      p.setDataSource(url)
      p.setOnPreparedListener { it.start() }
      p.setOnCompletionListener { stop() }
      p.setOnErrorListener { _, _, _ -> stop(); true }
      p.prepareAsync()
      mp = p
    }.onFailure { stop() }
  }

  fun playUri(ctx: android.content.Context, uri: Uri) {
    stop()
    runCatching {
      val p = android.media.MediaPlayer()
      p.setAudioAttributes(attrs())
      p.setDataSource(ctx, uri)
      p.setOnPreparedListener { it.start() }
      p.setOnCompletionListener { stop() }
      p.setOnErrorListener { _, _, _ -> stop(); true }
      p.prepareAsync()
      mp = p
    }.onFailure { stop() }
  }

  fun stop() {
    runCatching { mp?.stop(); mp?.release() }
    mp = null
  }
}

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

    fun runFind() {
        val text = state.linkText.trim()
        if (text.isEmpty()) {
            state = state.copy(onlineStatus = "needtext", onlineBusy = false)
            return
        }
        if (!state.online) state = state.copy(online = true)
        state = state.copy(onlineBusy = true, onlineStatus = "", onlineResults = emptyList(), onlineProgress = 0, onlineTotal = 0)
        scope.launch {
            val kind = Catalog.linkKind(text)
            var engineDiag = ""
            val outcome = runCatching {
                val engine = OnlineEngine(ctx)
                val resolved = if (kind != null) withContext(Dispatchers.IO) { Catalog.resolveLink(text) } else null
                val seed = withContext(Dispatchers.IO) {
                    when {
                        resolved != null -> Catalog.bestMatchFor(resolved)
                        else -> Catalog.searchOnlineStrict(text, 5).firstOrNull()?.let { Catalog.bestMatchFor(it) ?: it }
                    }
                }
                if (seed == null) {
                    Triple(resolved?.title, null, emptyList<Pair<SongRef, Double>>())
                } else {
                    seed.previewUrl?.let { u -> SeedPlayer.play(u) }
                    val res = engine.findSimilar(
                        seed,
                        queryText = if (kind == null) text else (seed.title + " " + seed.artist),
                        onProgress = { done, total ->
                            scope.launch(Dispatchers.Main) {
                                state = state.copy(onlineProgress = done, onlineTotal = total)
                            }
                        },
                        onPartial = { partial, isProvisional ->
                            scope.launch(Dispatchers.Main) {
                                if (partial.isNotEmpty()) {
                                    state = state.copy(
                                        onlineResults = partial,
                                        onlineQuery = state.onlineQuery?.ifBlank { text } ?: text,
                                        provisional = isProvisional
                                    )
                                }
                            }
                        }
                    )
                    engineDiag = engine.lastDiag
                    SeedPlayer.stop()
                    Triple(resolved?.title, res.first, res.second)
                }
            }
            val res = outcome.getOrNull()
            if (outcome.isFailure || res == null) {
                state = state.copy(onlineBusy = false, onlineStatus = "failed", onlineResults = emptyList())
                return@launch
            }
            val linkTitle = res.first
            val q = res.second
            val ranked = res.third
            state = state.copy(
                onlineBusy = false,
                onlineQuery = if (linkTitle != null) linkTitle else text,
                onlineResults = ranked,
                onlineDiag = if (ranked.isEmpty()) engineDiag else "",
                provisional = false,
                onlineStatus = when {
                    linkTitle != null && q == null -> "linkfound"
                    q == null -> "notfound"
                    ranked.isEmpty() -> "empty"
                    else -> ""
                }
            )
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
            if (q != null) {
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
                    onSample = { state = state.copy(linkText = "Get Lucky Daft Punk"); runFind() },
                    onFind = { runFind() },
                    hasPermission = audioPermissionGranted(),
                    onScan = {
                        if (audioPermissionGranted()) scanLibrary(ctx, scope) { state = it }
                        else permLauncher.launch(arrayOf(
                            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE))
                    },
                    onPick = { pickLauncher.launch(arrayOf("audio/*")) },
                    onRecord = { recordSnippet(ctx, scope) { state = it } },
                    onToggleOnline = { state = state.copy(online = true) },
                    onOpenUrl = { url -> runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } },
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
  SeedPlayer.playUri(ctx, uri)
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
fun OnlineResultsList(results: List<Pair<SongRef, Double>>, onOpen: (String) -> Unit, provisional: Boolean = false, modifier: Modifier = Modifier) {
  var playingUrl by remember { mutableStateOf<String?>(null) }
  var player by remember { mutableStateOf<android.media.MediaPlayer?>(null) }

  fun stopPlayback() {
    runCatching { player?.stop(); player?.release() }
    player = null
    playingUrl = null
  }

  fun playPreview(url: String) {
    stopPlayback()
    runCatching {
      val mp = android.media.MediaPlayer()
      mp.setAudioAttributes(
        android.media.AudioAttributes.Builder()
          .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
          .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
          .build()
      )
      mp.setDataSource(url)
      mp.setOnPreparedListener { it.start() }
      mp.setOnCompletionListener { stopPlayback() }
      mp.setOnErrorListener { _, _, _ -> stopPlayback(); true }
      mp.prepareAsync()
      player = mp
      playingUrl = url
    }.onFailure { stopPlayback() }
  }

  DisposableEffect(Unit) { onDispose { stopPlayback() } }

  val perArtist = HashMap<String, Int>()
  val mainRows = ArrayList<Pair<SongRef, Double>>()
  val tailRows = ArrayList<Pair<SongRef, Double>>()
  for (row in results) {
    val key = row.first.artist.trim().lowercase()
    val used = perArtist[key] ?: 0
    if (mainRows.size < 5 && used < 2) {
      mainRows.add(row)
      perArtist[key] = used + 1
    } else {
      tailRows.add(row)
    }
  }

  LazyColumn(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    items(mainRows) { row ->
      OnlineRow(
        song = row.first,
        score = row.second,
        provisional = provisional,
        playing = row.first.previewUrl != null && row.first.previewUrl == playingUrl,
        onPlay = { u -> if (u == playingUrl) stopPlayback() else playPreview(u) },
        onOpen = onOpen
      )
    }
    if (tailRows.isNotEmpty()) {
      item {
        Text(
          t("More from the same artist", "\u0627\u0644\u0645\u0632\u064a\u062f \u0645\u0646 \u0646\u0641\u0633 \u0627\u0644\u0641\u0646\u0627\u0646"),
          color = Muted, fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp, bottom = 2.dp)
        )
      }
      items(tailRows) { row ->
        OnlineRow(
          song = row.first,
          score = row.second,
          provisional = provisional,
          playing = row.first.previewUrl != null && row.first.previewUrl == playingUrl,
          onPlay = { u -> if (u == playingUrl) stopPlayback() else playPreview(u) },
          onOpen = onOpen,
          dim = true,
          showScore = false
        )
      }
    }
  }
}

/** "The Man, The Legend /" is a truncated field, not a title. Drop the trailing separator. */
fun tidyTitle(raw: String): String = raw.replace(Regex("[\\s/,;:-]+$"), "").trim()

@Composable
fun OnlineRow(song: SongRef, score: Double, provisional: Boolean, playing: Boolean, onPlay: (String) -> Unit, onOpen: (String) -> Unit, dim: Boolean = false, showScore: Boolean = true) {
  val preview = song.previewUrl
  Row(Modifier.fillMaxWidth().background(Surface1, RoundedCornerShape(14.dp)).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
    if (preview != null) {
      TextButton(onClick = { onPlay(preview) }) {
        Text(if (playing) "\u23F8" else "\u25B6", color = Violet, fontSize = 18.sp)
      }
    }
    Column(Modifier.weight(1f)) {
      Text(tidyTitle(song.title), color = if (dim) Muted else Cream, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1)
      Text(song.artist + (song.bpm?.let { " - " + it.roundToInt() + " BPM" } ?: ""), color = Muted, fontSize = 12.sp, maxLines = 1)
    }
    if (showScore) {
      Text(if (provisional) "\u2026" else (score * 100).roundToInt().toString() + "%", color = Coral, fontWeight = FontWeight.Bold)
    }
    if (song.link != null) {
      TextButton(onClick = { onOpen(song.link) }) {
        Text(
          if (song.source == "deezer") t("Open on Deezer", "\u0627\u0641\u062a\u062d \u0639\u0644\u0649 \u062f\u064a\u0632\u0631")
          else t("Open link", "\u0627\u0641\u062a\u062d \u0627\u0644\u0644\u064a\u0646\u0643"),
          color = Violet, fontSize = 13.sp
        )
      }
    } else {
      Text(t("Not on Deezer", "\u0645\u0634 \u0645\u062a\u0627\u062d \u0639\u0644\u0649 \u062f\u064a\u0632\u0631"), color = Muted, fontSize = 11.sp)
    }
  }
}

@Composable
fun LibraryScreen(state: UiState, onLinkChange: (String) -> Unit, onFind: () -> Unit, hasPermission: Boolean,
                  onScan: () -> Unit, onPick: () -> Unit, onRecord: () -> Unit, onOpen: (TrackRef) -> Unit,
                  onToggleOnline: () -> Unit, onSample: () -> Unit, onOpenUrl: (String) -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    val hasResults = state.onlineResults.isNotEmpty()
    Column(Modifier.fillMaxSize().padding(16.dp).imePadding()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = state.linkText,
                onValueChange = onLinkChange,
                singleLine = true,
                placeholder = { Text(t("Song name or link", "اسم الأغنية أو اللينك"), color = Muted, fontSize = 16.sp) },
                modifier = Modifier.weight(1f),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); onFind() }),
                colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Cream, unfocusedTextColor = Cream)
            )
            Spacer(Modifier.width(8.dp))
            Button(
                onClick = { keyboard?.hide(); onFind() },
                enabled = !state.onlineBusy,
                colors = ButtonDefaults.buttonColors(containerColor = Coral)
            ) { Text(t("Find", "دوّر"), fontSize = 16.sp) }
        }
        if (state.onlineBusy) {
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { if (state.onlineTotal > 0) state.onlineProgress.toFloat() / state.onlineTotal else 0f },
                modifier = Modifier.fillMaxWidth(), color = Coral
            )
            Text(
                if (state.onlineTotal == 0) t("Searching the catalogue...", "بيدوّر في الكتالوج...")
                else t("Downloading and analysing " + state.onlineProgress + " of " + state.onlineTotal,
                       "بيحمّل وبحلل " + state.onlineProgress + " من " + state.onlineTotal),
                color = Cream, fontSize = 13.sp
            )
        }
        if (state.onlineStatus == "linkfound") {
            Text(t("Found the video: " + state.onlineQuery + " - but the catalogue has no playable version of it.",
                   "لاقيت الفيديو: " + state.onlineQuery + " - بس مفيش نسخة فيها بريفيو في الكتالوج."),
                color = Color(0xFFFF6B6B), fontSize = 13.sp)
        } else if (state.onlineStatus == "needtext") {
            Text(t("Type a song name or paste a link first.", "اكتب اسم أغنية أو الصق لينك الأول."), color = Color(0xFFFF6B6B), fontSize = 13.sp)
        } else if (state.onlineStatus == "failed") {
            Text(t("The search failed. Check your internet and try again.", "البحث فشل. اتأكد من النت وجرّب تاني."), color = Color(0xFFFF6B6B), fontSize = 13.sp)
        } else if (state.onlineStatus == "notfound") {
            Text(t("Could not find that song online. Try another name.", "مش لاقي الأغنية دي أونلاين. جرّب اسم تاني."), color = Color(0xFFFF6B6B), fontSize = 13.sp)
        } else if (state.onlineStatus == "empty") {
            Text(t("Found it, but no candidate could be analysed. Try another song.",
                   "لقيتها بس مفيش مرشح اتحلل. جرّب أغنية تانية.") + (if (state.onlineDiag.isBlank()) "" else " (" + state.onlineDiag + ")"),
                color = Color(0xFFFF6B6B), fontSize = 13.sp)
        } else if (state.onlineStatus.isNotBlank() && !state.onlineBusy) {
            Text(t("Now: ", "دلوقتي: ") + state.onlineStatus, color = Muted, fontSize = 13.sp)
        }
        if (hasResults) {
            Spacer(Modifier.height(8.dp))
            Text(state.onlineQuery ?: "", color = Cream, fontWeight = FontWeight.Bold, fontSize = 15.sp, maxLines = 1)
            Text(
                if (state.provisional) t("Ranked from catalogue tempo data - refining with audio now",
                                          "مرتبة من بيانات الإيقاع في الكتالوج - بحسّنها بالتحليل دلوقتي")
                else t("Closest matches first", "الأقرب الأول"),
                color = if (state.provisional) Coral else Muted, fontSize = 12.sp
            )
            Spacer(Modifier.height(6.dp))
            OnlineResultsList(results = state.onlineResults, onOpen = onOpenUrl, provisional = state.provisional, modifier = Modifier.weight(1f))
        } else {
            Spacer(Modifier.height(10.dp))
            Text(t("Find music that feels like this", "لاقي أغاني شبه اللي معاك"),
                color = Cream, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(4.dp))
            Text(t("Type a name or paste a link above, or pick a song from your phone. Everything is analysed on your phone.",
                   "اكتب اسم أو الصق لينك فوق، أو اختار أغنية من تليفونك. كل التحليل على تليفونك."),
                color = Muted, fontSize = 13.sp)
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = onScan,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = Violet)
            ) {
                Text(t(if (hasPermission) "Scan my music" else "Allow music access", if (hasPermission) "افحص مكتبتي" else "اسمح بالموسيقى"), maxLines = 1)
            }
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onPick, modifier = Modifier.weight(1f)) {
                    Text(t("Open file", "افتح ملف"), color = Coral, maxLines = 1)
                }
                OutlinedButton(onClick = onRecord, modifier = Modifier.weight(1f)) {
                    Text(t("Record", "سجّل"), color = Coral, maxLines = 1)
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(t("Typed: " + state.linkText.length + " characters", "اتكتب: " + state.linkText.length + " حرف"), color = Muted, fontSize = 11.sp)
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onSample) { Text(t("Try an example", "جرّب مثال"), color = Violet, fontSize = 13.sp) }
            }
            Spacer(Modifier.height(8.dp))
            if (state.scanning) {
                LinearProgressIndicator(
                    progress = { if (state.scanTotal > 0) state.scanDone.toFloat() / state.scanTotal else 0f },
                    modifier = Modifier.fillMaxWidth(), color = Violet
                )
                Text(t("Analysing " + state.scanDone + " of " + state.scanTotal, "بتحليل " + state.scanDone + " من " + state.scanTotal), color = Muted, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
            }
            if (state.error != null) {
                Text(t("Could not read that audio. Try another file.", "مش قادر أقرأ الصوت ده. جرّب ملف تاني."), color = Color(0xFFFF6B6B), fontSize = 13.sp)
                Spacer(Modifier.height(8.dp))
            }
            val analysed = state.features.values.filter { !it.unanalyzable }
            if (analysed.isEmpty() && !state.scanning) {
                Text(t("Nothing analysed from your phone yet - the search above works without any of it.",
                       "مفيش حاجة اتحللت من تليفونك لسه - البحث اللي فوق شغال من غيرها."),
                    color = Muted, fontSize = 13.sp)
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
                                Text(f.bpm.roundToInt().toString() + " BPM - " + keyName(f) + " - " + moodName(f), color = Muted, fontSize = 12.sp)
                            }
                            Text(t("Matches", "شبهها"), color = Coral, fontSize = 13.sp)
                        }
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
