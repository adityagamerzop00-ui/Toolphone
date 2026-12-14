# Play Store notes for an always-on mic app

- Foreground service type `microphone`: declare it in Play Console (App content → Foreground service permissions) with a video showing the user turning listening on and the persistent notification.
- Prominent disclosure before asking for the mic: say the app listens continuously for the wake word, that wake-word detection is offline on the device, and that only the command after the wake word is sent to Hermes / the speech recognizer.
- Privacy policy URL is required (mic, Google Drive backup, provider keys).
- Data safety form: audio (processed on device, commands sent to the user's own Hermes server), Drive backup to the user's own account.
- REQUEST_IGNORE_BATTERY_OPTIMIZATIONS is restricted by policy; justify it (always-on voice assistant) or remove it and send users to settings instead.
- Google Drive `drive.appdata` scope needs OAuth consent screen verification for a public release.
- Keep the MIT notice for Hermes Agent and the NOTICE file in the app (About screen).
- No "Jarvis" in the app name, icon or listing; no Marvel art.
