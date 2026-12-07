# AGENTS.md

This file provides guidance to Codex (Codex.ai/code) when working with code in this repository.

## Project Overview

LianYu (恋语) is an Android AI companion app built with Kotlin and Jetpack Compose. It uses a **feature-based modular architecture** with 16 Gradle modules: 1 `:app` entry, 10 `feature:*` modules, and 5 `core:*` modules.

## Build Commands

```bash
# Debug build
./gradlew assembleDebug

# Release build (requires release.keystore and env vars LIANYU_STORE_PASSWORD / LIANYU_KEY_PASSWORD)
./gradlew assembleRelease

# Check module dependencies
./gradlew app:dependencies --configuration implementation

# Clean build (required after core module changes that affect many dependents)
./gradlew clean assembleDebug
```

Gradle wrapper uses a Tencent mirror (`mirrors.cloud.tencent.com/gradle/gradle-9.4.1-bin.zip`). Dependency repositories are configured to use Alibaba Cloud Maven mirrors first, then Google/MavenCentral.

## Architecture

### Module Layers (strict dependency direction)

```
:app
  └─→ feature:* (backup, chat, companion, groupchat, localmodel, memory, notification, profile, settings, summary)
        └─→ core:* (common, database, domain, network, ui-common)
```

**Critical rules:**
- `:app` is lightweight — only `LianYuApplication`, `MainActivity`, Compose navigation routes, and `ServiceRegistry` bindings. No business logic, ViewModels, or Repositories.
- Feature modules **must not** depend on other feature modules. Cross-feature communication uses `ServiceRegistry` via `core:domain` interfaces, or `core:database` for data.
- Core modules **must not** depend on feature modules.
- `core:domain` has zero dependencies — it defines only interfaces and data classes.
- `core:network` depends on `core:database` (reads API config).
- `core:ui-common` depends on `core:common`.

### Adding a New Module

1. Create module directory under `core/` or `feature/` with `build.gradle.kts`.
2. **Register it** in `settings.gradle.kts` (`include(":feature:newfeature")`).
3. **Add dependency** in `app/build.gradle.kts`.
4. **Add navigation route** in `app/src/main/java/com/lianyu/ai/MainRoute.kt` and `MainScreen.kt`.

### Navigation Routes

Routes are defined in `MainRoute.kt` and registered in `MainScreen.kt`. Current routes include:
- `home`
- `chat/{companionId}`, `chat_detail/{companionId}` (Long)
- `group_chat/{groupId}`, `group_detail/{groupId}` (Long)
- `create`, `edit/{companionId}` (Long), `create_group`
- `roleplay_companions`, `roleplay_settings/{companionId}`, `world_book/{companionId}` (Long)
- `settings`, `general_settings`, `tts_settings`, `thread_settings`, `token_usage`, `live_log`, `theme`, `frame_rate`, `yandere_mode`, `data_backup`
- `memory`, `my_info`

Pass arguments via navigation path parameters, not global state.

## Key Technical Details

### Database (`core:database`)

- Room database, **current version 21**.
- Entities: `CompanionEntity`, `ChatMessage`, `ChatGroup`, `GroupMessage`, `ApiConfig`, `TokenUsage`.
- Long-term memory is not in Room: `feature:memory` (`MemoryStore`) keeps it as files.
- Group member settings (personality, speaking style, background, system prompt, attitude toward the user) are stored per group per member in a DataStore JSON (`GroupMemberProfileStore` in `core:common`): copied from the single-chat companion when the group is created, independent afterwards, edited in the group detail page, included in backups. Name, avatar and age still follow the single-chat companion.
- Summaries live in `feature:summary` (`SummaryManager` implements `SummaryProvider`, one JSON file per companion / per group under `filesDir/summary`). Always on: every 5 rounds the old summary plus the new rounds are rolled into a new summary. Cloud mode summarizes in the background (max 1000 chars); local mode queues it behind the GGUF model (max 400 chars) and the next message waits for it (`localSummaryBusy` / `awaitLocalSummaryIdle`). A failed or timed-out summary keeps the old one and cools down for 5 minutes.

### Cross-Feature Communication (`core:domain`)

- Shared interfaces (`AiServiceProvider`, `CompanionProvider`, `LocalModelProvider`, `MemoryProvider`, `RoleplayProvider`, `SummaryProvider`, `UserProfileProvider`) — consumed by feature modules.
- `ServiceRegistry` (in `core:domain`) is populated by `LianYuApplication.registerServiceProviders`, eliminating feature→feature dependencies.

### Network (`core:network`)

- `AiService.kt` — AI dialogue gateway for the providers in `ApiProvider` (OpenAI, Claude, Gemini, DeepSeek, DashScope, Kimi, Xiaomi MiMo, Zhipu, SiliconFlow, OpenRouter, Groq, iFlytek, and a CUSTOM OpenAI-compatible endpoint).
- `TlsConfig.kt` — 仅允许 TLS 1.2/1.3，禁止明文 HTTP。

### Local AI Model (`feature:localmodel`)

- Runs GGUF models on-device through llama.cpp (`io.github.ljcamargo:llamacpp-kotlin`).
- `LocalModelProviderImpl` implements `LocalModelProvider` and is bound in `ServiceRegistry`; `GgufLocalModel` and `LlamaBackend` wrap the inference engine.
- Cloud vs local is a global mode (`AppSettingsStore.aiModeLocalFlow`, default local, switched on the AI page). Chat, group chat, regenerate, follow-ups, proactive/yandere messages and summaries follow it strictly with no fallback to the other path; the model's enable switch (`gguf_enabled`) only controls loading, not routing.

### UI (`core:ui-common`)

- Theme is WeChat-style dark-first with liquid glass effects.
- Shared components: liquid glass, frosted glass nav, spring animations, shimmer skeletons, WeChat-style chat input bar.

### Background Services (`feature:notification`)

- `CompanionKeepAliveService` is a foreground service (`foregroundServiceType="dataSync"`).
- `BootReceiver` restores scheduled WorkManager tasks on reboot.
- WorkManager uses `ExistingPeriodicWorkPolicy.UPDATE` (not `REPLACE`, which is deprecated).
- All service/receiver declarations in `AndroidManifest.xml` must use **fully qualified class names**.

## Environment & Tooling

- **compileSdk = 36**, **minSdk = 26**, **targetSdk = 35**
- **Kotlin**: 2.2.10 (JVM toolchain 17)
- **JDK**: 17
- **AGP**: 9.2.1
- **Gradle**: 9.4.1
- Release signing config expects `release.keystore` in the project root and environment variables `LIANYU_STORE_PASSWORD` / `LIANYU_KEY_PASSWORD`.
- Version catalog is in `gradle/libs.versions.toml`.

### Environment Constraints (Do Not Modify)

The following environment configurations are **owned by the repository and must not be changed** by individual developers or agents:

| Configuration | File | Rule |
|---------------|------|------|
| Gradle version | `gradle/wrapper/gradle-wrapper.properties` | Locked to the specified version. Do not upgrade or downgrade. |
| Dependency versions | `gradle/libs.versions.toml` | Centralized version catalog only. Hardcoding versions in module `build.gradle.kts` files is prohibited. |
| Maven mirrors | `settings.gradle.kts` | Use the configured Alibaba Cloud / Tencent mirrors. Do not change repositories. |

If a build fails due to environment issues, report it rather than modifying these files.

## Development Notes

- When modifying `core:*` modules, expect cascading rebuilds across all dependent feature modules. Use `./gradlew clean` for large changes.
- If the app crashes on startup with a linker error, verify the native libraries in `app/src/main/jniLibs` (built by CI, arm64-v8a only).
