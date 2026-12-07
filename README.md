# TONG Chat

TONG Chat is an English, matte Android client for multi-provider AI. This first build has chat, device dictation, light and dark themes, and API key management for OpenAI, Google Gemini, Anthropic, and OpenRouter.

## First build

- Add multiple independently verified API keys to each provider. The first verified key enables the provider. You can disable it in Settings.
- Pick a primary key and optionally allow a backup on authorization, access, or quota errors. The picker uses enabled providers and verified keys.
- Send text chat requests through your own gateway. The current conversation and draft are saved on the device.
- The gateway stores provider keys in an AES-GCM vault. Android stores the gateway token using Android Keystore.

The gateway is a single-user service. Keep the access token private and use HTTPS for a phone connecting over the network.

## Run the gateway

With Node.js 22 or later, copy `.env.example` to `.env` inside `gateway/`. Generate independent random values for the access token and vault encryption key.

```sh
node -e "console.log(require('node:crypto').randomBytes(32).toString('hex'))"
node -e "console.log(require('node:crypto').randomBytes(32).toString('base64'))"
```

Use the first output for `TONG_CHAT_TOKEN` and the second for `TONG_CHAT_VAULT_KEY`. Save the vault key separately from the encrypted data.

```sh
cd gateway
node --env-file=.env server.mjs
```

For an Android emulator, use `http://10.0.2.2:8787` in **Settings → Gateway connection** when running the debug build. For a physical phone, use your gateway's HTTPS origin. Add keys in **Settings → API providers**, then choose a chat model.

## Build and test

Open the Android project in Android Studio or use Gradle 9.3.1 with JDK 17 and Android SDK 36.

```sh
./gradlew :app:assembleDebug
node --test gateway/server.test.mjs
```

The gateway test uses local fixture providers and exercises key validation, masked key listings, model gating, backup routing, and deletion of the last verified key.

## Next build stages

1. Stream chat responses and add conversation history.
2. Connect image, video, and audio generation to chat, with previews and Android file saving.
3. Add durable goal scheduling, job recovery and push progress.
4. Add selectable live voice models and MCP tool approvals.
