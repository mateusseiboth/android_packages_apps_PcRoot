package org.lineageos.pcroot.ui

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.lineageos.pcroot.R
import org.lineageos.pcroot.PasswordStore
import org.lineageos.pcroot.RootStore
import org.lineageos.pcroot.core.AppRoster
import org.lineageos.pcroot.core.AppRow
import org.lineageos.pcroot.core.Grant
import org.lineageos.pcroot.core.RootLogEntry

private const val REFRESH_MILLIS = 2000L
private val CONTENT_MAX_WIDTH = 720.dp
private val PANEL_SHAPE = RoundedCornerShape(16.dp)

/** What the files hold right now; read off the main thread. */
private data class Snapshot(
    val isEnabled: Boolean,
    val isPasswordOn: Boolean,
    val apps: List<AppRow>,
    val log: List<RootLogEntry>,
)

private val EMPTY = Snapshot(false, false, emptyList(), emptyList())

private val TAB_TITLES = listOf(R.string.tab_apps, R.string.tab_log)

/** One password question on screen: what to ask, how to check it and what to do once it is accepted. */
private class PasswordStep(val mode: PasswordMode, val onSubmit: (String) -> Boolean, val onDone: () -> Unit)

@Composable
fun RootScreen(store: RootStore, passwords: PasswordStore) {
    var snapshot by remember { mutableStateOf(EMPTY) }
    var step by remember { mutableStateOf<PasswordStep?>(null) }
    fun refresh() { snapshot = readSnapshot(store, passwords) }
    // Runs the action now, or after the password when the option is on.
    fun gate(action: () -> Unit) {
        if (!passwords.isRequired()) return action()
        step = PasswordStep(PasswordMode.VERIFY, passwords::isMatch, action)
    }
    fun createPassword() {
        step = PasswordStep(PasswordMode.CREATE, { passwords.set(it); true }, ::refresh)
    }
    var tab by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            snapshot = withContext(Dispatchers.IO) { readSnapshot(store, passwords) }
            delay(REFRESH_MILLIS)
        }
    }
    Scaffold(containerColor = MaterialTheme.colorScheme.surfaceContainer) { padding ->
        Box(Modifier.padding(padding).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = CONTENT_MAX_WIDTH).fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text(
                    stringResource(R.string.app_name),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(start = 4.dp, bottom = 12.dp),
                )
                StateCard(snapshot.isEnabled) { on ->
                    store.setEnabled(on)
                    snapshot = snapshot.copy(isEnabled = on)
                }
                PasswordCard(
                    isOn = snapshot.isPasswordOn,
                    onChange = { on -> if (on) createPassword() else gate { passwords.clear(); refresh() } },
                    onChangePassword = { gate(::createPassword) },
                )
                Column(
                    Modifier.padding(top = 12.dp).fillMaxWidth().weight(1f).clip(PANEL_SHAPE)
                        .background(MaterialTheme.colorScheme.surface),
                ) {
                    PrimaryTabRow(selectedTabIndex = tab, containerColor = Color.Transparent) {
                        TAB_TITLES.forEachIndexed { index, title ->
                            Tab(selected = tab == index, onClick = { tab = index }, text = { Text(stringResource(title)) })
                        }
                    }
                    when (tab) {
                        0 -> AppsList(snapshot.apps, store, ::gate, onChange = ::refresh)
                        else -> LogList(snapshot.log, store, onChange = ::refresh)
                    }
                }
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

private fun readSnapshot(store: RootStore, passwords: PasswordStore): Snapshot {
    val log = store.readLog()
    return Snapshot(store.isEnabled(), passwords.isRequired(), AppRoster.build(store.readPolicy(), log), log)
}

/** A settings card: a round icon, a title with its summary, then the controls. */
@Composable
private fun SettingCard(icon: ImageVector, title: String, summary: String, modifier: Modifier = Modifier, controls: @Composable RowScope.() -> Unit) {
    Card(
        modifier.fillMaxWidth(),
        shape = PANEL_SHAPE,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundIcon(icon)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            controls()
        }
    }
}

