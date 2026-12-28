# VC Browser

A non-root Android app for reading VeraCrypt file containers.
The container can be stored on the phone or on a network drive.

This is an unofficial app and is not affiliated with VeraCrypt.

## Features
- Select a container with the system file picker (for network drives, for example through CIFS Documents Provider)
- Unlock with a password, PIM and keyfiles
- Browse folders
- Tap a file to open it in the default app, without exporting it first
- Long press a file to save it to the phone
- Read-only: the container is never modified

## Supported
- Encryption: AES-256 (XTS)
- Hash: HMAC-SHA-256, HMAC-SHA-512
- File systems: FAT16, FAT32, exFAT, NTFS
- Android 13 or newer (targets Android 17)

## Limitations
- Serpent, Twofish, cipher cascades and other hashes are not supported
- Compressed and EFS-encrypted NTFS files cannot be opened
- Encrypted partitions and system drives cannot be opened
- Containers and files cannot be created

## Installation
1. Open the latest successful run on the Actions tab.
2. Download the `apk` package from the Artifacts section and unzip it.
3. Install the APK. Uninstall the old version before updating, because each build is signed with a new key.

## Security
- The app requests no internet permission
- Screenshots are blocked inside the app
- The app used to open a file (for example, a gallery) may create its own thumbnails or cache
