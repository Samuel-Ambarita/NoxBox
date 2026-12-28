package com.noxbox.vault

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.util.Base64
import android.util.Xml
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * NoxBox Vault Engine
 * - Penyimpanan persisten di /storage/emulated/0/NoxBox_Vault/ (aman saat uninstall) + .nomedia
 * - Terpisah per game (CoC & Hay Day)
 * - Enkripsi AES-256-GCM per-akun + opsi "Ingat Password" & Default Vault Password di Android Keystore
 * - Auto Player Tag (#...) dari higher_env3 & lower_env3 + Deteksi Duplikat (SC ID & Token)
 * - Multi-Clone (userId 0, 1, 2, ...): Buka, Edit, Clean, Hapus
 * - Folder Rename/Hapus, Bulk Move, Ekspor/Impor ZIP Backup & Impor ListFarmToken.csv
 */
class NoxVaultEngine(
    private val context: Context,
    private val virtualPrefsDirProvider: (packageName: String, userId: Int) -> File,
    private val killVirtualApp: (packageName: String, userId: Int) -> Unit,
    private val launchVirtualApp: (packageName: String, userId: Int, taskLabel: String) -> Unit,
    private val installOrUpdateVirtualApp: (packageName: String, userId: Int) -> Boolean,
    private val getVirtualAppVersionCode: (packageName: String) -> Long
) {
    companion object {
        const val VAULT_FOLDER_NAME = "NoxBox_Vault"
        private const val TAG_ALPHABET = "0289PYLQGRJCUV"
        private const val PBKDF2_ITERATIONS = 65536
        private const val KEY_LENGTH_BITS = 256
        private const val GCM_TAG_BITS = 128
        private const val DEFAULT_PWD_KEY = "__noxbox_default_vault_pwd__"

        private val SCID_FILES = listOf(
            "com.supercell.id.scid_plugin.ScidPlugin.xml",
            "com.supercell.id.util.SharedDataStorage.xml",
            "storage.xml",
            "storage_new.xml",
            "SharedDataWhitelist.xml"
        )

        private val TOKEN_FILES = listOf(
            "storage_new.xml",
            "storage.xml"
        )

        private val SCID_STORAGE_KEYS = setOf(
            "SCIDProdAccounts",
            "SCIDProdCurrentAccount",
            "SCIDProdHasUsedSupercellAccount",
            "GameSCIDSocial",
            "SCIDGuestHigh",
            "SCIDGuestLow",
            "SCIDGuestPass"
        )
    }

    enum class TargetGame(val label: String, val packageName: String, val dirName: String) {
        COC("Clash of Clans", "com.supercell.clashofclans", "coc"),
        HAYDAY("Hay Day", "com.supercell.hayday", "hayday")
    }

    enum class AccountMode(val label: String, val dirName: String) {
        SC_ID("SC ID", "scid"),
        TOKEN("Token", "token")
    }

    data class CloneProfile(
        val userId: Int,
        val displayName: String,
        val colorHex: String = "#26A69A",
        val activeAccountName: String = "",
        val activePlayerTag: String = "",
        val activeRelPath: String = "",
        val activeMode: String = ""
    )

    data class VaultEntry(
        val name: String,
        val isDirectory: Boolean,
        val mode: AccountMode,
        val relativePath: String,
        val playerTag: String = "",
        val note: String = "",
        val accountType: String = "",
        val isEncrypted: Boolean = true,
        val activeOnCloneIds: List<Int> = emptyList(),
        val childCount: Int = 0,
        val lastPlayedAt: Long = 0L,
        val recoverySummary: String = ""
    )

    data class VaultStats(
        val totalAccounts: Int,
        val scidCount: Int,
        val tokenCount: Int,
        val activeCloneCount: Int
    )

    data class DuplicateCheckResult(
        val exists: Boolean,
        val existingPath: String = "",
        val existingName: String = ""
    )

    data class CaptureHint(
        val hasSession: Boolean = false,
        val suggestedName: String = "",
        val playerTag: String = ""
    )

    private val localKeyPrefs by lazy {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        EncryptedSharedPreferences.create(
            context,
            "noxbox_remembered_keys",
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    }

    fun getVaultRoot(): File {
        val extRoot = Environment.getExternalStorageDirectory()
        val vault = File(extRoot, VAULT_FOLDER_NAME)
        if (!vault.exists()) vault.mkdirs()
        val nomedia = File(vault, ".nomedia")
        if (!nomedia.exists()) runCatching { nomedia.createNewFile() }
        return vault
    }

    private fun getGameRoot(game: TargetGame): File {
        val dir = File(getVaultRoot(), game.dirName)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun getGameModeRoot(game: TargetGame, mode: AccountMode): File {
        val dir = File(getGameRoot(game), mode.dirName)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun getClonesConfigFile(game: TargetGame): File =
        File(getGameRoot(game), "clones_config.json")

    // --- Clone Management (Clone 0 = Utama/Capture, Clone 1, 2, ...) ---

    fun getClones(game: TargetGame): List<CloneProfile> {
        val file = getClonesConfigFile(game)
        if (!file.exists()) {
            val defaults = listOf(CloneProfile(0, "Clone 0 (Utama)"))
            saveClones(game, defaults)
            return defaults
        }
        return runCatching {
            val json = JSONObject(file.readText())
            val arr = json.getJSONArray("clones")
            (0 until arr.length()).map { i ->
                val obj = arr.getJSONObject(i)
                CloneProfile(
                    userId = obj.getInt("userId"),
                    displayName = obj.getString("displayName"),
                    colorHex = obj.optString("colorHex", "#26A69A"),
                    activeAccountName = obj.optString("activeAccountName", ""),
                    activePlayerTag = obj.optString("activePlayerTag", ""),
                    activeRelPath = obj.optString("activeRelPath", ""),
                    activeMode = obj.optString("activeMode", "")
                )
            }
        }.getOrElse { listOf(CloneProfile(0, "Clone 0 (Utama)")) }
    }

    private fun saveClones(game: TargetGame, clones: List<CloneProfile>) {
        val arr = org.json.JSONArray()
        clones.sortedBy { it.userId }.forEach { c ->
            arr.put(JSONObject().apply {
                put("userId", c.userId)
                put("displayName", c.displayName)
                put("colorHex", c.colorHex)
                put("activeAccountName", c.activeAccountName)
                put("activePlayerTag", c.activePlayerTag)
                put("activeRelPath", c.activeRelPath)
                put("activeMode", c.activeMode)
            })
        }
        getClonesConfigFile(game).writeText(JSONObject().put("clones", arr).toString(2))
    }

    fun launchClone(game: TargetGame, userId: Int): Result<Unit> = runCatching {
        TargetGame.values().filter { it != game }.forEach { other ->
            killVirtualApp(other.packageName, userId)
        }
        Thread.sleep(250)
        val clone = getClones(game).firstOrNull { it.userId == userId }
        val suffix = if (clone?.activeAccountName?.isNotBlank() == true) " (${clone.activeAccountName})" else ""
        launchVirtualApp(game.packageName, userId, "${game.label} • C$userId$suffix")
    }

    fun addNewClone(game: TargetGame, customName: String = ""): CloneProfile {
        val current = getClones(game).toMutableList()
        val nextId = (current.maxOfOrNull { it.userId } ?: 0) + 1
        val name = customName.ifBlank { "Clone $nextId" }
        installOrUpdateVirtualApp(game.packageName, nextId)
        val created = CloneProfile(nextId, name)
        current.add(created)
        saveClones(game, current)
        return created
    }

    fun editClone(game: TargetGame, userId: Int, newName: String, newColorHex: String) {
        val updated = getClones(game).map {
            if (it.userId == userId) it.copy(displayName = newName.trim(), colorHex = newColorHex)
            else it
        }
        saveClones(game, updated)
    }

    fun cleanClone(game: TargetGame, userId: Int) {
        killVirtualApp(game.packageName, userId)
        wipeCloneAppData(game.packageName, userId)
        val updated = getClones(game).map {
            if (it.userId == userId) it.copy(activeAccountName = "", activePlayerTag = "", activeRelPath = "", activeMode = "")
            else it
        }
        saveClones(game, updated)
    }

    /**
     * Membersihkan seluruh sesi game & cache WebView (shared_prefs, files, databases,
     * no_backup, cache, app_webview*) agar akun baru / token benar-benar bersih dari sesi SCID lama.
     */
    private fun wipeCloneAppData(packageName: String, userId: Int) {
        val prefsDir = virtualPrefsDirProvider(packageName, userId)
        val appDataDir = prefsDir.parentFile
        if (appDataDir != null && appDataDir.exists()) {
            listOf("shared_prefs", "files", "databases", "no_backup", "cache", "code_cache").forEach { sub ->
                val dir = File(appDataDir, sub)
                if (dir.exists()) dir.deleteRecursively()
            }
            appDataDir.listFiles()?.forEach { f ->
                if (f.isDirectory && f.name.startsWith("app_webview")) {
                    f.deleteRecursively()
                }
            }
        }
        prefsDir.mkdirs()
    }

    fun deleteClone(game: TargetGame, userId: Int): Result<Unit> = runCatching {
        require(userId > 0) { "Clone 0 (Utama) tidak bisa dihapus, gunakan Clean." }
        cleanClone(game, userId)
        val updated = getClones(game).filterNot { it.userId == userId }
        saveClones(game, updated)
    }


    fun syncTagsFromActiveClones(game: TargetGame) {
        val clones = getClones(game)
        var clonesChanged = false
        val updatedClones = clones.map { clone ->
            if (clone.activeAccountName.isBlank()) return@map clone
            val prefsDir = virtualPrefsDirProvider(game.packageName, clone.userId)
            val storageNew = File(prefsDir, "storage_new.xml")
            if (!storageNew.exists()) return@map clone
            val ids = parsePlaintextTokenXml(storageNew) ?: return@map clone
            val detectedTag = computePlayerTag(ids.first, ids.second)
            if (detectedTag.isBlank()) return@map clone

            val targetMode = AccountMode.values().firstOrNull { it.dirName == clone.activeMode }
            if (targetMode != null && clone.activeRelPath.isNotBlank()) {
                runCatching {
                    val accFile = resolveSafeFile(game, targetMode, clone.activeRelPath)
                    if (accFile.exists()) {
                        val j = JSONObject(accFile.readText())
                        if (j.optString("tag", "").isBlank()) {
                            j.put("tag", detectedTag)
                            accFile.writeText(j.toString(2))
                        }
                    }
                }
            }

            if (clone.activePlayerTag.isBlank()) {
                clonesChanged = true
                clone.copy(activePlayerTag = detectedTag)
            } else {
                clone
            }
        }
        if (clonesChanged) {
            saveClones(game, updatedClones)
        }
    }

    // --- Version Sync Check (Host Play Store vs Virtual Engine) ---

    fun getHostVersionCode(game: TargetGame): Long? = runCatching {
        val pm = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageInfo(game.packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(game.packageName, 0)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode
        else @Suppress("DEPRECATION") info.versionCode.toLong()
    }.getOrNull()

    fun needsVersionSync(game: TargetGame): Boolean {
        val hostVer = getHostVersionCode(game) ?: return false
        val virtualVer = getVirtualAppVersionCode(game.packageName)
        return hostVer > virtualVer
    }

    // --- Directory, Search & Stats ---

    fun listEntries(game: TargetGame, mode: AccountMode, relativePath: String = ""): List<VaultEntry> {
        val dir = resolveSafeDir(game, mode, relativePath)
        val clones = getClones(game)
        val children = dir.listFiles()?.toList().orEmpty()

        val folders = children.filter { it.isDirectory && !it.name.startsWith(".") }
            .sortedBy { it.name.lowercase() }
            .map { folder ->
                VaultEntry(
                    name = folder.name,
                    isDirectory = true,
                    mode = mode,
                    relativePath = buildRelPath(relativePath, folder.name),
                    childCount = countAccountsRecursive(folder)
                )
            }

        val accounts = children.filter { it.isFile && it.extension == "nxb" }
            .sortedBy { it.nameWithoutExtension.lowercase() }
            .mapNotNull { file -> parseAccountHeader(file, mode, relativePath, clones) }

        return folders + accounts
    }

    fun listAllFolders(game: TargetGame, mode: AccountMode): List<String> {
        val root = getGameModeRoot(game, mode)
        val out = mutableListOf("")
        fun walk(dir: File) {
            dir.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }
                ?.sortedBy { it.name.lowercase() }
                ?.forEach { sub ->
                    out.add(sub.relativeTo(root).path.replace("\\", "/"))
                    walk(sub)
                }
        }
        walk(root)
        return out
    }

    fun globalSearch(
        game: TargetGame,
        query: String,
        filterMode: AccountMode? = null
    ): List<VaultEntry> {
        val q = query.trim().lowercase()
        val clones = getClones(game)
        val modes = if (filterMode != null) listOf(filterMode) else AccountMode.values().toList()
        val results = mutableListOf<VaultEntry>()

        modes.forEach { mode ->
            val root = getGameModeRoot(game, mode)
            collectAccountsRecursive(root, root, mode, clones, results)
        }

        if (q.isEmpty()) return results
        return results.filter { entry ->
            entry.name.lowercase().contains(q) ||
                entry.playerTag.lowercase().contains(q) ||
                entry.note.lowercase().contains(q) ||
                entry.relativePath.lowercase().contains(q) ||
                entry.activeOnCloneIds.any { "clone $it".contains(q) || "c$it".contains(q) }
        }
    }

    fun getStats(game: TargetGame): VaultStats {
        val scid = countAccountsRecursive(getGameModeRoot(game, AccountMode.SC_ID))
        val token = countAccountsRecursive(getGameModeRoot(game, AccountMode.TOKEN))
        val activeClones = getClones(game).count { it.activeAccountName.isNotBlank() }
        return VaultStats(scid + token, scid, token, activeClones)
    }

    // --- Capture dari Clone 0 + Duplicate Check + Auto Player Tag & Hint ---

    fun checkDuplicateInVault(game: TargetGame, playerTag: String): DuplicateCheckResult {
        if (playerTag.isBlank()) return DuplicateCheckResult(false)
        val all = globalSearch(game, playerTag)
        val match = all.firstOrNull { it.playerTag.equals(playerTag, ignoreCase = true) }
        return if (match != null) {
            DuplicateCheckResult(true, match.relativePath, match.name)
        } else {
            DuplicateCheckResult(false)
        }
    }

    fun readActiveTagFromClone0(game: TargetGame): String =
        readActiveHintFromClone0(game).playerTag

    fun readActiveHintFromClone0(game: TargetGame, sourceCloneId: Int = 0): CaptureHint {
        val prefsDir = virtualPrefsDirProvider(game.packageName, sourceCloneId)
        if (!prefsDir.exists()) return CaptureHint()

        val hasAnyFile = (SCID_FILES + TOKEN_FILES).distinct().any { File(prefsDir, it).exists() }
        if (!hasAnyFile) return CaptureHint()

        val storageNew = File(prefsDir, "storage_new.xml")
        val tag = if (storageNew.exists()) {
            parsePlaintextTokenXml(storageNew)?.let { computePlayerTag(it.first, it.second) }.orEmpty()
        } else ""

        val scidHint = parseScidHint(prefsDir)
        val nextNum = getStats(game).totalAccounts + 1
        val suggested = when {
            scidHint.isNotBlank() -> scidHint
            tag.isNotBlank() -> "Akun $tag"
            else -> "${game.dirName.uppercase()}_$nextNum"
        }
        return CaptureHint(hasSession = true, suggestedName = suggested, playerTag = tag)
    }

    fun captureFromClone0(
        game: TargetGame,
        mode: AccountMode,
        folderRelPath: String,
        accountName: String,
        manualTag: String = "",
        note: String = "",
        password: String,
        rememberPassword: Boolean,
        sourceCloneId: Int = 0
    ): Result<VaultEntry> = runCatching {
        val fallbackName = "${game.dirName.uppercase()}_${getStats(game).totalAccounts + 1}"
        val effectiveName = accountName.trim().ifBlank { fallbackName }
        val cleanName = sanitizeName(effectiveName)

        val prefsDir = virtualPrefsDirProvider(game.packageName, sourceCloneId)
        require(prefsDir.exists()) { "Clone $sourceCloneId belum pernah dijalankan." }

        val tempBundle = ByteArrayOutputStream()
        var resolvedTag = manualTag.trim().uppercase()
        var accountType = if (mode == AccountMode.SC_ID) "SCID_SNAPSHOT" else "TOKEN_ENCRYPTED_SNAPSHOT"

        val storageNew = File(prefsDir, "storage_new.xml")
        if (storageNew.exists()) {
            val ids = parsePlaintextTokenXml(storageNew)
            if (ids != null) {
                if (mode == AccountMode.TOKEN) accountType = "TOKEN_PLAINTEXT"
                if (resolvedTag.isBlank()) {
                    resolvedTag = computePlayerTag(ids.first, ids.second)
                }
            }
        }

        ZipOutputStream(tempBundle).use { zos ->
            val targetFiles = if (mode == AccountMode.SC_ID) SCID_FILES else TOKEN_FILES
            var count = 0
            targetFiles.forEach { fileName ->
                val src = File(prefsDir, fileName)
                if (src.exists()) {
                    val rawBytes = src.readBytes()
                    val finalBytes = if (mode == AccountMode.TOKEN && fileName in TOKEN_FILES) {
                        stripScidKeysFromStorageXml(rawBytes)
                    } else {
                        rawBytes
                    }
                    zos.putNextEntry(ZipEntry(fileName))
                    zos.write(finalBytes)
                    zos.closeEntry()
                    count++
                }
            }
            require(count > 0) { "Data akun belum ditemukan di Clone $sourceCloneId. Buka & login di Clone $sourceCloneId terlebih dahulu." }
        }

        if (resolvedTag.isNotBlank() && !resolvedTag.startsWith("#")) {
            resolvedTag = "#$resolvedTag"
        }

        val useEncryption = password.isNotEmpty()
        val storedPayload = if (useEncryption) {
            encryptAesGcm(tempBundle.toByteArray(), password)
        } else {
            Base64.encodeToString(tempBundle.toByteArray(), Base64.NO_WRAP)
        }
        val targetDir = resolveSafeDir(game, mode, folderRelPath)
        val outFile = File(targetDir, "$cleanName.nxb")

        val recoveryInfo = buildDeviceRecoveryJson()
        val wrapperJson = JSONObject().apply {
            put("name", effectiveName)
            put("tag", resolvedTag)
            put("note", note.trim())
            put("type", accountType)
            put("encrypted", useEncryption)
            put("payload", storedPayload)
            put("updatedAt", System.currentTimeMillis())
            put("recoveryInfo", recoveryInfo)
        }
        outFile.writeText(wrapperJson.toString(2))

        val relPath = buildRelPath(folderRelPath, outFile.name)
        if (useEncryption && rememberPassword) {
            saveRememberedPassword(game, mode, relPath, password)
            saveDefaultVaultPassword(password)
        }

        VaultEntry(
            name = effectiveName,
            isDirectory = false,
            mode = mode,
            relativePath = relPath,
            playerTag = resolvedTag,
            note = note.trim(),
            accountType = accountType,
            recoverySummary = formatRecoverySummary(recoveryInfo)
        )
    }

    // --- Ekspor & Impor Backup ZIP Vault + Impor ListFarmToken.csv ---

    fun exportVaultZip(game: TargetGame): Result<File> = runCatching {
        val gameDir = getGameRoot(game)
        val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!downloadsDir.exists()) downloadsDir.mkdirs()

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outFile = File(downloadsDir, "NoxBox_${game.dirName}_$stamp.zip")

        ZipOutputStream(FileOutputStream(outFile)).use { zos ->
            fun addDir(dir: File) {
                dir.listFiles()?.forEach { f ->
                    if (f.name.startsWith(".")) return@forEach
                    if (f.isDirectory) {
                        addDir(f)
                    } else if (f.isFile) {
                        val rel = f.relativeTo(gameDir).path.replace("\\", "/")
                        zos.putNextEntry(ZipEntry(rel))
                        FileInputStream(f).use { it.copyTo(zos) }
                        zos.closeEntry()
                    }
                }
            }
            addDir(gameDir)
        }
        outFile
    }


    fun exportAccountsCsv(game: TargetGame): Result<File> = runCatching {
        val all = globalSearch(game, "")
        val downloadsDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        if (!downloadsDir.exists()) downloadsDir.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val outFile = File(downloadsDir, "NoxBox_${game.dirName}_list_$stamp.csv")
        val sb = StringBuilder("Mode,Folder,Name,Tag,Note,Encrypted\n")
        all.forEach { e ->
            val folder = e.relativePath.substringBeforeLast("/", "")
            val cells = listOf(e.mode.label, folder, e.name, e.playerTag, e.note, if (e.isEncrypted) "Yes" else "No")
                .joinToString(",") { "\"${it.replace("\"", "\"\"")}\"" }
            sb.append(cells).append("\n")
        }
        outFile.writeText(sb.toString(), Charsets.UTF_8)
        outFile
    }

    fun importVaultZip(game: TargetGame, uri: Uri): Result<Int> = runCatching {
        val gameDir = getGameRoot(game)
        val canonicalRoot = gameDir.canonicalPath
        var restoredCount = 0

        context.contentResolver.openInputStream(uri)?.use { rawIn ->
            ZipInputStream(rawIn).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    if (!entry.isDirectory && !entry.name.contains("..")) {
                        val outFile = File(gameDir, entry.name).canonicalFile
                        if (outFile.path.startsWith(canonicalRoot)) {
                            outFile.parentFile?.mkdirs()
                            FileOutputStream(outFile).use { fos -> zis.copyTo(fos) }
                            if (outFile.extension == "nxb") restoredCount++
                        }
                    }
                    zis.closeEntry()
                    entry = zis.nextEntry
                }
            }
        } ?: throw IllegalStateException("Tidak bisa membaca file ZIP.")

        restoredCount
    }

    fun importTokenCsvFromUri(
        game: TargetGame,
        folderRelPath: String,
        uri: Uri,
        password: String,
        rememberPassword: Boolean
    ): Result<Int> = runCatching {
        val csvText = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            ?: throw IllegalStateException("Tidak bisa membaca file CSV.")
        importTokenCsv(game, folderRelPath, csvText, password, rememberPassword).getOrThrow()
    }

    fun importTokenCsv(
        game: TargetGame,
        folderRelPath: String,
        csvText: String,
        password: String,
        rememberPassword: Boolean
    ): Result<Int> = runCatching {
        val lines = csvText.lines().map { it.trim() }.filter { it.isNotEmpty() }
        require(lines.isNotEmpty()) { "Isi CSV kosong." }

        var imported = 0
        val targetDir = resolveSafeDir(game, AccountMode.TOKEN, folderRelPath)

        lines.forEachIndexed { idx, line ->
            val parts = line.split(",").map { it.trim() }
            if (parts.size < 3) return@forEachIndexed
            if (idx == 0 && parts[0].equals("Name", ignoreCase = true)) return@forEachIndexed

            val accName = parts[0]
            val rawId = parts[1]
            val passToken = parts[2]
            if (accName.isBlank() || passToken.isBlank()) return@forEachIndexed

            val cleanName = sanitizeName(accName)
            val normalizedTag = rawId.uppercase().let {
                if (it.isNotBlank() && !it.startsWith("#")) "#$it" else it
            }

            val xmlBuilder = StringBuilder().apply {
                append("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n")
                append("    <string name=\"pass_token\">${escapeXml(passToken)}</string>\n")
                if (normalizedTag.isNotBlank()) {
                    append("    <string name=\"player_tag\">${escapeXml(normalizedTag)}</string>\n")
                    decodePlayerTag(normalizedTag)?.let { (highId, lowId) ->
                        append("    <string name=\"higher_env3\">$highId</string>\n")
                        append("    <string name=\"lower_env3\">$lowId</string>\n")
                    }
                }
                append("</map>\n")
            }

            val tempBundle = ByteArrayOutputStream()
            ZipOutputStream(tempBundle).use { zos ->
                zos.putNextEntry(ZipEntry("storage_new.xml"))
                zos.write(xmlBuilder.toString().toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }

            val useEncryption = password.isNotEmpty()
            val storedPayload = if (useEncryption) {
                encryptAesGcm(tempBundle.toByteArray(), password)
            } else {
                Base64.encodeToString(tempBundle.toByteArray(), Base64.NO_WRAP)
            }
            val outFile = File(targetDir, "$cleanName.nxb")
            val wrapperJson = JSONObject().apply {
                put("name", accName)
                put("tag", normalizedTag)
                put("note", "Imported CSV")
                put("type", "TOKEN_CSV")
                put("encrypted", useEncryption)
                put("payload", storedPayload)
                put("updatedAt", System.currentTimeMillis())
            }
            outFile.writeText(wrapperJson.toString(2))

            val relPath = buildRelPath(folderRelPath, outFile.name)
            if (useEncryption && rememberPassword) {
                saveRememberedPassword(game, AccountMode.TOKEN, relPath, password)
            }
            imported++
        }

        require(imported > 0) { "Tidak ada baris valid (format: Name,ID,PassToken)." }
        if (password.isNotEmpty() && rememberPassword) saveDefaultVaultPassword(password)
        imported
    }

    // --- Switch & Launch ke Clone mana saja (0, 1, 2, ...) ---

    fun switchAndLaunch(
        game: TargetGame,
        mode: AccountMode,
        metaRelativePath: String,
        targetCloneId: Int,
        password: String,
        rememberPassword: Boolean = false
    ): Result<Unit> = runCatching {
        val file = resolveSafeFile(game, mode, metaRelativePath)
        require(file.exists()) { "File akun tidak ditemukan." }

        val json = JSONObject(file.readText())
        val payload = json.getString("payload")
        val isEncrypted = json.optBoolean("encrypted", true)
        val plainZipBytes = if (isEncrypted) {
            require(password.isNotEmpty()) { "Akun ini terenkripsi, masukkan password." }
            decryptAesGcm(payload, password)
        } else {
            Base64.decode(payload, Base64.NO_WRAP)
        }

        if (isEncrypted && rememberPassword) {
            saveRememberedPassword(game, mode, metaRelativePath, password)
            saveDefaultVaultPassword(password)
        }

        TargetGame.values().forEach { g ->
            killVirtualApp(g.packageName, targetCloneId)
        }
        Thread.sleep(350)

        val prefsDir = virtualPrefsDirProvider(game.packageName, targetCloneId)
        wipeCloneAppData(game.packageName, targetCloneId)

        var extractedCount = 0
        ZipInputStream(plainZipBytes.inputStream()).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                val entryName = File(entry.name).name
                if (mode == AccountMode.TOKEN && entryName in listOf(
                        "com.supercell.id.scid_plugin.ScidPlugin.xml",
                        "com.supercell.id.util.SharedDataStorage.xml",
                        "SharedDataWhitelist.xml"
                    )
                ) {
                    zis.closeEntry()
                    entry = zis.nextEntry
                    continue
                }
                val out = File(prefsDir, entryName)
                out.parentFile?.mkdirs()
                val rawBytes = zis.readBytes()
                val finalBytes = if (mode == AccountMode.TOKEN && entryName in TOKEN_FILES) {
                    stripScidKeysFromStorageXml(rawBytes)
                } else {
                    rawBytes
                }
                FileOutputStream(out).use { fos ->
                    fos.write(finalBytes)
                    fos.fd.sync()
                }
                extractedCount++
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        require(extractedCount > 0) { "Isi file akun kosong atau rusak." }

        json.put("lastPlayedAt", System.currentTimeMillis())
        runCatching { file.writeText(json.toString(2)) }

        val accName = json.optString("name", file.nameWithoutExtension)
        val accTag = json.optString("tag", "")
        val clones = getClones(game).map {
            if (it.userId == targetCloneId) {
                it.copy(
                    activeAccountName = accName,
                    activePlayerTag = accTag,
                    activeRelPath = metaRelativePath,
                    activeMode = mode.dirName
                )
            } else it
        }
        saveClones(game, clones)

        val label = "${game.label} • C$targetCloneId ($accName)"
        launchVirtualApp(game.packageName, targetCloneId, label)
    }

    // --- Rename, Edit, Move, Folder Rename, Delete & Remembered Password ---


    fun encryptAccountInPlace(
        game: TargetGame,
        mode: AccountMode,
        relPath: String,
        newPassword: String,
        rememberPassword: Boolean
    ): Result<Unit> = runCatching {
        require(newPassword.isNotEmpty()) { "Password baru tidak boleh kosong." }
        val file = resolveSafeFile(game, mode, relPath)
        require(file.exists()) { "File akun tidak ditemukan." }
        val json = JSONObject(file.readText())
        val plainZipBytes = if (json.optBoolean("encrypted", true)) {
            val oldPwd = getRememberedPassword(game, mode, relPath).orEmpty()
            require(oldPwd.isNotEmpty()) { "Akun sudah terenkripsi." }
            decryptAesGcm(json.getString("payload"), oldPwd)
        } else {
            Base64.decode(json.getString("payload"), Base64.NO_WRAP)
        }
        json.put("encrypted", true)
        json.put("payload", encryptAesGcm(plainZipBytes, newPassword))
        json.put("updatedAt", System.currentTimeMillis())
        file.writeText(json.toString(2))
        if (rememberPassword) {
            saveRememberedPassword(game, mode, relPath, newPassword)
        }
    }

    fun decryptAccountInPlace(
        game: TargetGame,
        mode: AccountMode,
        relPath: String,
        password: String
    ): Result<Unit> = runCatching {
        val file = resolveSafeFile(game, mode, relPath)
        require(file.exists()) { "File akun tidak ditemukan." }
        val json = JSONObject(file.readText())
        if (!json.optBoolean("encrypted", true)) return@runCatching
        require(password.isNotEmpty()) { "Masukkan password akun saat ini." }
        val plainZipBytes = decryptAesGcm(json.getString("payload"), password)
        json.put("encrypted", false)
        json.put("payload", Base64.encodeToString(plainZipBytes, Base64.NO_WRAP))
        json.put("updatedAt", System.currentTimeMillis())
        file.writeText(json.toString(2))
        removeRememberedPassword(game, mode, relPath)
    }

    fun renameOrEditAccount(
        game: TargetGame,
        mode: AccountMode,
        oldRelPath: String,
        newName: String,
        newTag: String,
        newNote: String
    ): Result<String> = runCatching {
        val oldFile = resolveSafeFile(game, mode, oldRelPath)
        require(oldFile.exists()) { "Akun tidak ditemukan." }
        val cleanNew = sanitizeName(newName)
        require(cleanNew.isNotEmpty()) { "Nama baru tidak boleh kosong." }

        val json = JSONObject(oldFile.readText())
        val normalizedTag = newTag.trim().uppercase().let {
            if (it.isNotEmpty() && !it.startsWith("#")) "#$it" else it
        }
        json.put("name", newName.trim())
        json.put("tag", normalizedTag)
        json.put("note", newNote.trim())

        val newFile = File(oldFile.parentFile, "$cleanNew.nxb")
        if (newFile.absolutePath != oldFile.absolutePath) {
            require(!newFile.exists()) { "Nama file sudah dipakai di folder ini." }
            newFile.writeText(json.toString(2))
            oldFile.delete()
        } else {
            oldFile.writeText(json.toString(2))
        }

        val parentRel = oldRelPath.substringBeforeLast("/", "")
        val newRel = buildRelPath(parentRel, newFile.name)
        migrateRememberedPassword(game, mode, oldRelPath, newRel)
        newRel
    }

    fun renameFolder(
        game: TargetGame,
        mode: AccountMode,
        oldRelPath: String,
        newFolderName: String
    ): Result<String> = runCatching {
        val oldDir = resolveSafeFile(game, mode, oldRelPath)
        require(oldDir.exists() && oldDir.isDirectory) { "Folder tidak ditemukan." }
        val cleanNew = sanitizeName(newFolderName)
        require(cleanNew.isNotEmpty()) { "Nama folder baru tidak boleh kosong." }

        val newDir = File(oldDir.parentFile, cleanNew)
        require(newDir.absolutePath != oldDir.absolutePath) { "Nama folder sama." }
        require(!newDir.exists()) { "Folder '$cleanNew' sudah ada." }
        require(oldDir.renameTo(newDir)) { "Gagal mengganti nama folder." }

        val parentRel = oldRelPath.substringBeforeLast("/", "")
        val newRelPath = buildRelPath(parentRel, cleanNew)
        migrateFolderPasswords(game, mode, oldRelPath, newRelPath)
        newRelPath
    }

    fun moveAccount(
        game: TargetGame,
        mode: AccountMode,
        oldRelPath: String,
        targetFolderRelPath: String
    ): Result<String> = runCatching {
        val src = resolveSafeFile(game, mode, oldRelPath)
        val dstDir = resolveSafeDir(game, mode, targetFolderRelPath)
        val dst = File(dstDir, src.name)
        require(src.canonicalPath != dst.canonicalPath) { "Akun sudah berada di folder tersebut." }
        require(!dst.exists()) { "Di folder tujuan sudah ada file bernama sama." }
        src.copyTo(dst)
        src.delete()
        val newRel = buildRelPath(targetFolderRelPath, dst.name)
        migrateRememberedPassword(game, mode, oldRelPath, newRel)
        newRel
    }

    fun createFolder(game: TargetGame, mode: AccountMode, parentRelPath: String, folderName: String): Boolean {
        val clean = sanitizeName(folderName)
        if (clean.isEmpty()) return false
        val dir = File(resolveSafeDir(game, mode, parentRelPath), clean)
        return if (!dir.exists()) dir.mkdirs() else false
    }

    fun deleteEntry(game: TargetGame, mode: AccountMode, relPath: String): Boolean {
        val target = resolveSafeFile(game, mode, relPath)
        if (!target.exists()) return false
        removeRememberedPassword(game, mode, relPath)
        return if (target.isDirectory) target.deleteRecursively() else target.delete()
    }

    fun getDefaultVaultPassword(): String =
        localKeyPrefs.getString(DEFAULT_PWD_KEY, "").orEmpty()

    fun saveDefaultVaultPassword(pwd: String) {
        if (pwd.isNotEmpty()) {
            localKeyPrefs.edit().putString(DEFAULT_PWD_KEY, pwd).apply()
        }
    }

    fun getRememberedPassword(game: TargetGame, mode: AccountMode, relPath: String): String? =
        localKeyPrefs.getString(pwdKey(game, mode, relPath), null)

    private fun saveRememberedPassword(game: TargetGame, mode: AccountMode, relPath: String, pwd: String) {
        localKeyPrefs.edit().putString(pwdKey(game, mode, relPath), pwd).apply()
    }

    private fun removeRememberedPassword(game: TargetGame, mode: AccountMode, relPath: String) {
        localKeyPrefs.edit().remove(pwdKey(game, mode, relPath)).apply()
    }

    private fun migrateRememberedPassword(game: TargetGame, mode: AccountMode, oldRel: String, newRel: String) {
        val existing = getRememberedPassword(game, mode, oldRel) ?: return
        removeRememberedPassword(game, mode, oldRel)
        saveRememberedPassword(game, mode, newRel, existing)
    }

    private fun migrateFolderPasswords(game: TargetGame, mode: AccountMode, oldFolderRel: String, newFolderRel: String) {
        val oldPrefix = "${game.dirName}|${mode.dirName}|$oldFolderRel/"
        val newPrefix = "${game.dirName}|${mode.dirName}|$newFolderRel/"
        val editor = localKeyPrefs.edit()
        localKeyPrefs.all.forEach { (k, v) ->
            if (k.startsWith(oldPrefix) && v is String) {
                val suffix = k.removePrefix(oldPrefix)
                editor.remove(k)
                editor.putString("$newPrefix$suffix", v)
            }
        }
        editor.apply()
    }

    private fun pwdKey(game: TargetGame, mode: AccountMode, relPath: String) =
        "${game.dirName}|${mode.dirName}|$relPath"

    // --- Supercell ID (high, low) -> Player Tag (#...) & AES-256-GCM ---

    fun computePlayerTag(highId: Long, lowId: Long): String {
        var id = lowId * 256L + highId
        if (id <= 0L) return ""
        val sb = StringBuilder()
        while (id > 0L) {
            val rem = (id % 14L).toInt()
            sb.append(TAG_ALPHABET[rem])
            id /= 14L
        }
        return "#" + sb.reverse().toString()
    }

    fun decodePlayerTag(tag: String): Pair<Long, Long>? {
        val clean = tag.trim().uppercase().removePrefix("#")
        if (clean.isEmpty()) return null
        var id = 0L
        for (ch in clean) {
            val idx = TAG_ALPHABET.indexOf(ch)
            if (idx < 0) return null
            id = id * 14L + idx
        }
        if (id <= 0L) return null
        return Pair(id % 256L, id / 256L)
    }

    private fun stripScidKeysFromStorageXml(xmlBytes: ByteArray): ByteArray = runCatching {
        var text = xmlBytes.toString(Charsets.UTF_8)
        for (key in SCID_STORAGE_KEYS) {
            val quoted = Regex.escape(key)
            text = text.replace(Regex("""[ \t]*<\w+\s+name="$quoted"[^>]*/>[ \t]*\r?\n?"""), "")
            text = text.replace(Regex("""[ \t]*<(\w+)\s+name="$quoted"[^>]*>[\s\S]*?</\1>[ \t]*\r?\n?"""), "")
        }
        text.toByteArray(Charsets.UTF_8)
    }.getOrDefault(xmlBytes)

    private fun encryptAesGcm(plain: ByteArray, password: String): String {
        val rng = SecureRandom()
        val salt = ByteArray(16).apply { rng.nextBytes(this) }
        val iv = ByteArray(12).apply { rng.nextBytes(this) }
        val key = deriveKey(password, salt)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val cipherBytes = cipher.doFinal(plain)

        val packed = ByteArray(salt.size + iv.size + cipherBytes.size)
        System.arraycopy(salt, 0, packed, 0, salt.size)
        System.arraycopy(iv, 0, packed, salt.size, iv.size)
        System.arraycopy(cipherBytes, 0, packed, salt.size + iv.size, cipherBytes.size)
        return Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    private fun decryptAesGcm(encoded: String, password: String): ByteArray {
        val packed = Base64.decode(encoded, Base64.NO_WRAP)
        val salt = packed.copyOfRange(0, 16)
        val iv = packed.copyOfRange(16, 28)
        val cipherBytes = packed.copyOfRange(28, packed.size)
        val key = deriveKey(password, salt)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(cipherBytes)
    }

    private fun deriveKey(password: String, salt: ByteArray): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_LENGTH_BITS)
        return SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
    }

    private fun parseScidHint(prefsDir: File): String = runCatching {
        val scidFiles = listOf(
            "com.supercell.id.util.SharedDataStorage.xml",
            "com.supercell.id.scid_plugin.ScidPlugin.xml"
        )
        val emailRegex = Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}")
        for (name in scidFiles) {
            val f = File(prefsDir, name)
            if (!f.exists()) continue
            val raw = f.readText()
            val match = emailRegex.find(raw)
            if (match != null) return@runCatching match.value.substringBefore("@")
        }
        ""
    }.getOrDefault("")

    private fun parsePlaintextTokenXml(xmlFile: File): Pair<Long, Long>? = runCatching {
        var higher: Long? = null
        var lower: Long? = null
        FileInputStream(xmlFile).use { fis ->
            val parser = Xml.newPullParser()
            parser.setInput(fis, "UTF-8")
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG && parser.name == "string") {
                    val key = parser.getAttributeValue(null, "name")
                    val valStr = parser.nextText()
                    when (key) {
                        "higher_env3" -> higher = valStr.toLongOrNull()
                        "lower_env3" -> lower = valStr.toLongOrNull()
                    }
                }
                event = parser.next()
            }
        }
        if (higher != null && lower != null) Pair(higher!!, lower!!) else null
    }.getOrNull()

    private fun parseAccountHeader(
        file: File,
        mode: AccountMode,
        parentRelPath: String,
        clones: List<CloneProfile>
    ): VaultEntry? = runCatching {
        val json = JSONObject(file.readText())
        val name = json.optString("name", file.nameWithoutExtension)
        val activeIds = clones.filter { it.activeAccountName == name }.map { it.userId }
        val recoveryObj = json.optJSONObject("recoveryInfo")
        VaultEntry(
            name = name,
            isDirectory = false,
            mode = mode,
            relativePath = buildRelPath(parentRelPath, file.name),
            playerTag = json.optString("tag", ""),
            note = json.optString("note", ""),
            accountType = json.optString("type", ""),
            isEncrypted = json.optBoolean("encrypted", true),
            activeOnCloneIds = activeIds,
            lastPlayedAt = json.optLong("lastPlayedAt", 0L),
            recoverySummary = if (recoveryObj != null) formatRecoverySummary(recoveryObj) else ""
        )
    }.getOrNull()

    private fun collectAccountsRecursive(
        root: File,
        current: File,
        mode: AccountMode,
        clones: List<CloneProfile>,
        out: MutableList<VaultEntry>
    ) {
        current.listFiles()?.forEach { f ->
            if (f.isDirectory && !f.name.startsWith(".")) {
                collectAccountsRecursive(root, f, mode, clones, out)
            } else if (f.isFile && f.extension == "nxb") {
                val relParent = current.relativeTo(root).path.replace("\\", "/")
                parseAccountHeader(f, mode, relParent, clones)?.let { out.add(it) }
            }
        }
    }

    private fun countAccountsRecursive(dir: File): Int {
        var count = 0
        dir.listFiles()?.forEach { f ->
            if (f.isDirectory && !f.name.startsWith(".")) count += countAccountsRecursive(f)
            else if (f.isFile && f.extension == "nxb") count++
        }
        return count
    }

    private fun resolveSafeDir(game: TargetGame, mode: AccountMode, relPath: String): File {
        val root = getGameModeRoot(game, mode)
        if (relPath.isBlank()) return root
        val dir = File(root, relPath).canonicalFile
        require(dir.path.startsWith(root.canonicalPath)) { "Path tidak valid." }
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    private fun resolveSafeFile(game: TargetGame, mode: AccountMode, relPath: String): File {
        val root = getGameModeRoot(game, mode)
        val file = File(root, relPath).canonicalFile
        require(file.path.startsWith(root.canonicalPath)) { "Path tidak valid." }
        return file
    }

    private fun buildDeviceRecoveryJson(): JSONObject {
        val now = SimpleDateFormat("yyyy-MM-dd HH:mm:ss z", Locale.US).format(Date())
        val device = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        val os = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        val tz = TimeZone.getDefault().id
        val locale = Locale.getDefault()
        val country = runCatching {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? android.telephony.TelephonyManager
            val iso = tm?.networkCountryIso?.takeIf { it.isNotBlank() }
                ?: tm?.simCountryIso?.takeIf { it.isNotBlank() }
            if (iso != null) Locale("", iso.uppercase(Locale.US)).displayCountry
            else locale.displayCountry
        }.getOrDefault(locale.displayCountry)

        return JSONObject().apply {
            put("recordedAt", now)
            put("device", device)
            put("os", os)
            put("country", country.ifBlank { locale.country })
            put("timezone", tz)
            put("locale", locale.toString())
        }
    }

    private fun formatRecoverySummary(obj: JSONObject): String = listOf(
        "Tanggal Rekam: ${obj.optString("recordedAt", "-")}",
        "Perangkat: ${obj.optString("device", "-")}",
        "OS: ${obj.optString("os", "-")}",
        "Negara/Lokasi: ${obj.optString("country", "-")} (${obj.optString("timezone", "-")})"
    ).joinToString("\n")

    private fun buildRelPath(parent: String, child: String): String =
        if (parent.isBlank()) child else "$parent/$child"

    private fun sanitizeName(raw: String): String =
        raw.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_")

    private fun escapeXml(raw: String): String = raw
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}