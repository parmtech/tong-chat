import { createServer } from "node:http";
import { createCipheriv, createDecipheriv, randomBytes, randomUUID, timingSafeEqual } from "node:crypto";
import { mkdirSync, readFileSync, renameSync, writeFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { adapters, ApiError } from "./providers.mjs";

const MAX_BODY = 256 * 1024;

export function createGateway({ token, vaultKey, file, upstream = adapters() }) {
  if (typeof token !== "string" || token.length < 32) throw Error("TONG_CHAT_TOKEN must have at least 32 characters.");
  if (!Buffer.isBuffer(vaultKey) || vaultKey.length !== 32) throw Error("TONG_CHAT_VAULT_KEY must decode to 32 bytes.");
  const expected = Buffer.from("Bearer " + token);
  let state = { keys: [], preferences: {} };
  try {
    state = JSON.parse(readFileSync(file, "utf8"));
  } catch (error) {
    if (error.code !== "ENOENT") throw error;
  }

  function mutate(edit) {
    const next = structuredClone(state);
    edit(next);
    mkdirSync(dirname(file), { recursive: true, mode: 0o700 });
    const temp = file + ".tmp";
    writeFileSync(temp, JSON.stringify(next), { mode: 0o600 });
    renameSync(temp, file);
    state = next;
  }

  function seal(secret, id) {
    const iv = randomBytes(12);
    const cipher = createCipheriv("aes-256-gcm", vaultKey, iv);
    cipher.setAAD(Buffer.from(id));
    const data = Buffer.concat([cipher.update(secret, "utf8"), cipher.final()]);
    return Buffer.concat([iv, cipher.getAuthTag(), data]).toString("base64");
  }

  function open(stored, id) {
    const data = Buffer.from(stored, "base64");
    const cipher = createDecipheriv("aes-256-gcm", vaultKey, data.subarray(0, 12));
    cipher.setAAD(Buffer.from(id));
    cipher.setAuthTag(data.subarray(12, 28));
    return Buffer.concat([cipher.update(data.subarray(28)), cipher.final()]).toString("utf8");
  }

  function prefs(id) {
    return state.preferences[id] ?? { enabled: false, preferred: "", backup: true };
  }

  function verified(id) {
    return state.keys.filter((key) => key.provider === id && key.verified);
  }

  function send(response, status, payload) {
    response.writeHead(status, {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
      "X-Content-Type-Options": "nosniff",
    });
    response.end(JSON.stringify(payload));
  }

  function provider(id) {
    if (!Object.hasOwn(upstream, id)) throw new ApiError(404, "Unknown provider.");
    return upstream[id];
  }

  function listProviders() {
    return Object.keys(upstream).map((id) => ({
      id,
      name: upstream[id].name,
      ...prefs(id),
      enabled: prefs(id).enabled && verified(id).length > 0,
      keys: state.keys.filter((key) => key.provider === id)
        .map(({ id, label, suffix, verified }) => ({ id, label, suffix, verified })),
    }));
  }

  function listModels() {
    return Object.keys(upstream).flatMap((providerId) => {
      if (!prefs(providerId).enabled) return [];
      const merged = new Map(verified(providerId).flatMap((key) => key.models).map((item) => [item.id, item]));
      return [...merged.values()].map((item) => ({ ...item, provider: providerId, providerName: upstream[providerId].name }));
    });
  }

  async function addKey(body) {
    const { provider: id, secret, label } = body;
    const source = provider(id);
    if (typeof secret !== "string" || !secret.trim() || secret.length > 2500 || /[\r\n]/.test(secret)) {
      throw new ApiError(400, "Enter a valid API key.");
    }
    if (typeof label !== "string" || label.trim().length > 80) throw new ApiError(400, "Enter a shorter key label.");
    const raw = secret.trim();
    const models = await source.models(raw);
    const keyId = randomUUID();
    mutate((next) => {
      const existing = next.keys.filter((key) => key.provider === id);
      if (existing.some((key) => open(key.secret, key.id) === raw)) {
        throw new ApiError(409, "This key was already added.");
      }
      next.keys.push({ id: keyId, provider: id, label: label.trim() || "Key " + (existing.length + 1),
        suffix: raw.slice(-4), verified: true, models, secret: seal(raw, keyId) });
      if (!existing.some((key) => key.verified)) {
        next.preferences[id] = { ...prefs(id), enabled: true, preferred: keyId };
      }
    });
    return { models: models.length };
  }

  function removeKey(id) {
    const found = state.keys.find((key) => key.id === id);
    if (!found) throw new ApiError(404, "Key not found.");
    mutate((next) => {
      next.keys = next.keys.filter((key) => key.id !== id);
      const remaining = next.keys.filter((key) => key.provider === found.provider && key.verified);
      const previous = prefs(found.provider);
      next.preferences[found.provider] = {
        ...previous, enabled: previous.enabled && remaining.length > 0,
        preferred: previous.preferred === id ? remaining[0]?.id ?? "" : previous.preferred,
      };
    });
  }

  function updateProvider(id, body) {
    provider(id);
    const keys = verified(id);
    if (body.enabled === true && !keys.length) throw new ApiError(409, "Add a verified key before enabling this provider.");
    if (body.preferred && !keys.some((key) => key.id === body.preferred)) throw new ApiError(400, "Choose a verified key from this provider.");
    mutate((next) => {
      next.preferences[id] = {
        enabled: typeof body.enabled === "boolean" ? body.enabled : prefs(id).enabled,
        preferred: typeof body.preferred === "string" ? body.preferred : prefs(id).preferred,
        backup: typeof body.backup === "boolean" ? body.backup : prefs(id).backup,
      };
    });
  }

  function invalidateKey(key) {
    mutate((next) => {
      const stored = next.keys.find((item) => item.id === key.id);
      if (!stored) return;
      stored.verified = false;
      const remaining = next.keys.filter((item) => item.provider === key.provider && item.verified);
      next.preferences[key.provider] = { ...prefs(key.provider),
        enabled: prefs(key.provider).enabled && remaining.length > 0,
        preferred: prefs(key.provider).preferred === key.id ? remaining[0]?.id ?? "" : prefs(key.provider).preferred,
      };
    });
  }

  async function chat(body) {
    const source = provider(body.provider);
    const preference = prefs(body.provider);
    if (!preference.enabled) throw new ApiError(409, "Enable this provider before sending a message.");
    if (!Array.isArray(body.messages) || !body.messages.length || body.messages.length > 50 ||
        body.messages.some((item) => !item || !["user", "assistant"].includes(item.role) ||
          typeof item.content !== "string" || !item.content.trim() || item.content.length > 30_000) ||
        body.messages[0].role !== "user" || body.messages.at(-1).role !== "user") {
      throw new ApiError(400, "Send a valid conversation ending with a user message.");
    }
    const messages = body.messages.map(({ role, content }) => ({ role, content }));
    const available = verified(body.provider).filter((key) => key.models.some((item) => item.id === body.model));
    if (!available.length) throw new ApiError(409, "This model has no verified key. Choose another model.");
    const primary = available.find((key) => key.id === preference.preferred);
    if (!preference.backup && preference.preferred && !primary) {
      throw new ApiError(409, "The primary key has no access to this model. Enable backup routing or change the primary key.");
    }
    const ordered = primary ? [primary, ...available.filter((key) => key.id !== primary.id)] : available;
    const attempt = preference.backup ? ordered : ordered.slice(0, 1);
    let lastError;
    for (const key of attempt) {
      if (!state.keys.some((current) => current.id === key.id && current.verified) || !prefs(body.provider).enabled) continue;
      try {
        const text = await source.chat(open(key.secret, key.id), body.model, messages);
        if (typeof text !== "string" || !text.trim()) throw new ApiError(502, "The provider returned no text.");
        return { text };
      } catch (error) {
        if (error.status === 401) invalidateKey(key);
        if (![401, 403, 429].includes(error.status)) throw error;
        lastError = error;
      }
    }
    throw lastError ?? new ApiError(409, "The provider or key changed. Refresh the model list.");
  }

  const server = createServer(async (request, response) => {
    try {
      const path = new URL(request.url, "http://localhost").pathname;
      if (path === "/health" && request.method === "GET") return send(response, 200, { ok: true });
      const supplied = Buffer.from(request.headers.authorization ?? "");
      if (supplied.length !== expected.length || !timingSafeEqual(supplied, expected)) {
        return send(response, 401, { error: "The gateway access token is invalid." });
      }
      if (request.method === "GET" && path === "/v1/providers") return send(response, 200, { providers: listProviders() });
      if (request.method === "GET" && path === "/v1/models") return send(response, 200, { models: listModels() });
      if (request.method === "POST" && path === "/v1/keys") return send(response, 201, await addKey(await readBody(request)));
      if (request.method === "POST" && path === "/v1/chat") return send(response, 200, await chat(await readBody(request)));
      if (request.method === "DELETE" && /^\/v1\/keys\/[a-f0-9-]+$/.test(path)) {
        removeKey(path.split("/").at(-1));
        return send(response, 200, { ok: true });
      }
      if (["PATCH", "PUT"].includes(request.method) && /^\/v1\/providers\/[a-z]+$/.test(path)) {
        updateProvider(path.split("/").at(-1), await readBody(request));
        return send(response, 200, { ok: true });
      }
      return send(response, 404, { error: "Endpoint not found." });
    } catch (error) {
      if (error instanceof ApiError) return send(response, error.status, { error: error.message });
      console.error("Gateway operation failed:", error.name);
      return send(response, 500, { error: "The gateway could not complete the operation." });
    }
  });
  server.requestTimeout = 30_000;
  return server;
}

async function readBody(request) {
  const chunks = [];
  let length = 0;
  for await (const chunk of request) {
    length += chunk.length;
    if (length > MAX_BODY) throw new ApiError(413, "This request is too large.");
    chunks.push(chunk);
  }
  try {
    const result = JSON.parse(Buffer.concat(chunks).toString("utf8"));
    if (!result || Array.isArray(result) || typeof result !== "object") throw Error();
    return result;
  } catch {
    throw new ApiError(400, "Invalid JSON request.");
  }
}

if (process.argv[1] && fileURLToPath(import.meta.url) === resolve(process.argv[1])) {
  const server = createGateway({
    token: process.env.TONG_CHAT_TOKEN,
    vaultKey: Buffer.from(process.env.TONG_CHAT_VAULT_KEY ?? "", "base64"),
    file: resolve(process.env.TONG_CHAT_DATA_FILE ?? "./data/vault.json"),
  });
  const port = Number(process.env.PORT ?? 8787);
  server.listen(port, process.env.HOST ?? "127.0.0.1", () => console.log("TONG Chat gateway listening on " + port));
}
