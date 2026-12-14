package org.lineageos.pcroot.ui

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.filled.AdminPanelSettings
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.GppGood
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Password
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.lineageos.pcroot.CallerPackages
import org.lineageos.pcroot.PasswordStore
import org.lineageos.pcroot.R
import org.lineageos.pcroot.RootStore
import org.lineageos.pcroot.ShizukuClient
import org.lineageos.pcroot.core.AppRoster
import org.lineageos.pcroot.core.AppRow
import org.lineageos.pcroot.core.Grant
import org.lineageos.pcroot.core.Outcome
import org.lineageos.pcroot.core.RootLogEntry
import org.lineageos.pcroot.core.ShizukuState

private const val REFRESH_MILLIS = 2000L
private const val RECENT_COUNT = 5
private val TWO_COLUMN_WIDTH = 820.dp

/** What the files hold right now; read off the main thread. */
private data class Snapshot(
    val isEnabled: Boolean,
    val isPasswordOn: Boolean,
    val apps: List<AppRow>,
    val log: List<RootLogEntry>,
    val shizuku: ShizukuState,
)

private val EMPTY = Snapshot(false, false, emptyList(), emptyList(), ShizukuState.ABSENT)

/** The pages of the sidebar. */
private enum class Page(val label: Int, val subtitle: Int, val icon: ImageVector, val selectedIcon: ImageVector) {
    ACCESS(R.string.nav_access, R.string.page_access_subtitle, Icons.Outlined.Security, Icons.Filled.Security),
    APPS(R.string.tab_apps, R.string.page_apps_subtitle, Icons.Outlined.Apps, Icons.Filled.Apps),
    LOG(R.string.tab_log, R.string.page_log_subtitle, Icons.AutoMirrored.Outlined.ReceiptLong, Icons.AutoMirrored.Filled.ReceiptLong),
}

/** The count shown next to a page in the sidebar. */
private val PAGE_BADGES: Map<Page, (Snapshot) -> Int> = mapOf(
    Page.ACCESS to { _ -> 0 },
    Page.APPS to { s -> s.apps.size },
    Page.LOG to { s -> s.log.size },
)

/** One password question on screen: what to ask, how to check it and what to do once it is accepted. */
private class PasswordStep(val mode: PasswordMode, val onSubmit: (String) -> Boolean, val onDone: () -> Unit)

/** What the pages read and the actions they call. */
private class ScreenState(
    val snapshot: Snapshot,
    val store: RootStore,
    val gate: (() -> Unit) -> Unit,
    val refresh: () -> Unit,
    val onRootChange: (Boolean) -> Unit,
    val onPasswordChange: (Boolean) -> Unit,
    val onChangePassword: () -> Unit,
    val onOpenLog: () -> Unit,
    val shizukuNote: Int?,
    val isShizukuStarting: Boolean,
    val onShizukuStart: () -> Unit,
    val onShizukuBootChange: (Boolean) -> Unit,
)

private val PAGE_VIEWS: Map<Page, @Composable (ScreenState) -> Unit> = mapOf(
    Page.ACCESS to { state -> AccessPage(state) },
    Page.APPS to { state -> AppsPage(state) },
    Page.LOG to { state -> LogPage(state) },
)

