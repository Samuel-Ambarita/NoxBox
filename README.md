# NoxBox — Multi-Account & Clone Vault (Clash of Clans & Hay Day)

**NoxBox** adalah aplikasi manajemen multi-akun dan multi-clone Android berbasis mesin virtual **BlackBox (`Bcore`)** yang dirancang khusus untuk **Clash of Clans** (`com.supercell.clashofclans`) dan **Hay Day** (`com.supercell.hayday`) tanpa memerlukan akses root.

---

## Fitur Utama

* **Dual Mode (SC ID & Token):** Mengelola akun Supercell ID dan akun Token secara terpisah dengan isolasi sesi & pembersihan key SC ID pada mode Token.
* **Ganti Akun Cepat (Multi-Clone):**
  * **Target Clone Bar (`C0`, `C1`, `C2`, ...):** 1-tap langsung *switch & launch* ke clone yang dipilih.
  * **Buat Akun Baru (Clean & Buka):** Menghapus total sesi lama (`shared_prefs`, `files`, `databases`, `app_webview*`) sebelum membuka game agar akun baru bersih dari sisa sesi SC ID.
  * **Kelola Clone:** Tambah clone, buka, edit nama, clean sesi, dan hapus clone (`C1+`).
* **Capture & Deteksi Otomatis:**
  * Capture sesi aktif dari clone mana saja (`Capture C<id>`).
  * Deteksi otomatis `#Tagar` pemain (`higher_env3`/`lower_env3`), saran nama/email SC ID, dan deteksi duplikat `#Tagar`.
* **Organisasi 50+ Akun:**
  * Sub-folder (buat, rename, hapus), pindah folder satuan maupun massal (*checklist multi-select*).
  * Pencarian global berdasarkan nama, `#tagar`, catatan, folder, atau clone aktif, disertai filter **Semua / SC ID / Token**.
* **Keamanan Vault:**
  * Enkripsi opsional **AES-256-GCM** per akun (`.nxb`) dengan fitur **Ingat Password** di Android Keystore (`EncryptedSharedPreferences`).
  * Penyimpanan persisten di `/storage/emulated/0/NoxBox_Vault/` (aman meskipun aplikasi di-uninstall).
* **Backup, Ekspor & Impor:**
  * Ekspor/Impor backup vault (`.zip`) dan ekspor daftar akun (`.csv`) ke folder `Download`.
  * Impor Token CSV (`Name,ID,PassToken`) lewat tempel teks atau pilih file `.csv`.
* **Sinkronisasi Versi Game:** Deteksi otomatis jika versi Clash of Clans / Hay Day di HP utama lebih baru dari versi di clone.

---

## Struktur Penyimpanan Vault

Seluruh data backup tersimpan di **Penyimpanan Internal** (tanpa root):

```text
/storage/emulated/0/NoxBox_Vault/
├── .nomedia
├── coc/
│   ├── clones_config.json
│   ├── scid/                  # Akun SC ID (.nxb & sub-folder)
│   └── token/                 # Akun Token (.nxb & sub-folder)
└── hayday/
    ├── clones_config.json
    ├── scid/                  # Akun SC ID (.nxb & sub-folder)
    └── token/                 # Akun Token (.nxb & sub-folder)
```

---

## Build & Signing (GitHub Actions)

Build APK dijalankan otomatis melalui [build.yml](.github/workflows/build.yml).

### Repository Secrets untuk Release APK (Agar Update Tidak Bentrok Signature)
Tambahkan 4 secret berikut di **Settings → Secrets and variables → Actions**:
* `KEYSTORE_BASE64` — isi base64 dari file `.jks`
* `KEYSTORE_PASSWORD` — password keystore
* `KEY_ALIAS` — alias key di dalam `.jks`
* `KEY_PASSWORD` — password alias key

> Jika secret di atas belum diisi, workflow akan membangun **Debug APK** (`assembleDebug`).

### Build Lokal (Opsional)
Prasyarat: JDK 21, Android SDK 35, NDK `29.0.13846066`.

```bash
./gradlew assembleDebug
./gradlew assembleRelease
```

---

## Kredit & Lisensi

Dibangun di atas mesin virtual **BlackBox (`Bcore`)** (ALEX502 / niunaijun), Dobby, xDL, dan BlackReflection.  
Lihat [LICENSE](LICENSE) untuk informasi lisensi Apache 2.0.
