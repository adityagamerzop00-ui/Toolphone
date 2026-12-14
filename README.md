# Hermes Voice (working name)

## v0.2: works on its own (no Termux)
- Built-in AI brain: your free Gemini key (Groq optional backup). Phone tools: reminders (spoken), open apps, YouTube, Google search, torch, remember facts.
- Human voice: Gemini text-to-speech (pick a voice); falls back to the phone's best voice.
- Conversation mode: after the wake word it stays awake N minutes (default 10), no need to repeat it. Say "bas" / "bye" to end.
- Any wake word (fuzzy match, e.g. Jarvis/jervis). Hermes Agent server is still available as the advanced brain.
- Builds are signed with a fixed test key (app/debug.p12) so new APKs install over old ones. Not for Play Store.

# Hermes Voice (working name — brand TBD)

Android voice front end for **Hermes Agent**. Say your own wake word, give a command,
Hermes does it with its tools, and the phone speaks the reply. Runs 24x7, even when locked.

## MVP (this version)
- Always-on **microphone foreground service** + wake lock + start on boot
- **Custom wake word** typed by the user (Friday, Max, Bhai…), offline via Vosk (English-India or Hindi model, downloaded once on first start)
- "Friday" → beep → speak command, or say it in one go: "Friday check my GitHub"
- Command → **Hermes API server** (`/v1/chat/completions`, session kept with `X-Hermes-Session-Id`)
- Reply → Android **TTS** in Hindi or English
- HyperOS helpers: battery "No restrictions" and Autostart buttons

## Set up Hermes (Termux on the same phone)
Add to `~/.hermes/.env`:
```
API_SERVER_ENABLED=true
API_SERVER_KEY=pick-a-long-random-key
```
Then run `hermes gateway`. It listens on `http://127.0.0.1:8642`.
In the app: server URL `http://127.0.0.1:8642`, API key = the same key. Tap **Test Hermes connection**.
Hermes on a PC/VPS works too: put its URL instead (use HTTPS or a VPN for anything public — the key gives terminal access).

Keep Termux alive too: `termux-wake-lock`, and give Termux the same battery/autostart settings.

## Build the APK (no Android Studio needed)
1. Create an empty GitHub repo and push this folder to `main`.
2. GitHub → Actions → **Build APK** runs automatically.
3. Download `hermes-voice-debug-apk` from the run, unzip, install.

## On HyperOS (Redmi K50i)
1. Open app → set wake word, language, server, key → **Start listening 24x7** → allow mic + notifications.
2. **Battery: No restrictions** and **Autostart: ON**.
3. Recents → long-press the app → lock icon.

## Known limits (MVP)
- Android can block a mic service from starting at boot. If so you'll see "Tap to resume listening"; one tap fixes it.
- The command step uses the phone's speech recognizer (Google). It's best online.
- Wake word must be a word the Vosk model knows. For Hindi words in Hindi mode, add the Devanagari spelling too: `bhai, भाई`.
- Not tested on a phone yet.

## Next phases (from SPEC.md)
1. First-launch installer: built-in Linux prefix + Hermes install + provider key screen (Gemini / OpenRouter / Nous Portal)
2. Google Drive `appDataFolder` backup of `~/.hermes` (own OAuth client)
3. File editing by voice with spoken confirmation
4. Hermes reminders → notification + spoken alert while locked
5. Release signing + Play Store disclosures (see PLAY_STORE_NOTES.md)