@Composable
fun RootScreen(store: RootStore, passwords: PasswordStore) {
    var snapshot by remember { mutableStateOf(EMPTY) }
    var step by remember { mutableStateOf<PasswordStep?>(null) }
    var page by remember { mutableStateOf(Page.ACCESS) }
    var shizukuNote by remember { mutableStateOf<Int?>(null) }
    var isShizukuStarting by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val shizuku = remember { ShizukuClient(context) }
    val scope = rememberCoroutineScope()
    fun refresh() { snapshot = readSnapshot(context, store, passwords, shizuku) }
    fun startShizuku() {
        isShizukuStarting = true
        shizukuNote = null
        scope.launch {
            val isStarted = withContext(Dispatchers.IO) { shizuku.start() }
            shizukuNote = if (isStarted) R.string.shizuku_started else R.string.shizuku_failed
            isShizukuStarting = false
            snapshot = withContext(Dispatchers.IO) { readSnapshot(context, store, passwords, shizuku) }
        }
    }
    // Runs the action now, or after the password when the option is on.
    fun gate(action: () -> Unit) {
        if (!passwords.isRequired()) return action()
        step = PasswordStep(PasswordMode.VERIFY, passwords::isMatch, action)
    }
    fun createPassword() {
        step = PasswordStep(PasswordMode.CREATE, { passwords.set(it); true }, ::refresh)
    }
    LaunchedEffect(Unit) {
        while (true) {
            snapshot = withContext(Dispatchers.IO) { readSnapshot(context, store, passwords, shizuku) }
            delay(REFRESH_MILLIS)
        }
    }
    val state = ScreenState(
        snapshot = snapshot,
        store = store,
        gate = ::gate,
        refresh = ::refresh,
        onRootChange = { on ->
            store.setEnabled(on)
            snapshot = snapshot.copy(isEnabled = on)
        },
        onPasswordChange = { on -> if (on) createPassword() else gate { passwords.clear(); refresh() } },
        onChangePassword = { gate(::createPassword) },
        onOpenLog = { page = Page.LOG },
        shizukuNote = shizukuNote,
        isShizukuStarting = isShizukuStarting,
        onShizukuStart = { gate(::startShizuku) },
        onShizukuBootChange = { on ->
            gate {
                scope.launch {
                    withContext(Dispatchers.IO) { shizuku.setStartAtBoot(on) }
                    snapshot = snapshot.copy(shizuku = snapshot.shizuku.copy(isStartAtBoot = on))
                }
            }
        },
    )
    Scaffold(containerColor = MaterialTheme.colorScheme.surfaceContainer) { padding ->
        BoxWithConstraints(Modifier.padding(padding).fillMaxSize()) {
            val isCompact = maxWidth < COMPACT_WIDTH_DP.dp
            Row(Modifier.fillMaxSize()) {
                AppSidebar(Icons.Filled.AdminPanelSettings, stringResource(R.string.app_name), isCompact) {
                    Page.entries.forEach { item ->
                        NavItem(
                            icon = item.icon,
                            selectedIcon = item.selectedIcon,
                            label = stringResource(item.label),
                            isSelected = page == item,
                            isCompact = isCompact,
                            onClick = { page = item },
                            badge = PAGE_BADGES.getValue(item)(snapshot).takeIf { it > 0 }?.toString(),
                        )
                    }
                }
                AnimatedContent(
                    targetState = page,
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    transitionSpec = {
                        (fadeIn(tween(220, delayMillis = 60)) + slideInVertically(tween(220, delayMillis = 60)) { it / 24 })
                            .togetherWith(fadeOut(tween(90)))
                    },
                    label = "page",
                ) { current -> PAGE_VIEWS.getValue(current)(state) }
            }
        }
    }
    step?.let { current ->
        key(current) {
            PasswordDialog(
                mode = current.mode,
                message = null,
                isRetryAllowed = true,
                onSubmit = current.onSubmit,
                onResult = { isAccepted -> step = null; if (isAccepted) current.onDone() },
                onCancel = { step = null },
            )
        }
    }
}

private fun readSnapshot(context: Context, store: RootStore, passwords: PasswordStore, shizuku: ShizukuClient): Snapshot {
    val log = store.readLog()
    val roster = AppRoster.build(store.readPolicy(), log) { CallerPackages.find(context, it) }
    return Snapshot(store.isEnabled(), passwords.isRequired(), roster, log, shizuku.readState())
}

/** A scrolling page: its header and content in a centered column that keeps a readable width. */
@Composable
private fun PageColumn(page: Page, actions: @Composable RowScope.() -> Unit = {}, content: LazyListScope.() -> Unit) {
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 8.dp, end = PAGE_PADDING, top = PAGE_PADDING, bottom = PAGE_PADDING),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item(key = "header") {
            PageHeader(
                page.selectedIcon,
                stringResource(page.label),
                stringResource(page.subtitle),
                Modifier.widthIn(max = PAGE_MAX_WIDTH),
                actions,
            )
        }
        content()
    }
}

