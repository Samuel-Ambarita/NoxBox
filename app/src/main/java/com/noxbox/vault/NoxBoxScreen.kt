```kotlin
package com.noxbox.vault

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.noxbox.vault.NoxVaultEngine.AccountMode
import com.noxbox.vault.NoxVaultEngine.CloneProfile
import com.noxbox.vault.NoxVaultEngine.TargetGame
import com.noxbox.vault.NoxVaultEngine.VaultEntry

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun NoxBoxScreen(
    engine: NoxVaultEngine,
    onSyncGameVersion: (TargetGame) -> Unit
) {
    val context = LocalContext.current
    var selectedGame by remember { mutableStateOf(TargetGame.COC) }
    var bottomTab by remember { mutableStateOf(0) } // 0: SC ID, 1: Token, 2: Clones
    var currentPath by remember { mutableStateOf("") }
    var searchQuery by remember { mutableStateOf("") }
    var globalFilterMode by remember { mutableStateOf<AccountMode?>(null) }

    var entries by remember { mutableStateOf<List<VaultEntry>>(emptyList()) }
    var clones by remember { mutableStateOf<List<CloneProfile>>(emptyList()) }
    var stats by remember { mutableStateOf(NoxVaultEngine.VaultStats(0, 0, 0, 0)) }
    var updateAvailable by remember { mutableStateOf(false) }

    // Dialog / Sheet states
    var actionTarget by remember { mutableStateOf<VaultEntry?>(null) }
    var showCaptureDialog by remember { mutableStateOf(false) }
    var showNewFolderDialog by remember { mutableStateOf(false) }
    var launchConfirmEntry by remember { mutableStateOf<Pair<VaultEntry, Int>?>(null) }
    var editTarget by remember { mutableStateOf<VaultEntry?>(null) }
    var deleteConfirmEntry by remember { mutableStateOf<VaultEntry?>(null) }

    fun refreshAll() {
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

    LaunchedEffect(selectedGame, bottomTab, currentPath, searchQuery, globalFilterMode) {
        refreshAll()
    }

    Scaffold(
        modifier = Modifier.systemBarsPadding().imePadding(),
        topBar = {
            Column {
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
                        TextButton(onClick = {
                            selectedGame = if (selectedGame == TargetGame.COC) TargetGame.HAYDAY else TargetGame.COC
                            currentPath = ""
                            searchQuery = ""
                        }) {
                            Text(if (selectedGame == TargetGame.COC) "Ke Hay Day" else "Ke CoC")
                        }
                    }
                )

                if (updateAvailable) {
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                        shape = MaterialTheme.shapes.small,
                        onClick = {
                            onSyncGameVersion(selectedGame)
                            refreshAll()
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
            if (bottomTab in 0..1 && searchQuery.isBlank()) {
                Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SmallFloatingActionButton(onClick = { showNewFolderDialog = true }) {
                        Icon(Icons.Default.CreateNewFolder, contentDescription = "Folder Baru")
                    }
                    ExtendedFloatingActionButton(
                        onClick = { showCaptureDialog = true },
                        icon = { Icon(Icons.Default.Save, contentDescription = null) },
                        text = { Text("Capture Clone 0") }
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
                        onClick = {
                            engine.addNewClone(selectedGame)
                            refreshAll()
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Tambah Clone Baru")
                    }
                }
                items(clones, key = { it.userId }) { clone ->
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
                            TextButton(onClick = {
                                engine.cleanClone(selectedGame, clone.userId)
                                refreshAll()
                                Toast.makeText(context, "${clone.displayName} dibersihkan", Toast.LENGTH_SHORT).show()
                            }) {
                                Text("Clean")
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
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .combinedClickable(
                                onClick = {
                                    if (item.isDirectory) {
                                        currentPath = item.relativePath
                                    } else {
                                        val defaultClone = item.activeOnCloneIds.firstOrNull() ?: 0
                                        launchConfirmEntry = Pair(item, defaultClone)
                                    }
                                },
                                onLongClick = {
                                    if (!item.isDirectory) actionTarget = item
                                    else deleteConfirmEntry = item
                                }
                            )
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp).fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = if (item.isDirectory) Icons.Default.Folder else Icons.Default.Person,
                                contentDescription = null
                            )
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
                                    listOf(
                                        if (searchQuery.isNotBlank()) "[${item.mode.label}]" else "",
                                        item.playerTag,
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
                            if (item.activeOnCloneIds.isNotEmpty()) {
                                AssistChip(
                                    onClick = {},
                                    label = { Text("C${item.activeOnCloneIds.joinToString(",")}") }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Bottom Sheet Long-Press untuk Akun (Run di Clone X, Salin Tagar, Edit, Hapus)
    actionTarget?.let { entry ->
        ModalBottomSheet(onDismissRequest = { actionTarget = null }) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${entry.name} ${entry.playerTag}".trim(), fontWeight = FontWeight.Bold)
                Text("Jalankan di Clone:", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    clones.forEach { clone ->
                        FilledTonalButton(onClick = {
                            actionTarget = null
                            launchConfirmEntry = Pair(entry, clone.userId)
                        }) {
                            Text("C${clone.userId}")
                        }
                    }
                }
                if (entry.playerTag.isNotBlank()) {
                    ListItem(
                        headlineContent = { Text("Salin Tagar (${entry.playerTag})") },
                        leadingContent = { Icon(Icons.Default.ContentCopy, contentDescription = null) },
                        modifier = Modifier.combinedClickable(onClick = {
                            val cb = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cb.setPrimaryClip(ClipData.newPlainText("Player Tag", entry.playerTag))
                            Toast.makeText(context, "Tagar ${entry.playerTag} disalin", Toast.LENGTH_SHORT).show()
                            actionTarget = null
                        })
                    )
                }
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
                        deleteConfirmEntry = entry
                        actionTarget = null
                    })
                )
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    // Dialog Masukkan Password saat Switch & Launch
    launchConfirmEntry?.let { (entry, targetCloneId) ->
        val remembered = remember(entry.relativePath) {
            engine.getRememberedPassword(selectedGame, entry.mode, entry.relativePath).orEmpty()
        }
        var pwd by remember(entry.relativePath) { mutableStateOf(remembered) }
        var rememberCheck by remember { mutableStateOf(remembered.isNotEmpty()) }

        AlertDialog(
            onDismissRequest = { launchConfirmEntry = null },
            title = { Text("Buka ${entry.name} di Clone $targetCloneId") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = pwd,
                        onValueChange = { pwd = it },
                        label = { Text("Password Enkripsi Akun") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = rememberCheck, onCheckedChange = { rememberCheck = it })
                        Text("Ingat password di HP ini")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    engine.switchAndLaunch(selectedGame, entry.mode, entry.relativePath, targetCloneId, pwd, rememberCheck)
                        .onSuccess { launchConfirmEntry = null; refreshAll() }
                        .onFailure { Toast.makeText(context, "Password salah / gagal: ${it.message}", Toast.LENGTH_LONG).show() }
                }) { Text("Switch & Launch") }
            },
            dismissButton = {
                TextButton(onClick = { launchConfirmEntry = null }) { Text("Batal") }
            }
        )
    }

    // Dialog Capture dari Clone 0 (dengan deteksi tagar & duplikat)
    if (showCaptureDialog) {
        val mode = if (bottomTab == 0) AccountMode.SC_ID else AccountMode.TOKEN
        val autoTag = remember { if (mode == AccountMode.TOKEN) engine.readActiveTagFromClone0(selectedGame) else "" }
        val dupCheck = remember(autoTag) { engine.checkDuplicateInVault(selectedGame, autoTag) }
        var accName by remember { mutableStateOf("") }
        var tagInput by remember { mutableStateOf(autoTag) }
        var noteInput by remember { mutableStateOf("") }
        var pwdInput by remember { mutableStateOf("") }
        var rememberPwd by remember { mutableStateOf(true) }

        AlertDialog(
            onDismissRequest = { showCaptureDialog = false },
            title = { Text("Capture Sesi Clone 0 (${mode.label})") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (dupCheck.exists) {
                        Text(
                            "Peringatan: Tagar $autoTag sudah ada di ${dupCheck.existingName} (${dupCheck.existingPath})",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    OutlinedTextField(value = accName, onValueChange = { accName = it }, label = { Text("Nama Akun") }, singleLine = true)
                    OutlinedTextField(value = tagInput, onValueChange = { tagInput = it }, label = { Text("Tagar (#...)") }, singleLine = true)
                    OutlinedTextField(value = noteInput, onValueChange = { noteInput = it }, label = { Text("Catatan (opsional)") }, singleLine = true)
                    OutlinedTextField(
                        value = pwdInput,
                        onValueChange = { pwdInput = it },
                        label = { Text("Password Enkripsi") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = rememberPwd, onCheckedChange = { rememberPwd = it })
                        Text("Ingat password di HP ini")
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    engine.captureFromClone0(selectedGame, mode, currentPath, accName, tagInput, noteInput, pwdInput, rememberPwd)
                        .onSuccess {
                            showCaptureDialog = false
                            refreshAll()
                            Toast.makeText(context, "Tersimpan & terenkripsi!", Toast.LENGTH_SHORT).show()
                        }
                        .onFailure { Toast.makeText(context, "Gagal: ${it.message}", Toast.LENGTH_LONG).show() }
                }) { Text("Simpan") }
            },
            dismissButton = { TextButton(onClick = { showCaptureDialog = false }) { Text("Batal") } }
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

    deleteConfirmEntry?.let { entry ->
        AlertDialog(
            onDismissRequest = { deleteConfirmEntry = null },
            title = { Text("Konfirmasi Hapus") },
            text = { Text("Yakin hapus '${entry.name}' secara permanen?") },
            confirmButton = {
                TextButton(onClick = {
                    engine.deleteEntry(selectedGame, entry.mode, entry.relativePath)
                    deleteConfirmEntry = null
                    refreshAll()
                }) { Text("Hapus") }
            },
            dismissButton = { TextButton(onClick = { deleteConfirmEntry = null }) { Text("Batal") } }
        )
    }
}
```
