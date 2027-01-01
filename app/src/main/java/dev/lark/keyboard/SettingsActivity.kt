package dev.lark.keyboard

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SegmentedButton
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.Image
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.FilterChip
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** LarkBoard's website: help, privacy policy and terms (Play requires the policy in the app). */
private const val SITE = "https://halcyon.tel/larkboard/"
private const val SOURCE_URL = "https://github.com/slackin/LarkBoard"
private const val CONSOLE_URL = "https://console.anthropic.com/settings/keys"

/** The settings' pages, and where Back goes from each. */
private enum class Page(val title: String, val parent: Page? = null) {
    HOME("LarkBoard"),
    DICTATION("Dictation", HOME), ENGINE("AI engine", DICTATION), ADVANCED("Advanced engines", ENGINE), STYLES("Fun styles", DICTATION),
    TYPING("Typing", HOME), WORDS("My words", HOME), APPEARANCE("Appearance and language", HOME), ABOUT("Help and about", HOME),
}

/** Setup and settings, in Material 3 with the phone's own colors. */
class SettingsActivity : ComponentActivity() {

    private lateinit var prefs: Prefs
    private lateinit var nano: NanoRefiner
    private lateinit var gemma: GemmaModel
    private lateinit var dictionary: Dictionary
    private val micPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
    ) { refresh() }

    // Screen state, refreshed whenever the user comes back to this screen.
    private var micGranted by mutableStateOf(false)
    private var imeEnabled by mutableStateOf(false)
    private var imeSelected by mutableStateOf(false)
    private var engine by mutableStateOf(Engine.NANO)
    private var refineEnabled by mutableStateOf(true)
    private var nanoStatus by mutableStateOf<Int?>(null)
    private var nanoProgress by mutableStateOf<String?>(null)
    private var gemmaReady by mutableStateOf(false)
    private var gemmaProgress by mutableStateOf<Pair<Long, Long>?>(null)
    private var words by mutableStateOf<List<Dictionary.Entry>>(emptyList())
    private var theme by mutableStateOf(ThemeMode.SYSTEM)
    /** The fun styles the keyboard offers, picked on their own page. */
    private var funStyles by mutableStateOf<Set<Style>>(emptySet())
    private var funOn by mutableStateOf(true)
    /** The Send feedback dialog. */
    private var feedbackOpen by mutableStateOf(false)
    /** First run: the engine chooser is open until the user picks one. */
    private var choosingEngine by mutableStateOf(false)

    /** Nano is known not to run on this phone (null status means it's still being checked). */
    private val nanoUnavailable: Boolean
        get() = nanoStatus.let {
            it != null && it != FeatureStatus.AVAILABLE && it != FeatureStatus.DOWNLOADABLE &&
                it != FeatureStatus.DOWNLOADING
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        prefs = Prefs(this)
        Lang.choose(this, prefs)
        nano = NanoRefiner()
        gemma = GemmaModel(this)
        dictionary = Dictionary(this)
        engine = prefs.engine
        refineEnabled = prefs.refineEnabled
        funStyles = prefs.funStyles
        funOn = prefs.funOn
        theme = prefs.theme
        choosingEngine = !prefs.engineChosen
        setContent {
            val dark = theme.isDark(isSystemInDarkTheme())
            // Status and navigation bar icons follow the chosen theme, not just the phone's.
            LaunchedEffect(dark) {
                val bars = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark }
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            }
            LarkTheme(dark) { SettingsScreen() }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    // Words can be added from the keyboard while this screen is open.
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) refresh()
    }

    override fun onDestroy() {
        nano.close()
        super.onDestroy()
    }

    private fun refresh() {
        micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val imm = getSystemService(InputMethodManager::class.java)
        imeEnabled = imm.enabledInputMethodList.any { it.packageName == packageName }
        imeSelected = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.startsWith("$packageName/") == true
        gemmaProgress = gemma.progress()
        gemmaReady = gemma.isReady
        words = dictionary.entries()
        lifecycleScope.launch {
            nanoStatus = nano.status()
            // Nano was chosen, but this phone can't run it (e.g. settings restored onto another phone).
            if (nanoUnavailable && engine == Engine.NANO) pick(Engine.GEMMA)
        }
    }

    private fun downloadNano() {
        lifecycleScope.launch {
            try {
                var total = 0L
                nano.download().collect { s ->
                    when (s) {
                        is DownloadStatus.DownloadStarted -> { total = s.bytesToDownload; nanoProgress = tr("Starting download…") }
                        is DownloadStatus.DownloadProgress -> nanoProgress =
                            if (total > 0) tr("Downloading… {0}%", s.totalBytesDownloaded * 100 / total)
                            else tr("Downloading… {0} MB", s.totalBytesDownloaded / 1_000_000)
                        is DownloadStatus.DownloadCompleted -> { nanoProgress = null; nanoStatus = FeatureStatus.AVAILABLE }
                        is DownloadStatus.DownloadFailed -> nanoProgress = tr("Download failed: {0}", s.e.message)
                        else -> Unit
                    }
                }
            } catch (e: Exception) {
                nanoProgress = tr("Download failed: {0}", e.message)
            }
        }
    }

    private fun pick(option: Engine) {
        engine = option
        prefs.engine = option
    }

    // ---- UI -------------------------------------------------------------------------

    /** A short home page of rows, each showing what's set and opening its own page. */
    @Composable
    private fun SettingsScreen() {
        var page by rememberSaveable { mutableStateOf(Page.HOME) }
        val states = rememberSaveableStateHolder() // where each page was scrolled to
        // While a Gemma download runs, poll its progress.
        LaunchedEffect(gemmaProgress != null) {
            while (gemmaProgress != null) {
                delay(1000)
                gemmaProgress = gemma.progress()
                gemmaReady = gemma.isReady
            }
        }
        if (feedbackOpen) FeedbackDialog { feedbackOpen = false }
        if (choosingEngine) {
            EngineChooser { choice ->
                pick(choice)
                choosingEngine = false
                when (choice) {
                    Engine.GEMMA -> if (!gemmaReady && gemmaProgress == null) {
                        gemma.startDownload(); gemmaProgress = gemma.progress()
                    }
                    Engine.NANO -> if (nanoStatus == FeatureStatus.DOWNLOADABLE) downloadNano()
                    else -> Unit
                }
            }
        }
        BackHandler(enabled = page != Page.HOME) { page = page.parent ?: Page.HOME }
        states.SaveableStateProvider(page.name) {
            PageFrame(page, back = { page = page.parent ?: Page.HOME }) {
                when (page) {
                    Page.HOME -> {
                        if (!(micGranted && imeEnabled && imeSelected)) item { SetupCard() }
                        item { TryItCard() }
                        item {
                            Group(
                                { LinkRow(R.drawable.ic_mic, tr("Dictation"), dictationSummary(), alert = needsUser()) { page = Page.DICTATION } },
                                { LinkRow(R.drawable.ic_keyboard, tr("Typing"), typingSummary()) { page = Page.TYPING } },
                                { LinkRow(R.drawable.ic_book, tr("My words"), wordsSummary()) { page = Page.WORDS } },
                                { LinkRow(R.drawable.ic_palette, tr("Appearance and language"), "${theme.label} · ${prefs.language.label}") { page = Page.APPEARANCE } },
                                { LinkRow(R.drawable.ic_send, tr("Send feedback"), tr("Report a bug or suggest an idea")) { feedbackOpen = true } },
                                { LinkRow(R.drawable.ic_help, tr("Help and about"), tr("Help, privacy, version")) { page = Page.ABOUT } },
                            )
                        }
                    }
                    Page.DICTATION -> {
                        item { CleanupCard() }
                        if (refineEnabled) item {
                            Group({ LinkRow(R.drawable.ic_phone_ai, tr("AI engine"), engineProblem() ?: engine.plain, alert = needsUser()) { page = Page.ENGINE } })
                        }
                        if (refineEnabled) item {
                            Group(*listOfNotNull<@Composable () -> Unit>(
                                { TranslateRow() },
                                { SwitchRow(tr("Fun styles"), tr("Voices like a pirate's, under ⋯ on the keyboard."), funOn) { funOn = it; prefs.funOn = it } },
                                if (funOn) { { LinkRow(R.drawable.ic_emoji, tr("Choose fun styles"), stylesSummary()) { page = Page.STYLES } } } else null,
                            ).toTypedArray())
                        }
                        item { Group({ QuietBackgroundRow() }) }
                    }
                    Page.ENGINE -> {
                        item { Intro(tr("The AI that cleans up what you say.")) }
                        item { CloudCard() }
                        item { GemmaCard() }
                        item { NanoCard() }
                        item {
                            Group({
                                LinkRow(R.drawable.ic_server, tr("Advanced engines"),
                                    if (engine.isAdvanced) tr("Using {0}", engine.plain) else tr("Claude, or your own server")) { page = Page.ADVANCED }
                            })
                        }
                        if (engine.isRemote) item { Group({ FallbackRow() }) }
                    }
                    Page.ADVANCED -> {
                        item { ClaudeCard() }
                        item { OllamaCard() }
                        item { OpenAiCard() }
                    }
                    Page.STYLES -> item { FunStyles() }
                    Page.TYPING -> item { TypingSwitches() }
                    Page.WORDS -> item { DictionaryCard() }
                    Page.APPEARANCE -> {
                        item { AppearanceCard() }
                        item { LanguageCard() }
                        item {
                            Group({
                                SwitchRow(tr("Split keys on wide screens"), tr("For your thumbs, on an unfolded phone, a tablet or a phone held sideways."), prefs.splitWide) { prefs.splitWide = it }
                            })
                        }
                    }
                    Page.ABOUT -> item { AboutCard() }
                }
            }
        }
    }

    /** One page: its title, the way back, and its cards. */
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun PageFrame(page: Page, back: () -> Unit, content: LazyListScope.() -> Unit) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(tr(page.title)) },
                    navigationIcon = {
                        if (page.parent != null) IconButton(onClick = back) { Icon(painterResource(R.drawable.ic_back), tr("Back")) }
                        else Image(painterResource(R.drawable.ic_logo), null, Modifier.padding(horizontal = 12.dp).size(36.dp))
                    },
                    actions = {
                        if (page == Page.STYLES) {
                            val all = funStyles.size == Style.dialects.size
                            TextButton(onClick = { saveStyles(if (all) emptySet() else Style.dialects.toSet()) }) { Text(if (all) tr("None") else tr("All")) }
                        }
                    },
                )
            },
        ) { padding ->
            LazyColumn(
                state = rememberLazyListState(),
                contentPadding = PaddingValues(
                    start = 16.dp, end = 16.dp, top = padding.calculateTopPadding() + 4.dp, bottom = padding.calculateBottomPadding() + 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                content = content,
            )
        }
    }

    // What the rows say is set.

    /** What the chosen engine still needs before it can work, if anything. */
    private fun engineProblem(): String? = when {
        !refineEnabled -> null
        engine == Engine.GEMMA -> gemmaProgress?.let { tr("Gemma is downloading, {0}%", it.first * 100 / it.second.coerceAtLeast(1)) } ?: if (gemmaReady) null else tr("Gemma needs its download")
        engine == Engine.NANO -> nanoProgress ?: if (nanoStatus == FeatureStatus.DOWNLOADABLE) tr("Gemini Nano needs its download") else null
        engine == Engine.CLAUDE && prefs.apiKey.isBlank() -> tr("Claude needs your API key")
        engine == Engine.OLLAMA && prefs.ollamaModel.isBlank() || engine == Engine.OPENAI && prefs.openaiModel.isBlank() -> tr("Your server isn't set up yet")
        else -> null
    }

    /** Something for the user to do, not just a download to wait for. */
    private fun needsUser() = engineProblem() != null && !(engine == Engine.GEMMA && gemmaProgress != null) && !(engine == Engine.NANO && nanoProgress != null)

    private fun dictationSummary() = if (!refineEnabled) tr("AI cleanup is off")
        else engineProblem() ?: tr("{0} cleanup, {1}", prefs.cleanupLevel.label, engine.plain)

    private fun typingSummary() = listOfNotNull(
        tr("suggestions").takeIf { prefs.suggestions }, tr("autocorrect").takeIf { prefs.autocorrect },
        tr("swiping").takeIf { prefs.glide }, tr("terminal keys").takeIf { prefs.toolKeys },
    ).joinToString().replaceFirstChar { it.uppercase() }.ifEmpty { tr("Everything is off") }

    private fun wordsSummary() = when (words.size) {
        0 -> tr("Names it should spell your way")
        1 -> words[0].word
        else -> tr("{0} words", words.size)
    }

    private fun stylesSummary() = if (funStyles.isEmpty()) tr("None") else tr("{0} of {1} on", funStyles.size, Style.dialects.size)

    // Building blocks.

    /** Rows in one card, with lines between them. */
    @Composable
    private fun Group(vararg rows: @Composable () -> Unit) {
        Card(Modifier.fillMaxWidth()) {
            rows.forEachIndexed { i, row ->
                if (i > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                row()
            }
        }
    }

    /** Opens a page, and says what's set there; [alert] when it needs the user. */
    @Composable
    private fun LinkRow(@DrawableRes icon: Int, title: String, value: String, alert: Boolean = false, open: () -> Unit) {
        Row(Modifier.fillMaxWidth().clickable(onClick = open).padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(icon), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(24.dp))
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text(
                    value, style = MaterialTheme.typography.bodyMedium,
                    color = if (alert) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(painterResource(R.drawable.ic_chevron), null, tint = MaterialTheme.colorScheme.outline)
        }
    }

    @Composable
    private fun Intro(text: String) = Text(
        text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 4.dp),
    )

    @Composable
    private fun SetupCard() {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(tr("Finish setting up"), style = MaterialTheme.typography.titleMedium)
                SetupStep(1, micGranted, tr("Allow the microphone"), tr("So LarkBoard can hear your dictation."), tr("Allow")) {
                    micPermission.launch(Manifest.permission.RECORD_AUDIO)
                }
                SetupStep(2, imeEnabled, tr("Turn on LarkBoard"), tr("Switch LarkBoard on in the system keyboard list."), tr("Open")) {
                    startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
                }
                SetupStep(3, imeSelected, tr("Make LarkBoard your keyboard"), tr("Pick LarkBoard from the keyboard chooser."), tr("Choose")) {
                    getSystemService(InputMethodManager::class.java).showInputMethodPicker()
                }
            }
        }
    }

    @Composable
    private fun SetupStep(number: Int, done: Boolean, title: String, detail: String, action: String, onClick: () -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StepBadge(done, number)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (!done) FilledTonalButton(onClick = onClick) { Text(action) }
        }
    }

    @Composable
    private fun StepBadge(done: Boolean, number: Int) {
        Box(
            Modifier.size(32.dp).background(
                if (done) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
                CircleShape,
            ),
            contentAlignment = Alignment.Center,
        ) {
            if (done) Icon(painterResource(R.drawable.ic_check), null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(18.dp))
            else Text("$number", style = MaterialTheme.typography.labelLarge)
        }
    }

    @Composable
    private fun TryItCard() {
        var text by rememberSaveable { mutableStateOf("") }
        val field = remember { FocusRequester() }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Try it"), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    if (text.isNotEmpty()) TextButton(onClick = {
                        // Keep the cursor in the box (the button would take it), so the keyboard sees it emptied.
                        text = ""
                        field.requestFocus()
                    }) { Text(tr("Clear")) }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    placeholder = { Text(tr("Tap here, then tap the mic on the keyboard")) },
                    supportingText = { Text(tr("Try: “um so can we meet at 3, no, 4 tomorrow”")) },
                    minLines = 2,
                    // Like a messaging app: sentences start with a capital.
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                    modifier = Modifier.fillMaxWidth().focusRequester(field),
                )
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun CleanupCard() {
        Card(Modifier.fillMaxWidth()) {
            Row(
                Modifier.clickable { refineEnabled = !refineEnabled; prefs.refineEnabled = refineEnabled }.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(tr("AI cleanup"), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    Text(
                        if (refineEnabled) tr("Tidies up what you say before it goes in. Pick how much below; the buttons above the keys switch versions.")
                        else tr("Off: inserts exactly what you said."),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Switch(checked = refineEnabled, onCheckedChange = { refineEnabled = it; prefs.refineEnabled = it })
            }
            if (refineEnabled) {
                var level by remember { mutableStateOf(prefs.cleanupLevel) }
                Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                    Text(tr("What goes in when you stop talking"), style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.height(8.dp))
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        CleanupLevel.entries.forEachIndexed { i, option ->
                            SegmentedButton(
                                selected = level == option,
                                onClick = { level = option; prefs.cleanupLevel = option },
                                shape = SegmentedButtonDefaults.itemShape(i, CleanupLevel.entries.size),
                                icon = {}, // leaves room for the longest name
                            ) { Text(option.label, maxLines = 1) }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(level.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }

    private fun saveStyles(picked: Set<Style>) { funStyles = picked; prefs.funStyles = picked }

    /** Which fun styles the keyboard's "⋯" offers, each with what it sounds like. */
    @Composable
    private fun FunStyles() {
        Column {
            Intro(tr("Choose what the keyboard shows under ⋯, after you dictate or type. Here's how each one says “{0}”", Style.sharedExample))
            Spacer(Modifier.height(8.dp))
            Style.dialects.forEachIndexed { i, style ->
                val on = style in funStyles
                fun flip() = saveStyles(if (on) funStyles - style else funStyles + style)
                if (i > 0) HorizontalDivider()
                Row(Modifier.fillMaxWidth().clickable { flip() }.padding(horizontal = 4.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(style.label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                        Text(style.example, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(checked = on, onCheckedChange = { flip() })
                }
            }
        }
    }

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun TranslateRow() {
        var on by remember { mutableStateOf(prefs.translate) }
        var picked by remember { mutableStateOf(prefs.translations) }
        Column {
            SwitchRow(tr("Translation"), tr("Buttons under ⋯ on the keyboard that put what you said or typed in another language."), on) { on = it; prefs.translate = it }
            if (on) FlowRow(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Style.translations.forEach { s ->
                    FilterChip(selected = s in picked, label = { Text(s.label) },
                        leadingIcon = if (s in picked) { { Icon(painterResource(R.drawable.ic_check), null, Modifier.size(18.dp)) } } else null,
                        onClick = { picked = if (s in picked) picked - s else picked + s; prefs.translations = picked })
                }
            }
        }
    }

    @Composable
    private fun QuietBackgroundRow() {
        // Before Android 13 the phone's speech service uses the microphone itself; we can't filter that.
        val works = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU
        SwitchRow(
            tr("Quiet background voices"),
            if (works) tr("Leaves out people talking around you. Switch it off if it misses your own words.")
            else tr("Needs Android 13 or newer."),
            prefs.quietBackground && works, works,
        ) { prefs.quietBackground = it }
    }

    @Composable
    private fun TypingSwitches() {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Group(
                { SwitchRow(tr("Suggestions"), tr("Words above the keys as you type. Tap ✦ there for Grammar, Pro and the styles."), prefs.suggestions) { prefs.suggestions = it } },
                { SwitchRow(tr("Autocorrect"), tr("Fixes typos when you tap space. Backspace right after puts your word back."), prefs.autocorrect) { prefs.autocorrect = it } },
                { SwitchRow(tr("Swipe typing"), tr("Slide over a word's letters to type it."), prefs.glide) { prefs.glide = it } },
                { SwitchRow(tr("Terminal and coding keys"), tr("Esc, Tab, Ctrl, arrows and more. Tap ?123, then >_."), prefs.toolKeys) { prefs.toolKeys = it } },
            )
            Intro(tr("Worked out entirely on your phone. Nothing you type is learned or kept."))
        }
    }

    /** A setting that's on or off, with what it does. */
    @Composable
    private fun SwitchRow(title: String, detail: String, initial: Boolean, enabled: Boolean = true, save: (Boolean) -> Unit) {
        var on by remember { mutableStateOf(initial) }
        fun set(value: Boolean) { on = value; save(value) }
        Row(
            Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.5f).clickable(enabled = enabled) { set(!on) }.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text(detail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(12.dp))
            Switch(checked = on, enabled = enabled, onCheckedChange = { set(it) })
        }
    }

    /** One selectable engine: icon, name, tags, radio, status, and any actions it needs. */
    @Composable
    private fun EngineCard(
        option: Engine,
        @DrawableRes icon: Int,
        title: String,
        tags: String,
        status: String?,
        badge: String? = null,
        available: Boolean = true,
        content: @Composable () -> Unit = {},
    ) {
        val active = refineEnabled && available
        val selected = engine == option && active
        Card(
            modifier = Modifier.fillMaxWidth().alpha(if (active) 1f else 0.5f),
            colors = CardDefaults.cardColors(
                containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer
                else MaterialTheme.colorScheme.surfaceContainer,
            ),
            border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
        ) {
            Column(Modifier.clickable(enabled = active) { pick(option) }.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(40.dp).background(MaterialTheme.colorScheme.secondaryContainer, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(painterResource(icon), null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(22.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(title, style = MaterialTheme.typography.titleMedium)
                            if (badge != null) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    badge,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                    modifier = Modifier
                                        .background(MaterialTheme.colorScheme.tertiaryContainer, RoundedCornerShape(50))
                                        .padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                        Text(tags, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    RadioButton(selected = selected, enabled = active, onClick = { pick(option) })
                }
                if (status != null) {
                    Spacer(Modifier.height(10.dp))
                    Text(status, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                content()
            }
        }
    }

    private fun betaNote(onPhone: Boolean) = if (onPhone) tr("Still in beta: results may vary.") else tr("In beta, but the most thoroughly tested.")

    @Composable
    private fun BetaNote(onPhone: Boolean) {
        Spacer(Modifier.height(4.dp))
        Text(betaNote(onPhone), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }

    @Composable
    private fun GemmaCard() {
        val progress = gemmaProgress
        val status = when {
            progress != null -> tr("Downloading… {0} of {1} MB", progress.first / 1_000_000, progress.second / 1_000_000)
            gemmaReady -> tr("Downloaded ({0} MB). Runs on this phone; nothing leaves it.", gemma.file.length() / 1_000_000)
            else -> tr("Needs a one-time 2.5 GB download. Best on Wi-Fi.")
        }
        EngineCard(Engine.GEMMA, R.drawable.ic_phone_ai, "Gemma 4", tr("Free · On-device · Works on most phones"), status, badge = tr("Most private")) {
            BetaNote(onPhone = true)
            Spacer(Modifier.height(8.dp))
            when {
                progress != null -> {
                    LinearProgressIndicator(
                        progress = { progress.first.toFloat() / progress.second.coerceAtLeast(1) },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    )
                    TextButton(onClick = { gemma.delete(); gemmaProgress = null; gemmaReady = false }) { Text(tr("Cancel download")) }
                }
                gemmaReady -> OutlinedButton(onClick = { gemma.delete(); gemmaReady = false }) {
                    Icon(painterResource(R.drawable.ic_delete), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(tr("Delete model"))
                }
                else -> FilledTonalButton(onClick = { gemma.startDownload(); gemmaProgress = gemma.progress() }) {
                    Icon(painterResource(R.drawable.ic_download), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(tr("Download (2.5 GB)"))
                }
            }
        }
    }

    @Composable
    private fun NanoCard() {
        val usable = nanoStatus == FeatureStatus.AVAILABLE || nanoStatus == FeatureStatus.DOWNLOADABLE ||
            nanoStatus == FeatureStatus.DOWNLOADING
        val status = nanoProgress ?: when (nanoStatus) {
            null -> tr("Checking this phone…")
            FeatureStatus.AVAILABLE -> tr("Ready on this phone.")
            FeatureStatus.DOWNLOADABLE -> tr("Supported here; needs a one-time download.")
            FeatureStatus.DOWNLOADING -> tr("Downloading (Android handles this)…")
            else -> tr("Not available on this phone.")
        }
        EngineCard(
            Engine.NANO, R.drawable.ic_phone_ai, "Gemini Nano", tr("Free · On-device · Recent Pixels and Galaxy S25"), status,
            available = !nanoUnavailable,
        ) {
            if (usable) {
                BetaNote(onPhone = true)
                // Nano only runs for the top app, so Lark briefly takes the foreground; some apps
                // (Chrome) hide the keyboard when that happens.
                Spacer(Modifier.height(4.dp))
                Text(
                    tr("The keyboard may briefly hide in some apps, like Chrome."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (nanoStatus == FeatureStatus.DOWNLOADABLE && nanoProgress == null) {
                Spacer(Modifier.height(8.dp))
                FilledTonalButton(onClick = ::downloadNano) {
                    Icon(painterResource(R.drawable.ic_download), null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(tr("Download"))
                }
            }
        }
    }

    @Composable
    private fun CloudCard() {
        EngineCard(
            Engine.CLOUD, R.drawable.ic_cloud, "LarkBoard Cloud", tr("Free while in beta · Cloud · Nothing to download"),
            tr("Runs on LarkBoard's own server. What you dictate, or tap Grammar, Pro, a translation or a style for, is sent there and isn't kept."),
            badge = tr("Easiest"),
        ) {
            BetaNote(onPhone = false)
            TextButton(onClick = { openUrl(privacyUrl() + "#cloud") }) {
                Text(tr("How your text is handled"))
                Spacer(Modifier.width(6.dp))
                Icon(painterResource(R.drawable.ic_open), null, Modifier.size(16.dp))
            }
        }
    }

    /** Only usable once the phone has an engine of its own ready. */
    @Composable
    private fun FallbackRow() {
        val nanoReady = nanoStatus == FeatureStatus.AVAILABLE
        val ready = gemmaReady || nanoReady
        val by = if (gemmaReady) "Gemma" else "Gemini Nano"
        androidx.compose.runtime.key(ready) {
            SwitchRow(
                tr("Use this phone as a backup"),
                if (ready) tr("If {0} fails or takes too long, {1} cleans up on your phone instead. The first time can take a few seconds.", engine.plain, by)
                else if (nanoStatus == FeatureStatus.DOWNLOADABLE) tr("Needs an engine on your phone first: download Gemma or Gemini Nano above.")
                else tr("Needs an engine on your phone first: download Gemma above."),
                prefs.localFallback && ready, ready,
            ) { prefs.localFallback = it }
        }
    }

    @Composable
    private fun OllamaCard() {
        val model = remember { mutableStateOf(prefs.ollamaModel) }
        val url = remember { mutableStateOf(prefs.ollamaUrl) }
        EngineCard(
            Engine.OLLAMA, R.drawable.ic_server, tr("Your Ollama server"), tr("Your own server · Free"),
            serverStatus(model.value, url.value, tr("Enter your Ollama server's address, then pick a model.")),
        ) {
            AnimatedVisibility(engine == Engine.OLLAMA && refineEnabled) {
                ServerSetup(
                    savedUrl = url.value, savedModel = model.value,
                    placeholder = tr("192.168.1.20 or http://myserver:11434"),
                    connect = { address, _ ->
                        val base = ServerAddress.ollama(address)
                        base to OllamaRefiner.models(base)
                    },
                    onConnected = { base, _ -> prefs.ollamaUrl = base; url.value = base },
                    onModel = { prefs.ollamaModel = it; model.value = it },
                )
            }
        }
    }

    @Composable
    private fun OpenAiCard() {
        val model = remember { mutableStateOf(prefs.openaiModel) }
        val url = remember { mutableStateOf(prefs.openaiUrl) }
        EngineCard(
            Engine.OPENAI, R.drawable.ic_server, tr("OpenAI-compatible server"), "OpenAI, LM Studio, vLLM, OpenRouter…",
            serverStatus(model.value, url.value, tr("Enter the server's address (and its API key, if it needs one), then pick a model.")),
        ) {
            AnimatedVisibility(engine == Engine.OPENAI && refineEnabled) {
                ServerSetup(
                    savedUrl = url.value, savedModel = model.value,
                    placeholder = tr("https://api.openai.com/v1 or 192.168.1.20:1234"),
                    savedKey = prefs.openaiKey,
                    connect = { address, key -> OpenAiRefiner.models(address, key) },
                    onConnected = { base, key -> prefs.openaiUrl = base; prefs.openaiKey = key; url.value = base },
                    onModel = { prefs.openaiModel = it; model.value = it },
                )
            }
        }
    }

    private fun serverStatus(model: String, url: String, unset: String): String =
        if (model.isBlank() || url.isBlank()) unset
        else tr("Using {0} on {1}. What you dictate or clean up goes only to this server.", model, runCatching { java.net.URI(url).host }.getOrNull() ?: url)

    /**
     * The address (and key) of the user's own server, a Connect button that asks it for its
     * models, and a menu to pick one. [savedKey] null means the server type takes no key.
     */
    @Composable
    private fun ServerSetup(
        savedUrl: String,
        savedModel: String,
        placeholder: String,
        savedKey: String? = null,
        connect: suspend (address: String, key: String) -> Pair<String, List<String>>,
        onConnected: (base: String, key: String) -> Unit,
        onModel: (String) -> Unit,
    ) {
        var address by remember { mutableStateOf(savedUrl) }
        var key by remember { mutableStateOf(savedKey.orEmpty()) }
        var models by remember { mutableStateOf<List<String>?>(null) }
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        var menuOpen by remember { mutableStateOf(false) }
        val scope = rememberCoroutineScope()
        fun doConnect() {
            if (address.isBlank() || busy) return
            busy = true; error = null
            scope.launch {
                try {
                    val (base, found) = connect(address, key)
                    onConnected(base, key)
                    address = base
                    models = found
                    when {
                        found.isEmpty() -> error = tr("Connected, but the server has no models that can write text.")
                        // One model, or none picked yet and the saved one is gone: nothing to choose.
                        found.size == 1 -> onModel(found.first())
                        savedModel.isNotBlank() && savedModel !in found -> { onModel(""); menuOpen = true }
                        savedModel.isBlank() -> menuOpen = true
                    }
                } catch (e: RefineException) {
                    error = e.message
                } finally {
                    busy = false
                }
            }
        }
        // Coming back to a configured server: list its models again, so the menu is ready.
        LaunchedEffect(Unit) { if (savedUrl.isNotBlank() && models == null) doConnect() }
        Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = address, onValueChange = { address = it; models = null; error = null },
                label = { Text(tr("Server address")) }, placeholder = { Text(placeholder) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { doConnect() }),
                modifier = Modifier.fillMaxWidth(),
            )
            if (savedKey != null) {
                OutlinedTextField(
                    value = key, onValueChange = { key = it; models = null },
                    label = { Text(tr("API key (if it needs one)")) },
                    singleLine = true, visualTransformation = PasswordVisualTransformation(),
                    // A secret: no mic, no dictionary, no learning.
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { doConnect() }, enabled = address.isNotBlank() && !busy) {
                    Text(if (busy) tr("Connecting…") else if (models != null) tr("Refresh models") else tr("Connect"))
                }
            }
            error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
            val list = models
            if (list != null && list.isNotEmpty()) {
                Box {
                    OutlinedButton(onClick = { menuOpen = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(savedModel.ifBlank { tr("Pick a model") }, modifier = Modifier.weight(1f))
                        Text("▾")
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        list.forEach { m ->
                            DropdownMenuItem(text = { Text(m) }, onClick = { onModel(m); menuOpen = false })
                        }
                    }
                }
            }
            if (ServerAddress.isPlainHttpOutside(address)) {
                Text(
                    tr("This address isn't encrypted (http) and isn't on your home network, so what you dictate could be read on the way. Use https if you can."),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }

    @Composable
    private fun ClaudeCard() {
        var key by remember { mutableStateOf(prefs.apiKey) }
        var model by remember { mutableStateOf(prefs.model) }
        var savedKey by remember { mutableStateOf(prefs.apiKey) }
        var savedModel by remember { mutableStateOf(prefs.model) }
        val changed = key.trim() != savedKey || model.trim() != savedModel
        val status = if (savedKey.isBlank()) tr("Needs your own Anthropic API key.") else tr("API key saved on this phone.")
        EngineCard(Engine.CLAUDE, R.drawable.ic_cloud, "Claude", tr("Best wording · Cloud · Your API key"), status) {
            AnimatedVisibility(engine == Engine.CLAUDE && refineEnabled) {
                Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = key, onValueChange = { key = it },
                        label = { Text(tr("API key")) }, placeholder = { Text("sk-ant-…") },
                        singleLine = true, visualTransformation = PasswordVisualTransformation(),
                        // Tell keyboards (Lark included) it's a secret: no mic, no dictionary, no learning.
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = model, onValueChange = { model = it },
                        label = { Text(tr("Model")) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = {
                                prefs.apiKey = key; prefs.model = model
                                savedKey = prefs.apiKey; savedModel = prefs.model
                                key = savedKey; model = savedModel
                            },
                            enabled = changed,
                        ) { Text(if (changed || savedKey.isBlank()) tr("Save") else tr("Saved")) }
                        Spacer(Modifier.width(8.dp))
                        TextButton(onClick = { openUrl(CONSOLE_URL) }) {
                            Text(tr("Get a key"))
                            Spacer(Modifier.width(6.dp))
                            Icon(painterResource(R.drawable.ic_open), null, Modifier.size(16.dp))
                        }
                    }
                    Text(
                        tr("Stored encrypted on this phone and only ever sent to Anthropic. Each cleanup is billed to your Anthropic account."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }

    @Composable
    private fun DictionaryCard() {
        var newWord by remember { mutableStateOf("") }
        val add = {
            if (newWord.isNotBlank()) {
                dictionary.add(newWord)
                newWord = ""
                words = dictionary.entries()
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text(
                    tr("Spelled your way from now on. Or add one from any app: select a misheard word, then tap “Add to dictionary” on the keyboard."),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = newWord, onValueChange = { newWord = it },
                        placeholder = { Text(tr("Add a name or word")) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { add() }),
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    FilledTonalButton(onClick = add, enabled = newWord.isNotBlank()) {
                        Icon(painterResource(R.drawable.ic_add), tr("Add"), Modifier.size(18.dp))
                    }
                }
                if (words.isEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text(tr("No words yet."), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.outline)
                }
                words.forEachIndexed { i, e ->
                    if (i == 0) Spacer(Modifier.height(8.dp))
                    if (i > 0) HorizontalDivider()
                    Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(R.drawable.ic_book), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(e.word, style = MaterialTheme.typography.bodyLarge)
                            if (e.heardAs.isNotEmpty()) {
                                Text(
                                    tr("Heard as: {0}", e.heardAs.joinToString(", ")),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        IconButton(onClick = { dictionary.remove(e.word); words = dictionary.entries() }) {
                            Icon(painterResource(R.drawable.ic_delete), tr("Remove {0}", e.word), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }

    /** First run: pick the engine that cleans up dictation. Can't be dismissed without a choice. */
    @Composable
    private fun EngineChooser(onChoose: (Engine) -> Unit) {
        // LarkBoard Cloud is one tap: nothing to download, no key.
        var choice by remember { mutableStateOf(Engine.CLOUD) }
        AlertDialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            icon = { Image(painterResource(R.drawable.ic_logo), null, Modifier.size(48.dp)) },
            title = { Text(tr("Choose your engine")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(
                        tr("The AI that cleans up what you say. You can change it any time in settings."),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Spacer(Modifier.height(12.dp))
                    ChooserOption(
                        choice == Engine.CLOUD, true, "LarkBoard Cloud", tr("Easiest"),
                        tr("Works right away: nothing to download, no key. Free while LarkBoard is in beta. ") +
                            tr("What you dictate or clean up is sent to LarkBoard's server, and isn't kept.") + " " + betaNote(onPhone = false),
                    ) { choice = Engine.CLOUD }
                    ChooserOption(
                        choice == Engine.GEMMA, true, "Gemma 4", tr("Most private"),
                        (if (gemmaReady) tr("Free and private, on your phone. Already downloaded.")
                        else tr("Free and private, on your phone. Needs a one-time 2.5 GB download; Wi-Fi is best.")) + " " + betaNote(onPhone = true),
                    ) { choice = Engine.GEMMA }
                    ChooserOption(
                        choice == Engine.NANO, !nanoUnavailable && nanoStatus != null, "Gemini Nano", null,
                        when {
                            nanoStatus == null -> tr("Checking whether this phone has it…")
                            nanoUnavailable -> tr("Not available on this phone.")
                            else -> tr("Free and private, built into this phone. The keyboard may briefly hide in Chrome.") + " " + betaNote(onPhone = true)
                        },
                    ) { choice = Engine.NANO }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        tr("Want Claude, or your own Ollama or OpenAI-compatible server? Those are in settings, under Dictation, then AI engine."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                Button(onClick = { onChoose(choice) }) {
                    Text(
                        when (choice) {
                            Engine.GEMMA -> if (gemmaReady) tr("Use Gemma") else tr("Download Gemma")
                            Engine.NANO -> if (nanoStatus == FeatureStatus.DOWNLOADABLE) tr("Download Nano") else tr("Use Gemini Nano")
                            Engine.CLOUD -> tr("Use LarkBoard Cloud")
                            else -> tr("Use {0}", choice.label)
                        },
                    )
                }
            },
        )
    }

    @Composable
    private fun ChooserOption(selected: Boolean, enabled: Boolean, title: String, badge: String?, detail: String, onClick: () -> Unit) {
        Row(
            Modifier.fillMaxWidth().alpha(if (enabled) 1f else 0.5f)
                .clickable(enabled = enabled, onClick = onClick).padding(vertical = 8.dp),
            verticalAlignment = Alignment.Top,
        ) {
            RadioButton(selected = selected && enabled, enabled = enabled, onClick = onClick)
            Spacer(Modifier.width(4.dp))
            Column(Modifier.weight(1f).padding(top = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    if (badge != null) {
                        Spacer(Modifier.width(8.dp))
                        Text(
                            badge,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier
                                .background(MaterialTheme.colorScheme.tertiaryContainer, RoundedCornerShape(50))
                                .padding(horizontal = 8.dp, vertical = 2.dp),
                        )
                    }
                }
                Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    /** The language of everything: what it listens for, the keys and words, and these screens. */
    @Composable
    private fun LanguageCard() {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(vertical = 16.dp)) {
                Text(tr("Language"), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, modifier = Modifier.padding(horizontal = 16.dp))
                Text(
                    tr("What LarkBoard listens for, types and shows. Auto follows your phone."),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp),
                )
                LanguageChoice.entries.forEach { option ->
                    fun pick() {
                        prefs.language = option
                        // Everything on screen changes with it.
                        if (Lang.choose(this@SettingsActivity, prefs)) funStyles = prefs.funStyles
                        recreate()
                    }
                    Row(Modifier.fillMaxWidth().clickable { pick() }.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = prefs.language == option, onClick = { pick() })
                        Text(option.label, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun AppearanceCard() {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_palette), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(tr("Theme"), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                        Text(
                            tr("For the keyboard and this screen. System follows your phone."),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                val modes = ThemeMode.entries
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    modes.forEachIndexed { i, mode ->
                        SegmentedButton(
                            selected = theme == mode,
                            onClick = { theme = mode; prefs.theme = mode },
                            shape = SegmentedButtonDefaults.itemShape(i, modes.size),
                            icon = {
                                Icon(
                                    painterResource(
                                        when (mode) {
                                            ThemeMode.SYSTEM -> R.drawable.ic_phone_ai
                                            ThemeMode.LIGHT -> R.drawable.ic_sun
                                            ThemeMode.DARK -> R.drawable.ic_moon
                                        },
                                    ),
                                    null, Modifier.size(18.dp),
                                )
                            },
                        ) { Text(mode.label) }
                    }
                }
            }
        }
    }

    @Composable
    private fun AboutCard() {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(vertical = 8.dp)) {
                AboutRow(R.drawable.ic_help, tr("Help"), tr("Setting up, engines, problems")) { openUrl(SITE + "support/") }
                AboutRow(R.drawable.ic_shield, tr("Privacy policy"), tr("What stays on your phone, and what doesn't")) { openUrl(privacyUrl()) }
                AboutRow(R.drawable.ic_article, tr("Terms of use"), null) { openUrl(SITE + "terms/") }
                AboutRow(R.drawable.ic_code, tr("Source code"), tr("Open source, Apache 2.0")) { openUrl(SOURCE_URL) }
                HorizontalDivider(Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                Text(
                    tr("LarkBoard {0} · made by Halcyon, published by Colonial Pool Company", appVersion()),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
        }
    }

    @Composable
    private fun AboutRow(@DrawableRes icon: Int, title: String, detail: String?, onClick: () -> Unit) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(icon), null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                if (detail != null) {
                    Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Icon(painterResource(R.drawable.ic_open), tr("Opens in your browser"), tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(18.dp))
        }
    }

    /**
     * Send feedback: a kind, a message, an optional email for a reply, and the device details that
     * go with it, shown before sending. See [Feedback].
     */
    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun FeedbackDialog(onClose: () -> Unit) {
        var kind by remember { mutableStateOf(Feedback.Kind.BUG) }
        var message by remember { mutableStateOf("") }
        var email by remember { mutableStateOf("") }
        var sending by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf<String?>(null) }
        val details = remember { Feedback.details(this, prefs) }
        val scope = rememberCoroutineScope()
        AlertDialog(
            onDismissRequest = { if (!sending) onClose() },
            title = { Text(tr("Send feedback")) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                        Feedback.Kind.entries.forEachIndexed { i, k ->
                            SegmentedButton(
                                selected = kind == k, onClick = { kind = k },
                                shape = SegmentedButtonDefaults.itemShape(i, Feedback.Kind.entries.size),
                            ) { Text(k.label) }
                        }
                    }
                    OutlinedTextField(
                        value = message, onValueChange = { message = it.take(4000); error = null },
                        label = { Text(if (kind == Feedback.Kind.BUG) tr("What went wrong?") else tr("Your message")) },
                        placeholder = { Text(if (kind == Feedback.Kind.BUG) tr("What you did, what happened, what you expected") else "") },
                        minLines = 4, modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = email, onValueChange = { email = it; error = null },
                        label = { Text(tr("Your email (optional)")) },
                        supportingText = { Text(tr("Only if you'd like a reply. Never shown publicly.")) },
                        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        tr("Sent with it: {0}. Nothing you've dictated or typed elsewhere. ", Feedback.describe(details)) +
                            tr("We read every report; ones we act on may become public issues on GitHub, without your email."),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                Button(
                    enabled = message.isNotBlank() && !sending,
                    onClick = {
                        sending = true; error = null
                        scope.launch {
                            try {
                                Feedback.send(this@SettingsActivity, kind, message, email, details)
                                android.widget.Toast.makeText(this@SettingsActivity, tr("Thanks! Your feedback was sent."), android.widget.Toast.LENGTH_LONG).show()
                                onClose()
                            } catch (e: RefineException) {
                                error = e.message
                            } finally {
                                sending = false
                            }
                        }
                    },
                ) { Text(if (sending) tr("Sending…") else tr("Send")) }
            },
            dismissButton = { TextButton(onClick = onClose, enabled = !sending) { Text(tr("Cancel")) } },
        )
    }

    /** The policy in the user's language: site/privacy/es and pt. */
    private fun privacyUrl() = SITE + "privacy/" + Lang.pack?.let { "${it.code}/" }.orEmpty()

    private fun openUrl(url: String) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
    }

    private fun appVersion(): String = runCatching {
        packageManager.getPackageInfo(packageName, 0).versionName ?: ""
    }.getOrDefault("")
}

/** Material 3 theme, light or dark as chosen, with the wallpaper-based colors on Android 12+. */
@Composable
fun LarkTheme(dark: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val colors = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        dark -> darkColorScheme(primary = Color(0xFF9BB7FF))
        else -> lightColorScheme(primary = Color(0xFF3B66D6))
    }
    MaterialTheme(colorScheme = colors) {
        Surface(color = MaterialTheme.colorScheme.surface, content = content)
    }
}
