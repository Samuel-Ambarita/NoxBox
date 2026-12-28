package com.noxbox.vault

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.noxbox.vault.NoxVaultEngine.AccountMode
import com.noxbox.vault.NoxVaultEngine.CloneProfile
import com.noxbox.vault.NoxVaultEngine.TargetGame
import com.noxbox.vault.NoxVaultEngine.VaultEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun NoxBoxScreen(
    engine: NoxVaultEngine,
    onSyncGameVersion: (TargetGame) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var selectedGame by remember { mutableStateOf(TargetGame.COC) }
    var bottomTab by remember { mutableStateOf(0) } // 0: SC ID, 1: Token, 2: Clones
    var currentPath by remember { mutableStateOf("") }
    var searchQuery by remember { mutableStateOf("") }
    var globalFilterMode by remember { mutableStateOf<AccountMode?>(null) }

    var entries by remember { mutableStateOf<List<VaultEntry>>(emptyList()) }
    var clones by remember { mutableStateOf<List<CloneProfile>>(emptyList()) }
    var targetSwitchCloneId by remember { mutableStateOf(0) }
    var stats by remember { mutableStateOf(NoxVaultEngine.VaultStats(0, 0, 0, 0)) }
    var updateAvailable by remember { mutableStateOf(false) }
    var isBusy by remember { mutableStateOf(false) }

    // Multi-select checklist state
    var isSelectionMode by remember { mutableStateOf(false) }
    var selectedPaths by remember { mutableStateOf<Set<String>>(emptySet()) }

    // Dialog / Sheet / Menu states
    var showTopMenu by remember { mutableStateOf(false) }
    var actionTarget by remember { mutableStateOf<VaultEntry?>(null) }
    var folderActionTarget by remember { mutableStateOf<VaultEntry?>(null) }
    var showCaptureDialog by remember { mutableStateOf(false) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var showImportCsvDialog by remember { mutableStateOf(false) }
    var launchConfirmEntry by remember { mutableStateOf<Pair<VaultEntry, Int>?>(null) }
    var editTarget by remember { mutableStateOf<VaultEntry?>(null) }
    var decryptTarget by remember { mutableStateOf<VaultEntry?>(null) }
    var encryptTarget by remember { mutableStateOf<VaultEntry?>(null) }
    var renameFolderTarget by remember { mutableStateOf<VaultEntry?>(null) }
    var moveTargets by remember { mutableStateOf<List<VaultEntry>>(emptyList()) }
    var deleteConfirmEntries by remember { mutableStateOf<List<VaultEntry>>(emptyList()) }
    var editCloneTarget by remember { mutableStateOf<CloneProfile?>(null) }
    var deleteCloneTarget by remember { mutableStateOf<CloneProfile?>(null) }
    var recoveryInfoTarget by remember { mutableStateOf<VaultEntry?>(null) }

    fun refreshAll() {
        engine.syncTagsFromActiveClones(selectedGame)
        clones = engine.getClones(selectedGame)
        stats = engine.getStats(selectedGame)
        updateAvailable = engine.needsVersionSync(selectedGame)
        entries = if (searchQuery.isNotBlank()) {
            engine.globalSearch(selectedGame, searchQuery, globalFilterMode)
        } else {
            val mode = if (bottomTab == 0) AccountMode.SC_ID else AccountMode.TOKEN
            engine.listEntries(selectedGame, mode, currentPath)
        }
    }

    val zipImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                isBusy = true
                val res = withContext(Dispatchers.IO) { engine.importVaultZip(selectedGame, uri) }
                isBusy = false
                res.onSuccess { count ->
                    refreshAll()
                    Toast.makeText(context, "Berhasil impor $count akun dari backup ZIP!", Toast.LENGTH_LONG).show()
                }.onFailure {
                    Toast.makeText(context, "Gagal impor ZIP: ${it.message}", Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    val csvFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val pwd = engine.getDefaultVaultPassword()
            if (pwd.isBlank()) {
                Toast.makeText(context, "Isi & simpan dulu 1 password default lewat Import CSV atau Capture.", Toast.LENGTH_LONG).show()
            } else {
                scope.launch {
                    isBusy = true
                    val res = withContext(Dispatchers.IO) {
                        engine.importTokenCsvFromUri(selectedGame, currentPath, uri, pwd, true)
                    }
                    isBusy = false
                    res.onSuccess { count ->
                        refreshAll()
                        Toast.makeText(context, "$count akun CSV berhasil diimpor!", Toast.LENGTH_LONG).show()
                    }.onFailure {
                        Toast.makeText(context, "Gagal impor CSV: ${it.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, selectedGame, bottomTab, currentPath, searchQuery, globalFilterMode) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshAll()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(selectedGame, bottomTab, currentPath, searchQuery, globalFilterMode) {
        isSelectionMode = false
        selectedPaths = emptySet()
        refreshAll()
    }

    Scaffold(
        modifier = Modifier.systemBarsPadding().imePadding(),
        topBar = {
            Column {
                if (isSelectionMode) {
                    TopAppBar(
                        title = { Text("${selectedPaths.size} dipilih") },
                        navigationIcon = {
                            IconButton(onClick = {
                                isSelectionMode = false
                                selectedPaths = emptySet()
                            }) {
                                Icon(Icons.Default.Close, contentDescription = "Batal Pilih")
                            }
                        },
                        actions = {
                            val accountEntries = entries.filter { !it.isDirectory }
                            IconButton(onClick = {
                                selectedPaths = if (selectedPaths.size == accountEntries.size) {
                                    emptySet()
                                } else {
                                    accountEntries.map { it.relativePath }.toSet()
                                }
                            }) {
                                Icon(Icons.Default.SelectAll, contentDescription = "Pilih Semua")
                            }
                            if (selectedPaths.isNotEmpty()) {
                                IconButton(onClick = {
                                    moveTargets = entries.filter { !it.isDirectory && it.relativePath in selectedPaths }
                                }) {
                                    Icon(Icons.Default.DriveFileMove, contentDescription = "Pindah ke Folder")
                                }
                                IconButton(onClick = {
                                    deleteConfirmEntries = entries.filter { !it.isDirectory && it.relativePath in selectedPaths }
                                }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Hapus Terpilih")
                                }
                            }
                        }
                    )
                } else {
                    TopAppBar(
                        title = {
                            Column {
                                Text("NoxBox • ${selectedGame.label}", fontWeight = FontWeight.Bold)
                                Text(
                                    "${stats.totalAccounts} Akun • ${stats.scidCount} SC ID • ${stats.tokenCount} Token • ${stats.activeCloneCount} Clone Aktif",
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        },
                        actions = {
                            if (bottomTab in 0..1 && entries.any { !it.isDirectory }) {
                                IconButton(onClick = { isSelectionMode = true }) {
                                    Icon(Icons.Default.Checklist, contentDescription = "Checklist Pindah/Hapus")
                                }
                            }
                            TextButton(onClick = {
                                selectedGame = if (selectedGame == TargetGame.COC) TargetGame.HAYDAY else TargetGame.COC
                                currentPath = ""
                                searchQuery = ""
                            }) {
                                Text(if (selectedGame == TargetGame.COC) "Hay Day" else "CoC")
                            }
                            Box {
                                IconButton(onClick = { showTopMenu = true }) {
                                    Icon(Icons.Default.MoreVert, contentDescription = "Menu Ekspor & Impor")
                                }
                                DropdownMenu(
                                    expanded = showTopMenu,
                                    onDismissRequest = { showTopMenu = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Ekspor Backup Vault (.zip)") },
                                        leadingIcon = { Icon(Icons.Default.Download, contentDescription = null) },
                                        onClick = {
                                            showTopMenu = false
                                            scope.launch {
                                                isBusy = true
                                                val res = withContext(Dispatchers.IO) { engine.exportVaultZip(selectedGame) }
                                                isBusy = false
                                                res.onSuccess { file ->
                                                    Toast.makeText(context, "Backup disimpan di Download/${file.name}", Toast.LENGTH_LONG).show()
                                                }.onFailure {
                                                    Toast.makeText(context, "Gagal ekspor: ${it.message}", Toast.LENGTH_LONG).show()
                                                }
                                            }
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Ekspor Daftar Akun (.csv)") },
                                        leadingIcon = { Icon(Icons.Default.Description, contentDescription = null) },
                                        onClick = {
                                            showTopMenu = false
                                            scope.launch {
                                                isBusy = true
                                                val res = withContext(Dispatchers.IO) { engine.exportAccountsCsv(selectedGame) }
                                                isBusy = false
                                                res.onSuccess { file ->
                                                    Toast.makeText(context, "CSV disimpan di Download/${file.name}", Toast.LENGTH_LONG).show()
                                                }.onFailure {
                                                    Toast.makeText(context, "Gagal ekspor CSV: ${it.message}", Toast.LENGTH_LONG).show()
                                                }
                                            }
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Impor Backup Vault (.zip)") },
                                        leadingIcon = { Icon(Icons.Default.UploadFile, contentDescription = null) },
                                        onClick = {
                                            showTopMenu = false
                                            zipImportLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Impor Token CSV (Tempel Teks)") },
                                        leadingIcon = { Icon(Icons.Default.TableChart, contentDescription = null) },
                                        onClick = {
                                            showTopMenu = false
                                            bottomTab = 1
                                            showImportCsvDialog = true
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Impor Token CSV (Pilih File)") },
                                        leadingIcon = { Icon(Icons.Default.FolderOpen, contentDescription = null) },
                                        onClick = {
                                            showTopMenu = false
                                            bottomTab = 1
                                            csvFileLauncher.launch(arrayOf("text/csv", "text/comma-separated-values", "text/plain", "*/*"))
                                        }
                                    )
                                }
                            }
                        }
                    )
                }

                if (isBusy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                if (updateAvailable) {
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                        shape = MaterialTheme.shapes.small,
                        onClick = {
                            scope.launch {
                                isBusy = true
                                withContext(Dispatchers.IO) { onSyncGameVersion(selectedGame) }
                                isBusy = false
                                refreshAll()
                            }
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.SystemUpdate, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                "Update ${selectedGame.label} tersedia! Tap untuk sinkronkan ke Clone.",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }

                if (bottomTab in 0..1) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                        placeholder = { Text("Cari nama, #tagar, folder, atau Clone...") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        trailingIcon = {
                            if (searchQuery.isNotBlank()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Default.Close, contentDescription = "Hapus")
                                }
                            }
                        },
                        singleLine = true
                    )

                    if (clones.isNotEmpty()) {
                        LazyRow(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            item {
                                Text(
                                    "Target:",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            items(clones, key = { it.userId }) { clone ->
                                FilterChip(
                                    selected = targetSwitchCloneId == clone.userId,
                                    onClick = { targetSwitchCloneId = clone.userId },
                                    label = { Text("C${clone.userId}") }
                                )
                            }
                        }
                    }

                    if (searchQuery.isNotBlank()) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            FilterChip(
                                selected = globalFilterMode == null,
                                onClick = { globalFilterMode = null },
                                label = { Text("Semua") }
                            )
                            FilterChip(
                                selected = globalFilterMode == AccountMode.SC_ID,
                                onClick = { globalFilterMode = AccountMode.SC_ID },
                                label = { Text("SC ID") }
                            )
                            FilterChip(
                                selected = globalFilterMode == AccountMode.TOKEN,
                                onClick = { globalFilterMode = AccountMode.TOKEN },
                                label = { Text("Token") }
                            )
                        }
                    } else if (currentPath.isNotBlank()) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(
                                onClick = { currentPath = currentPath.substringBeforeLast("/", "") },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(Icons.Default.ArrowBack, contentDescription = "Kembali")
                            }
                            Text(
                                currentPath.replace("/", " > "),
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = bottomTab == 0,
                    onClick = { bottomTab = 0; currentPath = "" },
                    icon = { Icon(Icons.Default.VerifiedUser, contentDescription = null) },
                    label = { Text("SC ID") }
                )
                NavigationBarItem(
                    selected = bottomTab == 1,
                    onClick = { bottomTab = 1; currentPath = "" },
                    icon = { Icon(Icons.Default.Key, contentDescription = null) },
                    label = { Text("Token") }
                )
                NavigationBarItem(
                    selected = bottomTab == 2,
                    onClick = { bottomTab = 2 },
                    icon = { Icon(Icons.Default.Devices, contentDescription = null) },
                    label = { Text("Clones") }
                )
            }
        },
        floatingActionButton = {
            if (bottomTab in 0..1 && searchQuery.isBlank() && !isSelectionMode) {
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SmallFloatingActionButton(onClick = { showNewFolderDialog = true }) {
                        Icon(Icons.Default.CreateNewFolder, contentDescription = "Folder Baru")
                    }
                    ExtendedFloatingActionButton(
                        onClick = { showCaptureDialog = true },
                        icon = { Icon(Icons.Default.Save, contentDescription = null) },
                        text = { Text("Capture C$targetSwitchCloneId") }
                    )
                }
            }
        }
    ) { padding ->
        if (bottomTab == 2) {
            LazyColumn(
                modifier = Modifier.padding(padding).fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item {
                    OutlinedButton(
                        enabled = !isBusy,
                        onClick = {
                            scope.launch {
                                isBusy = true
                                withContext(Dispatchers.IO) { engine.addNewClone(selectedGame) }
                                isBusy = false
                                refreshAll()
                            }
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Tambah Clone Baru")
                    }
                }
                items(clones, key = { it.userId }) { clone ->
                    var cloneMenuExpanded by remember(clone.userId) { mutableStateOf(false) }
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier.padding(14.dp).fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(clone.displayName, fontWeight = FontWeight.Bold)
                                val activeText = if (clone.activeAccountName.isBlank()) {
                                    "Kosong / Siap dipakai"
                                } else {
                                    "Aktif: ${clone.activeAccountName} ${clone.activePlayerTag}".trim()
                                }
                                Text(activeText, style = MaterialTheme.typography.bodySmall)
                            }
                            FilledTonalButton(
                                enabled = !isBusy,
                                onClick = {
                                    scope.launch {
                                        isBusy = true
                                        val res = withContext(Dispatchers.IO) {
                                            engine.launchClone(selectedGame, clone.userId)
                                        }
                                        isBusy = false
                                        res.onFailure {
                                            Toast.makeText(context, it.message ?: "Gagal membuka Clone", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Buka")
                            }
                            Box {
                                IconButton(onClick = { cloneMenuExpanded = true }) {
                                    Icon(Icons.Default.MoreVert, contentDescription = "Opsi Clone")
                                }
                                DropdownMenu(
                                    expanded = cloneMenuExpanded,
                                    onDismissRequest = { cloneMenuExpanded = false }
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Edit Nama Clone") },
                                        leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) },
                                        onClick = {
                                            cloneMenuExpanded = false
                                            editCloneTarget = clone
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Clean (Bersihkan Sesi)") },
                                        leadingIcon = { Icon(Icons.Default.CleaningServices, contentDescription = null) },
                                        onClick = {
                                            cloneMenuExpanded = false
                                            engine.cleanClone(selectedGame, clone.userId)
                                            refreshAll()
                                            Toast.makeText(context, "${clone.displayName} dibersihkan", Toast.LENGTH_SHORT).show()
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Buat Akun Baru (Clean & Buka)") },
                                        leadingIcon = { Icon(Icons.Default.PersonAdd, contentDescription = null) },
                                        onClick = {
                                            cloneMenuExpanded = false
                                            scope.launch {
                                                isBusy = true
                                                val res = withContext(Dispatchers.IO) {
                                                    engine.cleanClone(selectedGame, clone.userId)
                                                    engine.launchClone(selectedGame, clone.userId)
                                                }
                                                isBusy = false
                                                refreshAll()
                                                res.onFailure {
                                                    Toast.makeText(context, it.message ?: "Gagal membuka Clone", Toast.LENGTH_LONG).show()
                                                }
                                            }
                                        }
                                    )
                                    if (clone.userId > 0) {
                                        DropdownMenuItem(
                                            text = { Text("Hapus Clone") },
                                            leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null) },
                                            onClick = {
                                                cloneMenuExpanded = false
                                                deleteCloneTarget = clone
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.padding(padding).fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(entries, key = { "${it.mode.dirName}_${it.relativePath}" }) { item ->
                    val isChecked = item.relativePath in selectedPaths
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                onClick = {
                                    if (isSelectionMode) {
                                        if (!item.isDirectory) {
                                            selectedPaths = if (isChecked) selectedPaths - item.relativePath else selectedPaths + item.relativePath
                                        }
                                    } else {
                                        if (item.isDirectory) {
                                            currentPath = item.relativePath
                                        } else {
                                            val defaultClone = if (clones.any { it.userId == targetSwitchCloneId }) targetSwitchCloneId else 0
                                            val savedPwd = if (item.isEncrypted) engine.getRememberedPassword(selectedGame, item.mode, item.relativePath) else ""
                                            if (!item.isEncrypted || savedPwd != null) {
                                                scope.launch {
                                                    isBusy = true
                                                    val res = withContext(Dispatchers.IO) {
                                                        engine.switchAndLaunch(selectedGame, item.mode, item.relativePath, defaultClone, savedPwd.orEmpty(), false)
                                                    }
                                                    isBusy = false
                                                    res.onSuccess { refreshAll() }
                                                        .onFailure { Toast.makeText(context, "Gagal: ${it.message}", Toast.LENGTH_LONG).show() }
                                                }
                                            } else {
                                                launchConfirmEntry = Pair(item, defaultClone)
                                            }
                                        }
                                    }
                                },
                                onLongClick = {
                                    if (item.isDirectory) {
                                        folderActionTarget = item
                                    } else {
                                        actionTarget = item
                                    }
                                }
                            )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp).fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (isSelectionMode && !item.isDirectory) {
                                Checkbox(
                                    checked = isChecked,
                                    onCheckedChange = { checked ->
                                        selectedPaths = if (checked) selectedPaths + item.relativePath else selectedPaths - item.relativePath
                                    }
                                )
                            } else {
                                Icon(
                                    imageVector = if (item.isDirectory) Icons.Default.Folder else Icons.Default.Person,
                                    contentDescription = null
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    item.name,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val sub = if (item.isDirectory) {
                                    "${item.childCount} akun"
                                } else {
                                    val playedLabel = if (item.lastPlayedAt > 0L) {
                                        val mins = (System.currentTimeMillis() - item.lastPlayedAt) / 60000L
                                        when {
                                            mins < 1L -> "Baru saja"
                                            mins < 60L -> "${mins}m lalu"
                                            mins < 1440L -> "${mins / 60L}j lalu"
                                            else -> "${mins / 1440L}h lalu"
                                        }
                                    } else ""
                                    listOf(
                                        if (searchQuery.isNotBlank()) "[${item.mode.label}]" else "",
                                        if (item.isEncrypted) "🔒" else "",
                                        item.playerTag,
                                        playedLabel,
                                        item.note
                                    ).filter { it.isNotBlank() }.joinToString(" • ")
                                }
                                if (sub.isNotBlank()) {
                                    Text(
                                        sub,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                            if (item.activeOnCloneIds.isNotEmpty() && !isSelectionMode) {
                                AssistChip(
                                    onClick = {},
                                    label = { Text("C${item.activeOnCloneIds.joinToString(",")}") }
                                )
                            }
                            if (!isSelectionMode) {
                                if (item.isDirectory) {
                                    IconButton(onClick = { folderActionTarget = item }) {
                                        Icon(Icons.Default.MoreVert, contentDescription = "Opsi Folder")
                                    }
                                } else {
                                    IconButton(onClick = {
                                        val defaultClone = if (clones.any { it.userId == targetSwitchCloneId }) targetSwitchCloneId else 0
                                        val savedPwd = if (item.isEncrypted) engine.getRememberedPassword(selectedGame, item.mode, item.relativePath) else ""
                                        if (!item.isEncrypted || savedPwd != null) {
                                            scope.launch {
                                                isBusy = true
                                                val res = withContext(Dispatchers.IO) {
                                                    engine.switchAndLaunch(selectedGame, item.mode, item.relativePath, defaultClone, savedPwd.orEmpty(), false)
                                                }
                                                isBusy = false
                                                res.onSuccess { refreshAll() }
                                                    .onFailure { Toast.makeText(context, "Gagal: ${it.message}", Toast.LENGTH_LONG).show() }
                                            }
                                        } else {
                                            launchConfirmEntry = Pair(item, defaultClone)
                                        }
                                    }) {
                                        Icon(Icons.Default.PlayArrow, contentDescription = "Mainkan")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Bottom Sheet Long-Press untuk Akun (Run di Clone X, Checklist, Salin Tagar, Pindah Folder, Edit, Hapus)
    actionTarget?.let { entry ->
        ModalBottomSheet(onDismissRequest = { actionTarget = null }) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${entry.name} ${entry.playerTag}".trim(), fontWeight = FontWeight.Bold)
                Text("Jalankan di Clone:", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    clones.forEach { clone ->
                        FilledTonalButton(onClick = {
                            actionTarget = null
                            val savedPwd = if (entry.isEncrypted) engine.getRememberedPassword(selectedGame, entry.mode, entry.relativePath) else ""
                            if (!entry.isEncrypted || savedPwd != null) {
                                scope.launch {
                                    isBusy = true
                                    val res = withContext(Dispatchers.IO) {
                                        engine.switchAndLaunch(selectedGame, entry.mode, entry.relativePath, clone.userId, savedPwd.orEmpty(), false)
                                    }
                                    isBusy = false
                                    res.onSuccess { refreshAll() }
                                        .onFailure { Toast.makeText(context, "Gagal: ${it.message}", Toast.LENGTH_LONG).show() }
                                }
                            } else {
                                launchConfirmEntry = Pair(entry, clone.userId)
                            }
                        }) {
                            Text("C${clone.userId}")
                        }
                    }
                }
                ListItem(
                    headlineContent = { Text("Pilih Banyak (Checklist)") },
                    leadingContent = { Icon(Icons.Default.Checklist, contentDescription = null) },
                    modifier = Modifier.combinedClickable(onClick = {
                        isSelectionMode = true
                        selectedPaths = setOf(entry.relativePath)
                        actionTarget = null
                    })
                )
                ListItem(
                    headlineContent = {
                        Text(if (entry.playerTag.isNotBlank()) "Salin Tagar (${entry.playerTag})" else "Isi Tagar (belum ada #Tagar)")
                    },
                    leadingContent = {
                        Icon(
                            if (entry.playerTag.isNotBlank()) Icons.Default.ContentCopy else Icons.Default.Tag,
                            contentDescription = null
                        )
                    },
                    modifier = Modifier.combinedClickable(onClick = {
                        if (entry.playerTag.isNotBlank()) {
                            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cb.setPrimaryClip(ClipData.newPlainText("Player Tag", entry.playerTag))
                            Toast.makeText(context, "Tagar ${entry.playerTag} disalin", Toast.LENGTH_SHORT).show()
                            actionTarget = null
                        } else {
                            editTarget = entry
                            actionTarget = null
                        }
                    })
                )
                ListItem(
                    headlineContent = { Text("Pindah ke Folder") },
                    leadingContent = { Icon(Icons.Default.DriveFileMove, contentDescription = null) },
                    modifier = Modifier.combinedClickable(onClick = {
                        moveTargets = listOf(entry)
                        actionTarget = null
                    })
                )
                if (entry.isEncrypted) {
                    ListItem(
                        headlineContent = { Text("Hapus Password (Dekripsi Permanen)") },
                        leadingContent = { Icon(Icons.Default.LockOpen, contentDescription = null) },
                        modifier = Modifier.combinedClickable(onClick = {
                            decryptTarget = entry
                            actionTarget = null
                        })
                    )
                } else {
                    ListItem(
                        headlineContent = { Text("Pasang Password (Enkripsi)") },
                        leadingContent = { Icon(Icons.Default.Lock, contentDescription = null) },
                        modifier = Modifier.combinedClickable(onClick = {
                            encryptTarget = entry
                            actionTarget = null
                        })
                    )
                }
                ListItem(
                    headlineContent = { Text("Info Perangkat & Pemulihan") },
                    leadingContent = { Icon(Icons.Default.Info, contentDescription = null) },
                    modifier = Modifier.combinedClickable(onClick = {
                        recoveryInfoTarget = entry
                        actionTarget = null
                    })
                )
                ListItem(
                    headlineContent = { Text("Rename / Edit Tagar & Catatan") },
                    leadingContent = { Icon(Icons.Default.Edit, contentDescription = null) },
                    modifier = Modifier.combinedClickable(onClick = {
                        editTarget = entry
                        actionTarget = null
                    })
                )
                ListItem(
                    headlineContent = { Text("Hapus Akun") },
                    leadingContent = { Icon(Icons.Default.Delete, contentDescription = null) },
                    modifier = Modifier.combinedClickable(onClick = {
                        deleteConfirmEntries = listOf(entry)
                        actionTarget = null
                    })
                )
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    // Bottom Sheet Opsi Folder (Rename & Hapus Folder)
    folderActionTarget?.let { folder ->
        ModalBottomSheet(onDismissRequest = { folderActionTarget = null }) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Folder: ${folder.name}", fontWeight = FontWeight.Bold)
                ListItem(
                    headlineContent = { Text("Rename Folder") },
                    leadingContent = { Icon(Icons.Default.Edit, contentDescription = null) },
                    modifier = Modifier.combinedClickable(onClick = {
                        renameFolderTarget = folder
                        folderActionTarget = null
                    })
                )
                ListItem(
                    headlineContent = { Text("Hapus Folder (${folder.childCount} akun di dalamnya)") },
                    leadingContent = { Icon(Icons.Default.Delete, contentDescription = null) },
                    modifier = Modifier.combinedClickable(onClick = {
                        deleteConfirmEntries = listOf(folder)
                        folderActionTarget = null
                    })
                )
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    // Dialog Masukkan Password saat Switch & Launch
    launchConfirmEntry?.let { (entry, targetCloneId) ->
        val remembered = remember(entry.relativePath) {
            engine.getRememberedPassword(selectedGame, entry.mode, entry.relativePath)
                ?: engine.getDefaultVaultPassword()
        }
        var pwd by remember(entry.relativePath) { mutableStateOf(remembered) }
        var rememberCheck by remember { mutableStateOf(true) }

        AlertDialog(
            onDismissRequest = { launchConfirmEntry = null },
            title = { Text("Buka ${entry.name} di Clone $targetCloneId") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PasswordField(value = pwd, onValueChange = { pwd = it }, label = "Password Enkripsi Akun")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = rememberCheck, onCheckedChange = { rememberCheck = it })
                        Text("Ingat password di HP ini")
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !isBusy,
                    onClick = {
                        scope.launch {
                            isBusy = true
                            val res = withContext(Dispatchers.IO) {
                                engine.switchAndLaunch(selectedGame, entry.mode, entry.relativePath, targetCloneId, pwd, rememberCheck)
                            }
                            isBusy = false
                            res.onSuccess { launchConfirmEntry = null; refreshAll() }
                                .onFailure { Toast.makeText(context, "Password salah / gagal: ${it.message}", Toast.LENGTH_LONG).show() }
                        }
                    }
                ) { Text("Switch & Launch") }
            },
            dismissButton = {
                TextButton(onClick = { launchConfirmEntry = null }) { Text("Batal") }
            }
        )
    }

    // Dialog Capture dari Clone terpilih (auto-deteksi tagar, nama/email SCID, & default password)
    if (showCaptureDialog) {
        val mode = if (bottomTab == 0) AccountMode.SC_ID else AccountMode.TOKEN
        val captureCloneId = if (clones.any { it.userId == targetSwitchCloneId }) targetSwitchCloneId else 0
        val hint = remember(selectedGame, mode, captureCloneId) { engine.readActiveHintFromClone0(selectedGame, captureCloneId) }
        val dupCheck = remember(hint.playerTag) { engine.checkDuplicateInVault(selectedGame, hint.playerTag) }
        val defaultPwd = remember { engine.getDefaultVaultPassword() }

        var accName by remember { mutableStateOf(hint.suggestedName) }
        var tagInput by remember { mutableStateOf(hint.playerTag) }
        var noteInput by remember { mutableStateOf("") }
        var pwdInput by remember { mutableStateOf(defaultPwd) }
        var rememberPwd by remember { mutableStateOf(true) }

        AlertDialog(
            onDismissRequest = { showCaptureDialog = false },
            title = { Text("Capture Sesi Clone $captureCloneId (${mode.label})") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!hint.hasSession) {
                        Text(
                            "Belum ada sesi login di Clone $captureCloneId. Tap 'Buka Clone $captureCloneId' dulu, login akunmu, lalu kembali ke sini.",
                            color = MaterialTheme.colorScheme.tertiary,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (dupCheck.exists) {
                        Text(
                            "Peringatan: Tagar ${hint.playerTag} sudah ada di ${dupCheck.existingName} (${dupCheck.existingPath})",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    OutlinedTextField(value = accName, onValueChange = { accName = it }, label = { Text("Nama Akun") }, singleLine = true)
                    OutlinedTextField(value = tagInput, onValueChange = { tagInput = it }, label = { Text("Tagar (#...)") }, singleLine = true)
                    OutlinedTextField(value = noteInput, onValueChange = { noteInput = it }, label = { Text("Catatan (opsional)") }, singleLine = true)
                    PasswordField(value = pwdInput, onValueChange = { pwdInput = it }, label = "Password Enkripsi (opsional)")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = rememberPwd, onCheckedChange = { rememberPwd = it })
                        Text("Ingat & jadikan password default")
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!hint.hasSession) {
                        TextButton(onClick = {
                            showCaptureDialog = false
                            scope.launch {
                                isBusy = true
                                val res = withContext(Dispatchers.IO) { engine.launchClone(selectedGame, captureCloneId) }
                                isBusy = false
                                res.onFailure { Toast.makeText(context, it.message ?: "Gagal membuka Clone $captureCloneId", Toast.LENGTH_LONG).show() }
                            }
                        }) { Text("Buka Clone $captureCloneId") }
                    }
                    TextButton(onClick = {
                        engine.captureFromClone0(selectedGame, mode, currentPath, accName, tagInput, noteInput, pwdInput, rememberPwd, captureCloneId)
                            .onSuccess {
                                showCaptureDialog = false
                                refreshAll()
                                Toast.makeText(context, "Tersimpan & terenkripsi!", Toast.LENGTH_SHORT).show()
                            }
                            .onFailure { Toast.makeText(context, "Gagal: ${it.message}", Toast.LENGTH_LONG).show() }
                    }) { Text("Simpan") }
                }
            },
            dismissButton = { TextButton(onClick = { showCaptureDialog = false }) { Text("Batal") } }
        )
    }

    // Dialog Import CSV (ListFarmToken.csv: Name,ID,PassToken)
    if (showImportCsvDialog) {
        var csvText by remember { mutableStateOf("") }
        var pwdInput by remember { mutableStateOf(engine.getDefaultVaultPassword()) }
        var rememberPwd by remember { mutableStateOf(true) }

        AlertDialog(
            onDismissRequest = { showImportCsvDialog = false },
            title = { Text("Import ListFarmToken.csv") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Tempel isi CSV format: Name,ID,PassToken", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = csvText,
                        onValueChange = { csvText = it },
                        label = { Text("Isi CSV") },
                        minLines = 4,
                        maxLines = 8
                    )
                    PasswordField(value = pwdInput, onValueChange = { pwdInput = it }, label = "Password Enkripsi (opsional)")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = rememberPwd, onCheckedChange = { rememberPwd = it })
                        Text("Ingat password di HP ini")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    engine.importTokenCsv(selectedGame, currentPath, csvText, pwdInput, rememberPwd)
                        .onSuccess { count ->
                            showImportCsvDialog = false
                            refreshAll()
                            Toast.makeText(context, "$count akun berhasil diimpor!", Toast.LENGTH_SHORT).show()
                        }
                        .onFailure { Toast.makeText(context, "Gagal: ${it.message}", Toast.LENGTH_LONG).show() }
                }) { Text("Import") }
            },
            dismissButton = { TextButton(onClick = { showImportCsvDialog = false }) { Text("Batal") } }
        )
    }

    // Dialog Pindah Folder (Single & Multi-Select)
    if (moveTargets.isNotEmpty()) {
        val sampleMode = moveTargets.first().mode
        val folders = remember(selectedGame, sampleMode) {
            engine.listAllFolders(selectedGame, sampleMode)
        }
        val titleText = if (moveTargets.size == 1) {
            "Pindah '${moveTargets.first().name}' ke..."
        } else {
            "Pindah ${moveTargets.size} akun ke..."
        }
        AlertDialog(
            onDismissRequest = { moveTargets = emptyList() },
            title = { Text(titleText) },
            text = {
                LazyColumn(modifier = Modifier.heightIn(max = 260.dp)) {
                    items(folders) { folder ->
                        val label = if (folder.isBlank()) "Root (Utama)" else folder.replace("/", " > ")
                        ListItem(
                            headlineContent = { Text(label) },
                            leadingContent = { Icon(Icons.Default.Folder, contentDescription = null) },
                            modifier = Modifier.combinedClickable(onClick = {
                                var moved = 0
                                var lastErr: String? = null
                                moveTargets.forEach { target ->
                                    engine.moveAccount(selectedGame, target.mode, target.relativePath, folder)
                                        .onSuccess { moved++ }
                                        .onFailure { lastErr = it.message }
                                }
                                moveTargets = emptyList()
                                isSelectionMode = false
                                selectedPaths = emptySet()
                                refreshAll()
                                val msg = if (moved > 0) "$moved akun dipindahkan ke $label" else (lastErr ?: "Gagal memindahkan")
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            })
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { moveTargets = emptyList() }) { Text("Tutup") } }
        )
    }

    // Dialog Rename Folder
    renameFolderTarget?.let { folder ->
        var newFolderName by remember { mutableStateOf(folder.name) }
        AlertDialog(
            onDismissRequest = { renameFolderTarget = null },
            title = { Text("Rename Folder") },
            text = {
                OutlinedTextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it },
                    label = { Text("Nama Folder Baru") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    engine.renameFolder(selectedGame, folder.mode, folder.relativePath, newFolderName)
                        .onSuccess {
                            renameFolderTarget = null
                            refreshAll()
                            Toast.makeText(context, "Nama folder diubah", Toast.LENGTH_SHORT).show()
                        }
                        .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
                }) { Text("Simpan") }
            },
            dismissButton = { TextButton(onClick = { renameFolderTarget = null }) { Text("Batal") } }
        )
    }

    // Dialog Edit Nama Clone
    editCloneTarget?.let { clone ->
        var cloneName by remember { mutableStateOf(clone.displayName) }
        AlertDialog(
            onDismissRequest = { editCloneTarget = null },
            title = { Text("Edit Clone ${clone.userId}") },
            text = {
                OutlinedTextField(
                    value = cloneName,
                    onValueChange = { cloneName = it },
                    label = { Text("Nama Clone") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (cloneName.isNotBlank()) {
                        engine.editClone(selectedGame, clone.userId, cloneName, clone.colorHex)
                        editCloneTarget = null
                        refreshAll()
                    }
                }) { Text("Simpan") }
            },
            dismissButton = { TextButton(onClick = { editCloneTarget = null }) { Text("Batal") } }
        )
    }

    // Dialog Konfirmasi Hapus Clone
    deleteCloneTarget?.let { clone ->
        AlertDialog(
            onDismissRequest = { deleteCloneTarget = null },
            title = { Text("Hapus ${clone.displayName}?") },
            text = { Text("Sesi aktif di ${clone.displayName} akan dibersihkan dan profil clone dihapus dari daftar.") },
            confirmButton = {
                TextButton(onClick = {
                    engine.deleteClone(selectedGame, clone.userId)
                        .onSuccess {
                            deleteCloneTarget = null
                            refreshAll()
                            Toast.makeText(context, "${clone.displayName} dihapus", Toast.LENGTH_SHORT).show()
                        }
                        .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
                }) { Text("Hapus") }
            },
            dismissButton = { TextButton(onClick = { deleteCloneTarget = null }) { Text("Batal") } }
        )
    }

    if (showNewFolderDialog) {
        var folderName by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewFolderDialog = false },
            title = { Text("Buat Folder Baru") },
            text = { OutlinedTextField(value = folderName, onValueChange = { folderName = it }, label = { Text("Nama Folder") }, singleLine = true) },
            confirmButton = {
                TextButton(onClick = {
                    val mode = if (bottomTab == 0) AccountMode.SC_ID else AccountMode.TOKEN
                    if (engine.createFolder(selectedGame, mode, currentPath, folderName)) refreshAll()
                    showNewFolderDialog = false
                }) { Text("Buat") }
            },
            dismissButton = { TextButton(onClick = { showNewFolderDialog = false }) { Text("Batal") } }
        )
    }



    encryptTarget?.let { entry ->
        var pwd by remember(entry.relativePath) { mutableStateOf("") }
        var rememberCheck by remember { mutableStateOf(true) }
        AlertDialog(
            onDismissRequest = { encryptTarget = null },
            title = { Text("Pasang Password '${entry.name}'") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    PasswordField(value = pwd, onValueChange = { pwd = it }, label = "Password Enkripsi Baru")
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = rememberCheck, onCheckedChange = { rememberCheck = it })
                        Text("Ingat password di HP ini")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    engine.encryptAccountInPlace(selectedGame, entry.mode, entry.relativePath, pwd, rememberCheck)
                        .onSuccess {
                            encryptTarget = null
                            refreshAll()
                            Toast.makeText(context, "Akun berhasil dienkripsi!", Toast.LENGTH_SHORT).show()
                        }
                        .onFailure { Toast.makeText(context, "Gagal: ${it.message}", Toast.LENGTH_LONG).show() }
                }) { Text("Enkripsi") }
            },
            dismissButton = { TextButton(onClick = { encryptTarget = null }) { Text("Batal") } }
        )
    }

    decryptTarget?.let { entry ->
        var pwd by remember(entry.relativePath) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { decryptTarget = null },
            title = { Text("Hapus Password '${entry.name}'") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Akun akan didekripsi permanen agar bisa 1-tap langsung main tanpa password.", style = MaterialTheme.typography.bodySmall)
                    PasswordField(value = pwd, onValueChange = { pwd = it }, label = "Password Saat Ini")
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    engine.decryptAccountInPlace(selectedGame, entry.mode, entry.relativePath, pwd)
                        .onSuccess {
                            decryptTarget = null
                            refreshAll()
                            Toast.makeText(context, "Password dihapus (dekripsi permanen berhasil)!", Toast.LENGTH_SHORT).show()
                        }
                        .onFailure { Toast.makeText(context, "Password salah / gagal: ${it.message}", Toast.LENGTH_LONG).show() }
                }) { Text("Dekripsi") }
            },
            dismissButton = { TextButton(onClick = { decryptTarget = null }) { Text("Batal") } }
        )
    }

    editTarget?.let { entry ->
        var newName by remember { mutableStateOf(entry.name) }
        var newTag by remember { mutableStateOf(entry.playerTag) }
        var newNote by remember { mutableStateOf(entry.note) }
        AlertDialog(
            onDismissRequest = { editTarget = null },
            title = { Text("Edit Akun") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = newName, onValueChange = { newName = it }, label = { Text("Nama") }, singleLine = true)
                    OutlinedTextField(value = newTag, onValueChange = { newTag = it }, label = { Text("Tagar (#...)") }, singleLine = true)
                    OutlinedTextField(value = newNote, onValueChange = { newNote = it }, label = { Text("Catatan") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    engine.renameOrEditAccount(selectedGame, entry.mode, entry.relativePath, newName, newTag, newNote)
                        .onSuccess { editTarget = null; refreshAll() }
                        .onFailure { Toast.makeText(context, it.message, Toast.LENGTH_LONG).show() }
                }) { Text("Simpan") }
            },
            dismissButton = { TextButton(onClick = { editTarget = null }) { Text("Batal") } }
        )
    }

    recoveryInfoTarget?.let { entry ->
        val fullInfo = buildString {
            appendLine("Akun: ${entry.name}")
            if (entry.playerTag.isNotBlank()) appendLine("Tagar: ${entry.playerTag}")
            if (entry.recoverySummary.isNotBlank()) {
                appendLine(entry.recoverySummary)
            } else {
                appendLine("Belum ada data perangkat terekam (akun lama sebelum fitur ini).")
            }
        }.trim()
        AlertDialog(
            onDismissRequest = { recoveryInfoTarget = null },
            title = { Text("Info Perangkat & Pemulihan") },
            text = { Text(fullInfo, style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                TextButton(onClick = {
                    val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cb.setPrimaryClip(ClipData.newPlainText("Info Pemulihan Akun", fullInfo))
                    Toast.makeText(context, "Info pemulihan disalin", Toast.LENGTH_SHORT).show()
                    recoveryInfoTarget = null
                }) { Text("Salin Info") }
            },
            dismissButton = {
                TextButton(onClick = { recoveryInfoTarget = null }) { Text("Tutup") }
            }
        )
    }

    if (deleteConfirmEntries.isNotEmpty()) {
        val msg = if (deleteConfirmEntries.size == 1) {
            "Yakin hapus '${deleteConfirmEntries.first().name}' secara permanen?"
        } else {
            "Yakin hapus ${deleteConfirmEntries.size} akun terpilih secara permanen?"
        }
        AlertDialog(
            onDismissRequest = { deleteConfirmEntries = emptyList() },
            title = { Text("Konfirmasi Hapus") },
            text = { Text(msg) },
            confirmButton = {
                TextButton(onClick = {
                    deleteConfirmEntries.forEach { entry ->
                        engine.deleteEntry(selectedGame, entry.mode, entry.relativePath)
                    }
                    deleteConfirmEntries = emptyList()
                    isSelectionMode = false
                    selectedPaths = emptySet()
                    refreshAll()
                }) { Text("Hapus") }
            },
            dismissButton = { TextButton(onClick = { deleteConfirmEntries = emptyList() }) { Text("Batal") } }
        )
    }
}

@Composable
private fun PasswordField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String
) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(onClick = { visible = !visible }) {
                Icon(
                    imageVector = if (visible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    contentDescription = if (visible) "Sembunyikan password" else "Tampilkan password"
                )
            }
        },
        singleLine = true
    )
}