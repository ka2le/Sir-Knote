<p align="center">
  <img src="docs/assets/sir-knote.svg" width="120" alt="Sir Knote's bow-tied notebook icon">
</p>

# Sir Knote

**A notebook with an on-device AI assistant.** Write notes, organise lists, and chat with local models on your Android phone.

[**Download the APK**](https://github.com/ka2le/Sir-Knote/releases/latest/download/SirKnote.apk) · [Release notes](https://github.com/ka2le/Sir-Knote/releases) · [Report an issue](https://github.com/ka2le/Sir-Knote/issues)

Android 9+ · ARM64 · Kotlin & Jetpack Compose

## A place for thoughts and the work around them

- **Notes and lists.** Text, photos, checklists, coloured sections, pinned entries, search, manual ordering, and Undo/Redo.
- **Tags that grow with your notebook.** Define categories and matching instructions, add simple subject tags, filter by several tags, or ask local AI to find shared themes across notes.
- **Short AI summaries.** Keep the original text and switch the overview to concise summaries when you want to scan quickly.
- **Chat with your own models.** Open `.litertlm` or single-file `.gguf` models, keep a model library, and use notes as context. Compatible models can use multi-token prediction.
- **AI where you write.** Ask about a note, apply an instruction, extract tasks, or sort a shopping list. The prompt library is editable.
- **Lists with a purpose.** Shopping lists with store order, numbered storage boxes, and book notes with passage references.
- **Optional connections.** Link selected Google Keep notes and lists, connect a compatible Readwing installation, or sign into the app's ChatGPT connection.

The interface uses a charcoal notebook palette, sage accents, Instrument Sans, IBM Plex Mono, and a custom set of stationery-inspired icons.

<p align="center">
  <img src="docs/assets/storage-list.png" width="300" alt="Sir Knote's numbered storage list, showing fictional example boxes">
</p>

## Notebook update in 0.7

Search shows the matching checklist item and its checkmark. The result opens at the match, keeping the query for your return. Long titles keep their distinguishing words. Undo separates typing sessions when you leave a note and come back.

Use the chevrons to fold sections. The Checked group distinguishes blank rows and shows the original section for duplicate items. Storage lists switch between box cards and editable sections. Choose from 20 colors for notes, tags and dividers. Meals and Pantry can connect to Äta?, shopping lists can use custom store orders, and Deep Copy and Deep Paste let you review structured list changes before applying them. A Deep Copy can include metadata and saved versions. Review its contents before sharing.

Choose **Floating note** or **Floating checklist** in the editor menu to work over another app. This optional mode requests Android's overlay permission. Closing the window returns you to the same editor.

The [browser notebook](https://ka2le.github.io/SirKnote/) saves notes locally in your browser. [Browser source and supported features](https://github.com/ka2le/SirKnote). Local models and Android provider connections stay on the phone.

## Install

1. Download **[SirKnote.apk](https://github.com/ka2le/Sir-Knote/releases/latest/download/SirKnote.apk)** on your phone.
2. Open it and allow installation from your browser or file manager if Android asks.
3. Launch **Sir Knote** for Notes or **Sir Knote Chat** for Chat. Both launchers use the same notebook and settings.

The APK supports **64-bit ARM phones running Android 9 or later**. It does not include model weights. Notes work without a model; AI features need a compatible local model or the optional cloud connection. Model files can be several gigabytes and need additional memory while running.

Release assets include a SHA-256 checksum. On Windows, compare it with `Get-FileHash .\SirKnote.apk -Algorithm SHA256`; on Linux, use `sha256sum -c SHA256SUMS.txt` in the download folder.

## Start using local AI

Open the sliders button for **Settings**, then open **Models** from the model row. Select a model file already on your phone, or choose a download folder and use the built-in catalog. If Android will not let you select the Downloads root, create a subfolder such as `Downloads/Models`.

Keep the app open during a model download. Catalog downloads check the expected size and SHA-256. Select a saved model to load it; model compatibility and available phone memory determine what can run. Model weights remain subject to their publishers' licenses.

Long-press a note to pin, copy, delete, or drag it into order. Use **Filter** for tags and **Sort** for the overview order. The tag library supports both configured categories and loose subject tags. The public build starts with generic categories and fictional storage examples; the sample lists are imported only when requested.

## Data and connections

Notes, chats, model references, and settings are stored on your phone. Local inference runs on the device. Sir Knote does not require a developer-hosted server for local use.

Network access is used when you download models or enable a connection:

| Feature | What leaves the device |
| --- | --- |
| Local chat and local note actions | Inference stays on the phone. |
| Model downloads | Requests go to the model's hosting service. |
| ChatGPT connection | Requests and the context you include go to the connected service. |
| Google Keep | Linked content is synchronised with your Google account through an unofficial Keep interface. Google's changes feed can contain unrelated entries; the app discards entries outside the linked scope. |
| Readwing | Linked book lists and reading notes are shared locally through a package- and certificate-checked Android provider. |

ChatGPT credentials and Keep credentials/checkpoints use Android Keystore-backed encrypted storage. Android app backup is disabled. Credentials are supplied by each user after installation; this repository and its APK contain no bundled account credentials, private signing keys, personal notebook data, or personal tag definitions.

Google Keep integration uses `gkeepapi` and `gpsoauth` and can be affected by upstream changes. The optional helper in [`tools/keep_master_token.py`](tools/keep_master_token.py) exchanges credentials locally; treat its output as a password. Readwing integration requires the expected companion package and signing certificate. A separately signed fork needs its own compatible trust setup.

## Build from source

Use **JDK 17 or 21**, Android SDK **36**, NDK **28.2.13676358**, and CMake **3.31.6**. The project uses Gradle **8.13** through the included wrapper and embeds Python **3.11** with Chaquopy. Install a supported host Python if Chaquopy requests one during setup.

1. Clone the repository and open it in Android Studio, or set `JAVA_HOME` and point `ANDROID_HOME` to your Android SDK.
2. Install the SDK, NDK, and CMake versions listed above. Alternatively, set `sdk.dir` in your own ignored `local.properties`.
3. Build and run the JVM checks:

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
```

On Windows, use `gradlew.bat` or run `./build.ps1` to copy the resulting APK to `dist/SirKnote.apk`. The first build needs internet access for Gradle and Maven/Python dependencies. Native llama.cpp sources, [pinned LiteRT and SentencePiece inputs](third_party/PREFIX.md), LiteRT-LM C API headers/binaries and CommonMark JARs are included under `third_party` and `app/src/main/jniLibs`.

The standard debug build uses Android's local development key. To produce a signed release, supply these environment variables using a private keystore outside the repository:

| Variable | Value |
| --- | --- |
| `SIRKNOTE_KEYSTORE` | Absolute path to your keystore |
| `SIRKNOTE_STORE_PASSWORD` | Keystore password |
| `SIRKNOTE_KEY_ALIAS` | Signing alias |
| `SIRKNOTE_KEY_PASSWORD` | Signing-key password |

Then run `./gradlew :app:assembleRelease`. Without those variables, the release APK is unsigned. Keep your release key for future updates; Android requires matching signatures when updating an installed app. Do not commit credentials, model weights, local databases, or signing material.

## Source map

| Path | Contents |
| --- | --- |
| `app/src/main/java/dev/kalle/aichat` | Compose UI, notebook storage, chat, model management, and optional connections |
| `app/src/main/cpp` | Native llama.cpp and LiteRT-LM bridges |
| `app/src/main/python` | Google Keep bridge |
| `app/src/test` | JVM tests for prompts, state, ordering, protocols, and model download handling |
| `app/src/androidTest` | Device checks and synthetic workflow fixtures |
| `app/src/main/assets/licenses` | Bundled dependency and font notices |
| `third_party` | Pinned native sources, headers, libraries, and upstream notices |

## Credits

Built with Jetpack Compose, llama.cpp, LiteRT-LM, Chaquopy, CommonMark, OkHttp, gkeepapi, and gpsoauth. Typography: Instrument Sans and IBM Plex Mono. Third-party components retain their respective licenses; their notices are included with the source and packaged app.

Sir Knote is an independent project. Optional third-party connections are not endorsements by their service providers.

## Previous updates

[December 8 changes](RELEASE-2026-12-08.md) · [December 3 changes](docs/RELEASE-2026-12-03.md)