private val PAGE_ITEM = Modifier.widthIn(max = PAGE_MAX_WIDTH).fillMaxWidth()

/** An empty page: the empty state on a rounded panel. */
private fun LazyListScope.emptyPanel(icon: ImageVector, text: Int) {
    item(key = "empty") {
        Box(PAGE_ITEM.clip(PanelShape).background(MaterialTheme.colorScheme.surface)) {
            EmptyState(icon, stringResource(text))
        }
    }
}

// Access: the root switch, the password option and the latest requests.

@Composable
private fun AccessPage(state: ScreenState) {
    PageColumn(Page.ACCESS) {
        item(key = "access") {
            BoxWithConstraints(PAGE_ITEM) {
                val isWide = maxWidth >= TWO_COLUMN_WIDTH
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                        RootHero(state.snapshot.isEnabled, state.onRootChange)
                        SecuritySection(state.snapshot.isPasswordOn, state.onPasswordChange, state.onChangePassword)
                        if (state.snapshot.shizuku.isInstalled) ShizukuSection(state)
                        if (!isWide) RecentSection(state.snapshot.log, state.onOpenLog)
                    }
                    if (isWide) Column(Modifier.weight(1f)) { RecentSection(state.snapshot.log, state.onOpenLog) }
                }
            }
        }
    }
}

/** The main switch, large: a tonal card that lights up while root is on. */
@Composable
private fun RootHero(isEnabled: Boolean, onChange: (Boolean) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val container by animateColorAsState(if (isEnabled) colors.primaryContainer else colors.surface, label = "heroContainer")
    val content by animateColorAsState(if (isEnabled) colors.onPrimaryContainer else colors.onSurface, label = "heroContent")
    Surface(
        onClick = { onChange(!isEnabled) },
        modifier = Modifier.fillMaxWidth(),
        shape = PanelShape,
        color = container,
        contentColor = content,
    ) {
        Column(Modifier.padding(24.dp).animateContentSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconBadge(
                    if (isEnabled) Icons.Filled.AdminPanelSettings else Icons.Filled.GppGood,
                    size = 64.dp,
                    shape = RoundedCornerShape(20.dp),
                    container = if (isEnabled) colors.primary else colors.secondaryContainer,
                    content = if (isEnabled) colors.onPrimary else colors.onSecondaryContainer,
                )
                Spacer(Modifier.weight(1f))
                Switch(checked = isEnabled, onCheckedChange = onChange)
            }
            Spacer(Modifier.height(20.dp))
            Text(stringResource(R.string.root_access), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(4.dp))
            AnimatedContent(if (isEnabled) R.string.root_on_summary else R.string.root_off_summary, label = "heroSummary") { summary ->
                Text(stringResource(summary), style = MaterialTheme.typography.bodyLarge, color = content.copy(alpha = 0.85f))
            }
        }
    }
}

/** Only while Shizuku is installed for this user. The start needs root access on; the daemon starts it as root. */
@Composable
private fun ShizukuSection(state: ScreenState) {
    val shizuku = state.snapshot.shizuku
    val isRootOn = state.snapshot.isEnabled
    val note = state.shizukuNote
    val summary = when {
        !isRootOn -> R.string.shizuku_needs_root
        note != null -> note
        shizuku.isRunning -> R.string.shizuku_running
        else -> R.string.shizuku_stopped
    }
    SettingsSection(stringResource(R.string.section_shizuku)) {
        SettingRow(Icons.Outlined.PlayArrow, stringResource(R.string.shizuku_start), stringResource(summary), onClick = null) {
            FilledTonalButton(onClick = state.onShizukuStart, enabled = isRootOn && !shizuku.isRunning && !state.isShizukuStarting) {
                Text(stringResource(if (state.isShizukuStarting) R.string.shizuku_starting else R.string.shizuku_start_button))
            }
        }
        RowDivider()
        SettingRow(
            Icons.Outlined.PowerSettingsNew,
            stringResource(R.string.shizuku_boot),
            stringResource(R.string.shizuku_boot_summary),
            onClick = { state.onShizukuBootChange(!shizuku.isStartAtBoot) },
        ) {
            Switch(checked = shizuku.isStartAtBoot, onCheckedChange = state.onShizukuBootChange)
        }
    }
}

