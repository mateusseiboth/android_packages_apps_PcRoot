package org.lineageos.pcroot.ui

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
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
import org.lineageos.pcroot.RootStore
import org.lineageos.pcroot.core.AppRoster
import org.lineageos.pcroot.core.AppRow
import org.lineageos.pcroot.core.Grant
import org.lineageos.pcroot.core.RootLogEntry

private const val REFRESH_MILLIS = 2000L

/** What the files hold right now; read off the main thread. */
private data class Snapshot(
    val isEnabled: Boolean,
    val apps: List<AppRow>,
    val log: List<RootLogEntry>,
)

private val EMPTY = Snapshot(false, emptyList(), emptyList())

private val TAB_TITLES = listOf(R.string.tab_apps, R.string.tab_log)

@Composable
fun RootScreen(store: RootStore) {
    var snapshot by remember { mutableStateOf(EMPTY) }
    var tab by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            snapshot = withContext(Dispatchers.IO) { readSnapshot(store) }
            delay(REFRESH_MILLIS)
        }
    }
    Scaffold { padding ->
        Column(Modifier.padding(padding).padding(horizontal = 16.dp).fillMaxSize()) {
            StateCard(snapshot.isEnabled) { on ->
                store.setEnabled(on)
                snapshot = snapshot.copy(isEnabled = on)
            }
            PrimaryTabRow(selectedTabIndex = tab, modifier = Modifier.padding(top = 12.dp)) {
                TAB_TITLES.forEachIndexed { index, title ->
                    Tab(selected = tab == index, onClick = { tab = index }, text = { Text(stringResource(title)) })
                }
            }
            when (tab) {
                0 -> AppsList(snapshot.apps, store, onChange = { snapshot = readSnapshot(store) })
                else -> LogList(snapshot.log, store, onChange = { snapshot = readSnapshot(store) })
            }
        }
    }
}

private fun readSnapshot(store: RootStore): Snapshot {
    val log = store.readLog()
    return Snapshot(store.isEnabled(), AppRoster.build(store.readPolicy(), log), log)
}

@Composable
private fun StateCard(isEnabled: Boolean, onChange: (Boolean) -> Unit) {
    Card(Modifier.fillMaxWidth().padding(top = 16.dp)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.root_access), style = MaterialTheme.typography.titleMedium)
                val summary = if (isEnabled) R.string.root_on_summary else R.string.root_off_summary
                Text(stringResource(summary), style = MaterialTheme.typography.bodyMedium)
            }
            Switch(checked = isEnabled, onCheckedChange = onChange)
        }
    }
}

@Composable
private fun AppsList(apps: List<AppRow>, store: RootStore, onChange: () -> Unit) {
    if (apps.isEmpty()) return EmptyText(R.string.apps_empty)
    val context = LocalContext.current
    LazyColumn(Modifier.fillMaxSize()) {
        items(apps, key = { it.uid }) { app ->
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(AppNames.find(context, app.uid), style = MaterialTheme.typography.titleSmall)
                    Text(describeApp(app), style = MaterialTheme.typography.bodySmall)
                }
                app.grant?.let {
                    TextButton({ store.removeGrant(app.uid); onChange() }) { Text(stringResource(R.string.forget)) }
                }
                Switch(
                    checked = app.grant == Grant.ALLOW,
                    onCheckedChange = { on ->
                        store.setGrant(app.uid, if (on) Grant.ALLOW else Grant.DENY)
                        onChange()
                    },
                )
            }
            HorizontalDivider()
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
    if (log.isEmpty()) return EmptyText(R.string.log_empty)
    val context = LocalContext.current
    Column(Modifier.fillMaxSize()) {
        TextButton({ store.clearLog(); onChange() }) { Text(stringResource(R.string.clear_log)) }
        LazyColumn(Modifier.fillMaxSize()) {
            items(log) { entry ->
                Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                    Text(
                        "${AppNames.find(context, entry.uid)} · ${stringResource(OUTCOME_TEXTS.getValue(entry.outcome))}",
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text("${formatTime(entry.timeMillis)} · ${entry.command}", style = MaterialTheme.typography.bodySmall)
                }
                HorizontalDivider()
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
private fun EmptyText(text: Int) {
    Text(stringResource(text), Modifier.padding(top = 24.dp), style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun formatTime(millis: Long): String =
    DateFormat.getMediumDateFormat(LocalContext.current).format(millis) + " " +
        DateFormat.getTimeFormat(LocalContext.current).format(millis)