@Composable
private fun RoundIcon(icon: ImageVector) {
    Box(
        Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun StateCard(isEnabled: Boolean, onChange: (Boolean) -> Unit) {
    val summary = if (isEnabled) R.string.root_on_summary else R.string.root_off_summary
    SettingCard(Icons.Filled.Warning, stringResource(R.string.root_access), stringResource(summary)) {
        Switch(checked = isEnabled, onCheckedChange = onChange)
    }
}

@Composable
private fun PasswordCard(isOn: Boolean, onChange: (Boolean) -> Unit, onChangePassword: () -> Unit) {
    val summary = if (isOn) R.string.password_option_on else R.string.password_option_off
    SettingCard(Icons.Filled.Lock, stringResource(R.string.password_option), stringResource(summary), Modifier.padding(top = 8.dp)) {
        if (isOn) TextButton(onChangePassword) { Text(stringResource(R.string.password_change)) }
        Switch(checked = isOn, onCheckedChange = onChange)
    }
}

/** A list row: an initial in a round badge, two lines of text, then the controls. */
@Composable
private fun ListRow(title: String, subtitle: String, controls: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                title.take(1).uppercase(),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        controls()
    }
}

@Composable
private fun AppsList(apps: List<AppRow>, store: RootStore, gate: (() -> Unit) -> Unit, onChange: () -> Unit) {
    if (apps.isEmpty()) return EmptyState(Icons.Filled.Info, R.string.apps_empty)
    val context = LocalContext.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 4.dp)) {
        items(apps, key = { it.uid }) { app ->
            ListRow(AppNames.find(context, app.uid), describeApp(app)) {
                app.grant?.let {
                    TextButton({ gate { store.removeGrant(app.uid); onChange() } }) { Text(stringResource(R.string.forget)) }
                }
                Switch(
                    checked = app.grant == Grant.ALLOW,
                    onCheckedChange = { on ->
                        gate {
                            store.setGrant(app.uid, if (on) Grant.ALLOW else Grant.DENY)
                            onChange()
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun describeApp(app: AppRow): String {
    val status = stringResource(GRANT_TEXTS.getValue(app.grant))
    val last = app.lastRequestMillis?.let { formatTime(it) }.orEmpty()
    return listOf(status, last).filter { it.isNotEmpty() }.joinToString(" · ")
}

private val GRANT_TEXTS = mapOf(
    Grant.ALLOW to R.string.status_allowed,
    Grant.DENY to R.string.status_denied,
    null to R.string.status_undecided,
)

@Composable
private fun LogList(log: List<RootLogEntry>, store: RootStore, onChange: () -> Unit) {
    if (log.isEmpty()) return EmptyState(Icons.Filled.Info, R.string.log_empty)
    val context = LocalContext.current
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.End) {
            TextButton({ store.clearLog(); onChange() }) {
                Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.clear_log))
            }
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 4.dp)) {
            items(log) { entry ->
                ListRow(
                    AppNames.find(context, entry.uid),
                    "${stringResource(OUTCOME_TEXTS.getValue(entry.outcome))} · ${formatTime(entry.timeMillis)} · ${entry.command}",
                )
            }
        }
    }
}

private val OUTCOME_TEXTS = mapOf(
    org.lineageos.pcroot.core.Outcome.ALLOWED to R.string.outcome_allowed,
    org.lineageos.pcroot.core.Outcome.DENIED to R.string.outcome_denied,
    org.lineageos.pcroot.core.Outcome.OFF to R.string.outcome_off,
    org.lineageos.pcroot.core.Outcome.NO_ANSWER to R.string.outcome_no_answer,
    org.lineageos.pcroot.core.Outcome.NO_MANAGER to R.string.outcome_no_manager,
)

@Composable
private fun EmptyState(icon: ImageVector, text: Int) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(72.dp))
        Spacer(Modifier.height(12.dp))
        Text(stringResource(text), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun formatTime(millis: Long): String =
    DateFormat.getMediumDateFormat(LocalContext.current).format(millis) + " " +
        DateFormat.getTimeFormat(LocalContext.current).format(millis)