@Composable
private fun SecuritySection(isOn: Boolean, onChange: (Boolean) -> Unit, onChangePassword: () -> Unit) {
    SettingsSection(stringResource(R.string.section_security)) {
        SettingRow(
            Icons.Outlined.Lock,
            stringResource(R.string.password_option),
            stringResource(if (isOn) R.string.password_option_on else R.string.password_option_off),
            onClick = { onChange(!isOn) },
        ) {
            Switch(checked = isOn, onCheckedChange = onChange)
        }
        AnimatedVisibility(isOn) {
            Column {
                RowDivider()
                SettingRow(Icons.Outlined.Password, stringResource(R.string.password_change), null, onClick = onChangePassword) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** The last few requests, newest first, with a way to the full log. */
@Composable
private fun RecentSection(log: List<RootLogEntry>, onOpenLog: () -> Unit) {
    val recent = log.takeLast(RECENT_COUNT).asReversed()
    SettingsSection(stringResource(R.string.recent_title)) {
        if (recent.isEmpty()) EmptyState(Icons.Outlined.History, stringResource(R.string.log_empty), Modifier.padding(vertical = 8.dp))
        recent.forEachIndexed { index, entry ->
            if (index > 0) RowDivider(start = 72.dp)
            LogEntryRow(entry, Modifier.fillMaxWidth().padding(horizontal = 8.dp).clip(RowShape), Color.Transparent)
        }
        if (recent.isNotEmpty()) {
            TextButton(onClick = onOpenLog, modifier = Modifier.align(Alignment.End).padding(end = 12.dp)) {
                Text(stringResource(R.string.recent_open_log))
                Spacer(Modifier.width(4.dp))
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, modifier = Modifier.size(18.dp))
            }
        }
    }
}

// Apps: every app that asked, its decision and when it last asked.

@Composable
private fun AppsPage(state: ScreenState) {
    val apps = state.snapshot.apps
    PageColumn(Page.APPS) {
        if (apps.isEmpty()) emptyPanel(Icons.Outlined.Apps, R.string.apps_empty)
        itemsIndexed(apps, key = { _, app -> app.uid }) { index, app ->
            AppDecisionRow(app, groupShape(index, apps.size), state)
        }
    }
}

/** The look of a decision or an outcome: an icon and a tone. */
private data class Tone(val icon: ImageVector, val container: Color, val content: Color)

@Composable
private fun grantTone(grant: Grant?): Tone {
    val colors = MaterialTheme.colorScheme
    return mapOf(
        Grant.ALLOW to Tone(Icons.Filled.CheckCircle, colors.tertiaryContainer, colors.onTertiaryContainer),
        Grant.DENY to Tone(Icons.Filled.Block, colors.errorContainer, colors.onErrorContainer),
        null to Tone(Icons.AutoMirrored.Outlined.HelpOutline, colors.surfaceContainerHighest, colors.onSurfaceVariant),
    ).getValue(grant)
}

@Composable
private fun AppDecisionRow(app: AppRow, shape: Shape, state: ScreenState) {
    val context = LocalContext.current
    val name = remember(app.uid) { AppNames.find(context, app.uid) }
    val packageName = remember(app.uid) { AppNames.findPackage(context, app.uid) }
    val interaction = remember { MutableInteractionSource() }
    val isHovered by interaction.collectIsHoveredAsState()
    val tone = grantTone(app.grant)
    Row(
        PAGE_ITEM.padding(bottom = 2.dp).heightIn(min = 76.dp).clip(shape)
            .background(hoverColor(isHovered, rest = MaterialTheme.colorScheme.surface))
            .hoverable(interaction)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(packageName, name, size = 44.dp)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Pill(stringResource(GRANT_TEXTS.getValue(app.grant)), icon = tone.icon, container = tone.container, content = tone.content)
                app.lastRequestMillis?.let {
                    Spacer(Modifier.width(10.dp))
                    Text(
                        formatTime(it),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        app.grant?.let {
            TextButton({ state.gate { state.store.removeGrant(app.uid); state.refresh() } }) { Text(stringResource(R.string.forget)) }
            Spacer(Modifier.width(8.dp))
        }
        Switch(
            checked = app.grant == Grant.ALLOW,
            onCheckedChange = { on ->
                state.gate {
                    state.store.setGrant(app.uid, if (on) Grant.ALLOW else Grant.DENY, packageName)
                    state.refresh()
                }
            },
        )
    }
}

private val GRANT_TEXTS = mapOf(
    Grant.ALLOW to R.string.status_allowed,
    Grant.DENY to R.string.status_denied,
    null to R.string.status_undecided,
)

// Log: every request with its outcome and command.

@Composable
private fun LogPage(state: ScreenState) {
    val log = state.snapshot.log
    PageColumn(
        Page.LOG,
        actions = {
            FilledTonalButton(onClick = { state.store.clearLog(); state.refresh() }, enabled = log.isNotEmpty()) {
                Icon(Icons.Filled.DeleteSweep, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.clear_log))
            }
        },
    ) {
        if (log.isEmpty()) emptyPanel(Icons.Outlined.History, R.string.log_empty)
        itemsIndexed(log) { index, entry ->
            LogEntryRow(entry, PAGE_ITEM.padding(bottom = 2.dp).clip(groupShape(index, log.size)), MaterialTheme.colorScheme.surface)
        }
    }
}

@Composable
private fun outcomeTone(outcome: Outcome): Tone {
    val colors = MaterialTheme.colorScheme
    val quiet = colors.surfaceContainerHighest to colors.onSurfaceVariant
    return mapOf(
        Outcome.ALLOWED to Tone(Icons.Filled.CheckCircle, colors.tertiaryContainer, colors.onTertiaryContainer),
        Outcome.DENIED to Tone(Icons.Filled.Block, colors.errorContainer, colors.onErrorContainer),
        Outcome.OFF to Tone(Icons.Outlined.PowerSettingsNew, quiet.first, quiet.second),
        Outcome.NO_ANSWER to Tone(Icons.Outlined.HourglassEmpty, quiet.first, quiet.second),
        Outcome.NO_MANAGER to Tone(Icons.Outlined.ErrorOutline, quiet.first, quiet.second),
    ).getValue(outcome)
}

/** A request: who asked, the outcome, the command in monospace and the time on the right. */
@Composable
private fun LogEntryRow(entry: RootLogEntry, modifier: Modifier, rest: Color) {
    val context = LocalContext.current
    // The package the daemon logged is who asked then; the uid's owner now may be another app.
    val name = remember(entry) {
        entry.packageName?.let { AppNames.findLabel(context, it) } ?: AppNames.find(context, entry.uid)
    }
    val packageName = remember(entry) { entry.packageName ?: AppNames.findPackage(context, entry.uid) }
    val interaction = remember { MutableInteractionSource() }
    val isHovered by interaction.collectIsHoveredAsState()
    val tone = outcomeTone(entry.outcome)
    Row(
        modifier.heightIn(min = 68.dp).background(hoverColor(isHovered, rest = rest)).hoverable(interaction)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(packageName, name)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(8.dp))
                Pill(stringResource(OUTCOME_TEXTS.getValue(entry.outcome)), icon = tone.icon, container = tone.container, content = tone.content)
            }
            Spacer(Modifier.height(2.dp))
            Text(
                entry.command,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(formatTime(entry.timeMillis), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private val OUTCOME_TEXTS = mapOf(
    Outcome.ALLOWED to R.string.outcome_allowed,
    Outcome.DENIED to R.string.outcome_denied,
    Outcome.OFF to R.string.outcome_off,
    Outcome.NO_ANSWER to R.string.outcome_no_answer,
    Outcome.NO_MANAGER to R.string.outcome_no_manager,
)

@Composable
private fun formatTime(millis: Long): String =
    DateFormat.getMediumDateFormat(LocalContext.current).format(millis) + " " +
        DateFormat.getTimeFormat(LocalContext.current).format(millis)
