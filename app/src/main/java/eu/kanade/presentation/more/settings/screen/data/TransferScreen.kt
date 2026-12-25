package eu.kanade.presentation.more.settings.screen.data

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.more.settings.screen.SettingsDataScreen
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.transfer.TransferImporter
import eu.kanade.tachiyomi.data.transfer.TransferManifest
import eu.kanade.tachiyomi.data.transfer.TransferWorker
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.app.di.appGraph
import tachiyomi.core.common.storage.recursiveSize
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.LabeledCheckbox
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.util.collectAsState
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Exports everything to one file on the old phone, and imports it on the new one. */
class TransferScreen : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val viewModel = metroViewModel<TransferViewModel>()
        val state by viewModel.state.collectAsStateWithLifecycle()

        var includeDownloads by rememberSaveable { mutableStateOf(true) }

        val createFile = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/zip"),
        ) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            context.keepAccess(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            TransferWorker.startExport(context, uri, includeDownloads)
            context.toast("Exporting. Follow it in the notifications")
        }
        val chooseFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            context.keepAccess(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            viewModel.choose(uri)
        }

        val storagePref = remember { context.appGraph.storagePreferences.baseStorageDirectory }
        val storageLocation by storagePref.collectAsState()
        val chooseStorage = SettingsDataScreen.storageLocationPicker(storagePref)

        fun whenIdle(action: () -> Unit) {
            scope.launch {
                if (TransferWorker.isBusy(context)) {
                    context.toast("A backup, restore or move is already running")
                    return@launch
                }
                try {
                    action()
                } catch (_: ActivityNotFoundException) {
                    context.toast(MR.strings.file_picker_error)
                }
            }
        }

        Scaffold(
            topBar = { AppBar(title = "Move to new phone", navigateUp = navigator::pop, scrollBehavior = it) },
        ) { contentPadding ->
            Column(
                modifier = Modifier
                    .padding(contentPadding)
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(MaterialTheme.padding.medium),
                verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
            ) {
                Text("On the old phone", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Saves your library, history, pins, categories, settings, extensions and custom covers to one " +
                        "file. Source logins may be in it too, so don't share it.",
                )
                LabeledCheckbox(
                    label = "Include downloaded chapters" +
                        state.storageBytes?.let { " (${Formatter.formatFileSize(context, it)})" }.orEmpty(),
                    checked = includeDownloads,
                    onCheckedChange = { includeDownloads = it },
                )
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = {
                        val date = SimpleDateFormat("yyyy-MM-dd", Locale.ENGLISH).format(Date())
                        whenIdle { createFile.launch("mihon_move_$date.zip") }
                    },
                ) {
                    Text("Export")
                }

                HorizontalDivider(modifier = Modifier.padding(vertical = MaterialTheme.padding.medium))

                Text("On the new phone", style = MaterialTheme.typography.titleMedium)
                Text("Copy the file over any way you like, then choose it here.")
                OutlinedButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { whenIdle { chooseFile.launch(arrayOf("*/*")) } },
                ) {
                    Text("Choose file")
                }

                state.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }

                val uri = state.uri
                val manifest = state.manifest
                if (uri != null && manifest != null) {
                    Text(manifest.describe(context))

                    if (manifest.includesDownloads && storageLocation == storagePref.defaultValue()) {
                        Text("The downloads need a storage folder on this phone first.")
                        Button(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { whenIdle { chooseStorage.launch(null) } },
                        ) {
                            Text("Choose storage folder")
                        }
                    } else {
                        Button(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                whenIdle {
                                    TransferWorker.startImport(context, uri)
                                    context.toast("Importing. Follow it in the notifications")
                                    navigator.pop()
                                }
                            },
                        ) {
                            Text("Import")
                        }
                    }
                }
            }
        }
    }

    private fun Context.keepAccess(uri: Uri, flags: Int) {
        try {
            contentResolver.takePersistableUriPermission(uri, flags)
        } catch (e: SecurityException) {
            // Not every file picker offers it, and access lasts while the app is open anyway
            logcat(LogPriority.WARN, e)
        }
    }

    private fun TransferManifest.describe(context: Context): String = buildString {
        append("Exported ${DateFormat.getDateTimeInstance().format(Date(createdAt))}: ")
        append("$libraryCount library entries, $extensionCount extensions, ${covers.size} custom covers")
        append(
            if (includesDownloads) {
                " and ${Formatter.formatFileSize(context, storageBytes)} of downloads."
            } else {
                ". Downloads aren't included."
            },
        )
    }
}

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class TransferViewModel(
    private val importer: TransferImporter,
    private val storageManager: StorageManager,
) : ViewModel() {

    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val bytes = listOfNotNull(
                storageManager.getDownloadsDirectory(),
                storageManager.getLocalSourceDirectory(),
            )
                .sumOf { it.recursiveSize() }
            mutableState.update { it.copy(storageBytes = bytes) }
        }
    }

    fun choose(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val manifest = importer.readManifest(uri)
                mutableState.update { it.copy(uri = uri, manifest = manifest, error = null) }
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e)
                mutableState.update {
                    it.copy(uri = null, manifest = null, error = "Can't use this file: ${e.message}")
                }
            }
        }
    }

    @Immutable
    data class State(
        val storageBytes: Long? = null,
        val uri: Uri? = null,
        val manifest: TransferManifest? = null,
        val error: String? = null,
    )
}
