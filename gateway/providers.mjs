const geminiBase = "https://generativelanguage.googleapis.com/v1beta";
const openaiBase = "https://api.openai.com/v1";
const claudeBase = "https://api.anthropic.com/v1";
const routerBase = "https://openrouter.ai/api/v1";

export class ApiError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

const bearer = (secret) => ({ Authorization: "Bearer " + secret });
const geminiHeaders = (secret) => ({ "x-goog-api-key": secret });
const claudeHeaders = (secret) => ({ "x-api-key": secret, "anthropic-version": "2023-06-01" });
const model = (id, label = id) => ({ id, label });

function openAIChatModel(id) {
  return /^(gpt-|o[134](?:-|$))/.test(id) &&
    !/(?:image|realtime|audio|tts|transcrib|whisper|embedding|moderation|instruct|codex)/.test(id);
}

function geminiChatModel(item) {
  return item.supportedGenerationMethods?.includes("generateContent") &&
    !/(?:embed|imagen|image|live|native-audio|tts|robotics|omni|veo)/i.test(item.name);
}

export function adapters(fetcher = fetch) {
  async function request(url, headers, body) {
    let response;
    try {
      response = await fetcher(url, {
        method: body ? "POST" : "GET",
        headers: { ...headers, ...(body ? { "Content-Type": "application/json" } : {}) },
        ...(body ? { body: JSON.stringify(body) } : {}),
        redirect: "error",
        signal: AbortSignal.timeout(90_000),
      });
    } catch {
      throw new ApiError(502, "The provider could not be reached. Try again.");
    }
    if (!response.ok) {
      const messages = {
        401: "The provider rejected the API key.",
        403: "The key lacks access to this provider or model.",
        429: "The provider reported a rate limit or exhausted quota.",
      };
      await response.body?.cancel();
      throw new ApiError(response.status, messages[response.status] ?? "The provider rejected the request.");
    }
    try {
      return await response.json();
    } catch {
      throw new ApiError(502, "The provider returned an invalid response.");
    }
  }

  async function geminiModels(secret) {
    const found = [];
    let page = "";
    do {
      const url = new URL(geminiBase + "/models");
      url.searchParams.set("pageSize", "100");
      if (page) url.searchParams.set("pageToken", page);
      const response = await request(url, geminiHeaders(secret));
      found.push(...(response.models ?? []).filter(geminiChatModel)
        .map((item) => model(item.name.replace(/^models\//, ""), item.displayName)));
      page = response.nextPageToken ?? "";
    } while (page && found.length < 500);
    return found;
  }

  async function claudeModels(secret) {
    const found = [];
    let after = "";
    do {
      const url = new URL(claudeBase + "/models");
      url.searchParams.set("limit", "100");
      if (after) url.searchParams.set("after_id", after);
      const response = await request(url, claudeHeaders(secret));
      found.push(...(response.data ?? []).map((item) => model(item.id, item.display_name)));
      after = response.has_more ? response.last_id : "";
    } while (after && found.length < 500);
    return found;
  }

  return {
    openai: {
      name: "OpenAI",
      async models(secret) {
        const response = await request(openaiBase + "/models", bearer(secret));
        return (response.data ?? []).filter((item) => openAIChatModel(item.id)).map((item) => model(item.id));
      },
      async chat(secret, id, messages) {
        const response = await request(openaiBase + "/responses", bearer(secret), {
          model: id, input: messages, store: false, max_output_tokens: 2048,
        });
        return (response.output ?? []).flatMap((item) => item.content ?? [])
          .filter((part) => part.type === "output_text" || part.type === "refusal")
          .map((part) => part.text ?? part.refusal).join("\n");
      },
    },
    gemini: {
      name: "Google Gemini",
      models: geminiModels,
      async chat(secret, id, messages) {
        const response = await request(geminiBase + "/models/" + encodeURIComponent(id) + ":generateContent", geminiHeaders(secret), {
          contents: messages.map((item) => ({ role: item.role === "assistant" ? "model" : "user", parts: [{ text: item.content }] })),
          generationConfig: { maxOutputTokens: 2048 },
        });
        return (response.candidates?.[0]?.content?.parts ?? []).filter((part) => !part.thought).map((part) => part.text ?? "").join("\n");
      },
    },
    anthropic: {
      name: "Anthropic",
      models: claudeModels,
      async chat(secret, id, messages) {
        const response = await request(claudeBase + "/messages", claudeHeaders(secret), { model: id, max_tokens: 2048, messages });
        return (response.content ?? []).filter((item) => item.type === "text").map((item) => item.text).join("\n");
      },
    },
    openrouter: {
      name: "OpenRouter",
      async models(secret) {
        await request(routerBase + "/key", bearer(secret));
        const response = await request(routerBase + "/models", bearer(secret));
        return (response.data ?? []).filter((item) => item.architecture?.output_modalities?.includes("text"))
          .map((item) => model(item.id, item.name));
      },
      async chat(secret, id, messages) {
        const response = await request(routerBase + "/chat/completions", bearer(secret), { model: id, max_tokens: 2048, messages });
        return response.choices?.[0]?.message?.content ?? "";
      },
    },
  };
}
