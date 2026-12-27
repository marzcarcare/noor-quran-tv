# Noor Quran TV

Free, fully **offline** Quran player for **Android TV**. The recitation audio comes from a **USB pendrive**; the Quran text, Tamil meaning and word timing are inside the app. No internet, no users/login — only the last playing place is remembered ("Continue").

**Focus mode:** one ayah at a time, big Madinah Mushaf text, each word lights up as Mishary Alafasy recites, Tamil meaning below. Remote: OK = play/pause · hold OK = settings · ◀ ▶ = ayah · ▲ ▼ = surah · Back = home.

## Get it

GitHub → **Releases → Noor Quran TV** → download **NoorQuranTV-USB-Kit.zip** → unzip on the Windows PC → plug in a pendrive (8 GB or more) → run **Make-USB.bat**. It copies the app, downloads Mishary Alafasy (~1.7 GB) and can copy Islam Sobhi's mp3 files from a folder on the PC. `Install-Guide-Tamil-English.txt` on the pendrive explains the TV install.

## Pendrive layout

```
NoorQuranTV.apk
NoorQuranTV/
  Mishary_Alafasy/001.mp3 … 114.mp3   ← must be the QuranicAudio "qdc" files (Make-USB.bat downloads these) so the word timing matches
  Yasser_Al_Dosari/001.mp3 … 114.mp3  ← QuranicAudio "yasser_ad-dussary" files (Make-USB.bat downloads these)
  Islam_Sobhi/001.mp3 … 114.mp3       ← word highlight after a one-time Wi-Fi download; use the Way2Quran files so the timing matches
  Any_Other_Reciter/001.mp3 …         ← also shows, audio only
```

## Files

| File | What it is |
|---|---|
| `app/src/main/assets/index.html` | All the screens (home, focus mode, settings) |
| `app/src/main/java/.../MainActivity.java` | Finds the pendrive, plays the mp3s, remote keys |
| `app/src/main/assets/reciters.json` | Reciter names and which timing file each uses |
| `tools/get-data.mjs` | Build step: takes text/meanings/timing from the phone app's `packs` release |
| `usb/` | Make-USB.bat / .ps1 and the install guide |
| `.github/workflows/build.yml` | Builds the APK + USB kit on every upload to `main` |

## Rules

- **Islam Sobhi word timing** comes from QUA (QUD Technologies). Each TV downloads it once over Wi-Fi, straight from QUA's own GitHub release, and keeps it privately. Never put QUA files in this repo, its releases or on the pendrive without QUA's written permission. The app must stay free, with no ads, and must show the QUA credit (home screen footer).
- **Audio** belongs to the reciters/publishers (QuranicAudio.com for Mishary, Way2Quran for Islam Sobhi). Get their permission before giving pendrives to others; keep the emails.
- **Player:** Media3 ExoPlayer with `FLAG_ENABLE_INDEX_SEEKING`. Many reciters' mp3s are VBR; Android's MediaPlayer only guesses the place when jumping, so the highlight and the voice drift apart. Do not go back to MediaPlayer.
- Version: change only `NQ_VERSION` at the top of `build.yml`.
- Signing: `signing/noortv.keystore` keeps every new APK installable over the old one. Before Google Play, switch to a private key kept in repository secrets.

## Credits

Quran text and QPC Hafs font: King Fahd Glorious Quran Printing Complex · Tamil: Abdul Hameed Baqavi (via Quran.com) · Audio: QuranicAudio.com / Quran.com, Way2Quran · Word timing: Quran.com
