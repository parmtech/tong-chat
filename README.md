# TONG Chat

TONG Chat is an English, matte Android client with text chat, device dictation, and light and dark themes. It connects directly to OpenAI, Google Gemini, Anthropic, and OpenRouter with your own API key.

## Connect with an API key

1. Get a key from the provider. [OpenAI](https://platform.openai.com/api-keys) · [Google Gemini](https://aistudio.google.com/app/apikey) · [Anthropic](https://platform.claude.com/settings/keys) · [OpenRouter](https://openrouter.ai/settings/keys).
2. In TONG Chat, tap **Add API key**, choose the provider, paste the key, and tap **Connect**. The same flow is under **Settings → API providers**.
3. Choose an available model and send a message. If exactly one model is available, TONG Chat selects it for you.

The app supplies the HTTPS provider address and keeps keys encrypted on the device using Android Keystore. You can add several keys per provider and pick a primary and backup under **Key routing**. A provider must be enabled and have at least one verified key to appear in the picker. Provider account permissions, quota, and billing determine which models your key can use.

## Standalone gateway for development

The repository also contains a separate single-user gateway. It is a developer component. The Android app's direct connection flow uses provider keys stored on the device.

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

The standalone gateway listens at `http://127.0.0.1:8787` by default. Its API uses the token configured above.

## Build and test

Open the Android project in Android Studio or use Gradle 9.3.1 with JDK 17 and Android SDK 36.

```sh
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
node --test gateway/server.test.mjs
```

The Android router tests use provider fixtures to verify endpoints, key handling, model gating and chat responses. The standalone gateway test covers its independent key storage and backup routing.

## Chat tools

- **Attach** opens Camera, Upload photo, Upload file and Target. File selection caps size at 100 MB when Android reports it. This build sends supported images and PDFs to compatible OpenAI chat models, with a lower request limit.
- **Text** and **Talking** have separate, searchable model pickers sorted by provider and name. Talking uses OpenAI Realtime or Gemini Live when the enabled key discovers a compatible model. Dictation supplies editable text to the chosen model. Its spoken reply and transcript share the same thread as text replies. Turns are sequential so the next model sees the previous reply.
- **MCP connectors** accept HTTPS Streamable HTTP endpoints with an optional bearer token. Discover tools and approve manual calls with JSON arguments.
- **Target** works through up to six model requests per foreground run. Pause or resume from the chat. Android can notify you when a target completes, needs review or a provider reports a credit or quota error.
- OpenRouter can report a key's configured remaining limit. Backup routing uses eligible provider errors from other providers and can also skip an OpenRouter key whose reported limit is exhausted.

## Next build stages

1. Stream chat responses and add conversation history.
2. Connect image, video, and audio generation to chat, with previews and Android file saving.
3. Add durable goal scheduling, job recovery and push progress.
4. Add selectable live voice models and MCP tool approvals.
