# The Unwritten

An AI role-playing game for Android, built with Kivy and powered by OpenRouter's free models.

You wake up as a character inside an unfinished novel. Three AI voices share the book with you, each one played by a different free model:

- **The Narrator** writes the world and reacts to everything you do.
- **The Editor** is a rival author who thinks you're a mistake. It writes cruel revisions in the margins. You can accept them or spend Ink to strike them out.
- **The Archivist** keeps the story's memory and writes your epilogue if you fall.

To win, find the seven Lost Pages of the original manuscript and write your own ending. You lose if your Ink (your life) or your Coherence (your sanity) runs out.

## Build the APK with GitHub (no computer needed)

1. Create a new GitHub repository and upload every file in this folder, including the hidden `.github/workflows/build-apk.yml` file.
2. Open the repo's **Actions** tab. The "Build Android APK" workflow starts by itself on each push to `main` (or tap **Run workflow**).
3. The first build takes about 20-40 minutes. Later builds are faster because the downloads are cached.
4. When it turns green, open the run and download **the-unwritten-apk** under Artifacts. It's a zip with the `.apk` inside.
5. On your phone, open the APK and allow "install unknown apps" for your browser or file manager if Android asks.

## First run

The app opens Settings. Paste your OpenRouter key (`sk-or-...`), tap **Save key**, then **Test key**. Tap **Refresh free models** to load the current list of free models. Gemma and Nemotron models are skipped on purpose.

## Calls and failures

- A normal turn uses 1 call. The Editor's interruptions and the Archivist's memory work occasionally add 1 more.
- The app counts calls against your daily limit (default 1000, set in Settings) and resets at midnight UTC, which is when OpenRouter resets free limits.
- If a model is rate-limited, overloaded, renamed, slow, or replies in the wrong format, the next voice's model takes over automatically. A turn tries at most 4 models.
- A bad key, a used-up daily quota, or no connection stops the turn with a clear message and a **Try again** button. Nothing changes in your story until a turn succeeds.
- The game autosaves after every turn and keeps a backup of the previous save.

## Files

- `main.py` is the Kivy interface.
- `engine.py` holds the game rules, prompts, JSON parsing, and save/load. It has no Kivy code.
- `openrouter.py` is the API client, with model discovery, fallbacks, error handling, and the daily counter.
- `buildozer.spec` holds the Android build settings.
