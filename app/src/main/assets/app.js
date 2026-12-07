"use strict";

const screen = document.querySelector("#screen");
const status = document.querySelector("#status");
const modal = document.querySelector("#confirmation");
const device = globalThis.Tom;
const pending = new Map();
const allowedPages = new Set(["chat", "settings", "gateway", "providers", "keys", "addKey", "routing", "models"]);
let sequence = 0;
let confirmation = null;
let connected = false;
let providers = [];
let models = [];
let busy = false;
let loading = false;
let page = "chat";
let activeProvider = "";
let generation = 0;

function stored(key, fallback) {
  try { return JSON.parse(localStorage.getItem(key)) ?? fallback; }
  catch { return fallback; }
}

let messages = stored("messages", []);
let selected = stored("model", null);
let draft = stored("draft", "");
let theme = stored("theme", "System");
const deviceTheme = matchMedia("(prefers-color-scheme: dark)");

function save(key, value) {
  try { localStorage.setItem(key, JSON.stringify(value)); }
  catch { /* The session remains usable if local storage is full. */ }
}

function applyTheme(value) {
  theme = value;
  document.documentElement.dataset.theme = value;
  save("theme", value);
  device?.theme(value === "Dark" || (value === "System" && deviceTheme.matches) ? "dark" : "light");
}

applyTheme(theme);
deviceTheme.addEventListener("change", () => applyTheme(theme));

globalThis.tomReceive = (id, result) => {
  const operation = pending.get(id);
  if (!operation) return;
  pending.delete(id);
  if (result.error) operation.reject(new Error(result.error));
  else operation.resolve(result);
};

function nativeCall(method, ...args) {
  if (!device) return Promise.reject(new Error("Open this screen inside TONG Chat for Android."));
  return new Promise((resolve, reject) => {
    const id = String(++sequence);
    pending.set(id, { resolve, reject });
    try { device[method](id, ...args); }
    catch (error) { pending.delete(id); reject(error); }
  });
}

function api(method, path, body) {
  return nativeCall("request", method, path, body ? JSON.stringify(body) : "");
}

function announce(value = "") {
  status.hidden = !value;
  status.textContent = value;
}

function confirmAction(title, description, label, callback) {
  document.querySelector("#dialogTitle").textContent = title;
  document.querySelector("#dialogMessage").textContent = description;
  document.querySelector("#dialogConfirm").textContent = label;
  confirmation = callback;
  modal.showModal();
}

document.querySelector("#dialogCancel").addEventListener("click", () => modal.close());
document.querySelector("#dialogConfirm").addEventListener("click", () => {
  const callback = confirmation;
  modal.close();
  callback?.();
});
modal.addEventListener("close", () => { confirmation = null; });

const esc = (value) => String(value ?? "").replace(/[&<>"']/g, (char) => ({"&":"&amp;","<":"&lt;",">":"&gt;",'"':"&quot;","'":"&#39;"})[char]);
const heading = (title, detail) => '<div class="heading"><h1>' + esc(title) + '</h1>' + (detail ? '<p>' + esc(detail) + '</p>' : "") + '</div>';
const small = (value) => '<small>' + esc(value) + '</small>';
const bold = (value) => '<b>' + esc(value) + '</b>';
const actions = (...items) => '<div class="actions">' + items.join("") + '</div>';
const panel = (...items) => '<div class="card">' + items.join("") + '</div>';
const list = (...items) => '<div class="list">' + items.join("") + '</div>';
const button = (title, target, style = "secondary") => '<button type="button" data-page="' + target + '" class="' + style + '">' + esc(title) + '</button>';
const action = (title, target, style = "secondary") => '<button type="button" data-action="' + target + '" class="' + style + '">' + esc(title) + '</button>';
const row = (title, detail, target, value = "", tail = "›") => '<button type="button" class="row" data-action="' + target + '" data-value="' + esc(value) + '"><span>' + bold(title) + small(detail) + '</span><span>' + esc(tail) + '</span></button>';
const field = (label, control) => '<label class="field">' + esc(label) + control + '</label>';
const choice = (value, label, selected) => '<option value="' + esc(value) + '"' + (selected ? " selected" : "") + '>' + esc(label) + '</option>';
const getProvider = () => providers.find((provider) => provider.id === activeProvider);
const isModel = (model) => selected?.id === model.id && selected?.provider === model.provider;

const views = {
  chat: () => '<div class="between">' + button((selected?.label || "Choose a model") + " ▾", "models")
    + action("+ New chat", "newChat") + '</div>'
    + '<div class="story" role="log" aria-label="Conversation">'
    + (messages.length ? messages.map((item) => '<div>' + (item.role === "assistant" ? small(item.label) : "")
      + '<p class="message ' + item.role + '">' + esc(item.content) + '</p></div>').join("")
      : heading("What would you like to work on?", connected ? "Choose a model and send a message." : "Connect a gateway to add API keys."))
    + (busy ? small("Waiting for the provider…") : "") + '</div>'
    + (!connected ? '<div class="actions">' + button("Connect gateway", "gateway", "primary") + '</div>' : "")
    + '<form class="compose" data-form="chat"><textarea name="draft" rows="1" maxlength="12000" aria-label="Message" placeholder="Write a message…">' + esc(draft) + '</textarea><div class="between">'
    + action("◉ Dictate", "dictate") + '<button class="primary" type="submit"' + (busy ? " disabled" : "") + '>Send</button></div></form>',
  settings: () => heading("Settings") + list(row("Gateway connection", device?.address() || "Not connected", "open", "gateway"),
    row("API providers", "Connect providers and manage keys", "open", "providers"))
    + field("Appearance", '<select name="theme">' + ["System", "Light", "Dark"].map((mode) => choice(mode, mode, mode === theme)).join("") + '</select>'),
  gateway: () => heading("Gateway connection", "Enter the address and access token for your TONG Chat gateway.")
    + '<form data-form="gateway">' + field("Gateway address", '<input name="address" value="' + esc(device?.address()) + '" placeholder="https://router.example.com" inputmode="url" autocomplete="off" required>')
    + field("Access token", '<input name="token" type="password" autocomplete="off" required>')
    + '<button class="primary" type="submit">Connect</button></form>',
  providers: () => heading("API providers", connected ? "Only enabled providers with verified keys appear in the model picker." : "Connect your gateway to load providers.")
    + (connected ? list(...providers.map((item) => row(item.name,
      (item.enabled ? "Enabled" : "Disabled") + " · " + item.keys.length + (item.keys.length === 1 ? " key" : " keys"), "provider", item.id)))
      + action("Refresh", "reload") : button("Connect gateway", "gateway", "primary")),
  keys: () => {
    const item = getProvider();
    if (!item) return views.providers();
    return heading(item.name + " keys")
      + panel(bold(item.enabled ? "Provider enabled" : "Provider disabled"),
        small(item.keys.some((credential) => credential.verified) ? "A verified key is available." : "Add a verified key to enable this provider."),
        action(item.enabled ? "Disable provider" : "Enable provider", "toggleProvider"))
      + list(...item.keys.map((credential) => row(credential.label, "•••• " + credential.suffix + (credential.verified ? " · Verified" : " · Rejected"),
        "remove", credential.id, "Remove")))
      + actions(button("+ Add key", "addKey", "primary"), button("Key routing", "routing"));
  },
  addKey: () => heading("Add an API key", getProvider()?.name || "") + '<form data-form="key">'
    + field("Key label", '<input name="label" placeholder="For example, Work" maxlength="80" autocomplete="off">')
    + field("API key", '<input name="secret" type="password" maxlength="2500" autocomplete="off" required>')
    + '<button type="submit" class="primary">Verify and save</button></form>',
  routing: () => {
    const item = getProvider();
    if (!item) return views.providers();
    const candidates = item.keys.filter((credential) => credential.verified);
    return heading("Key routing", item.name) + (candidates.length ? '<form data-form="routing">'
      + field("Primary key", '<select name="primary">' + candidates.map((credential) => choice(credential.id, credential.label, item.preferred === credential.id)).join("") + '</select>')
      + '<label class="check"><input name="backup" type="checkbox"' + (item.backup ? " checked" : "") + '> Try a backup after eligible failures</label>'
      + '<button type="submit" class="primary">Save routing</button></form>' : button("Add a verified key", "addKey", "primary"));
  },
  models: () => heading("Choose a model", "The catalog is filtered to enabled providers.")
    + (models.length ? list(...models.map((item, index) => row(item.label, item.providerName, "choose", index, isModel(item) ? "✓" : "›")))
      : panel(bold(loading ? "Loading models" : "No available models"), small("Add a verified key and enable a provider.")))
    + button("Manage providers", "providers", "primary"),
};

const parents = { settings:"chat", gateway:"settings", providers:"settings", keys:"providers", addKey:"keys", routing:"keys", models:"chat" };

function show(next, notice) {
  if (!allowedPages.has(next)) return;
  page = next;
  screen.classList.toggle("chat", next === "chat");
  screen.innerHTML = views[next]();
  document.querySelector("#back").hidden = page === "chat";
  for (const tab of document.querySelectorAll("nav [data-page]")) {
    if (tab.dataset.page === (page === "chat" || page === "models" ? "chat" : "settings")) tab.setAttribute("aria-current", "page");
    else tab.removeAttribute("aria-current");
  }
  if (notice !== undefined) announce(notice);
  if (page === "chat") {
    const story = screen.querySelector(".story");
    story.scrollTop = story.scrollHeight;
  }
}

async function refresh() {
  if (!device?.address()) return;
  loading = true;
  try {
    const [configuration, catalog] = await Promise.all([api("GET", "/v1/providers"), api("GET", "/v1/models")]);
    providers = configuration.providers;
    models = catalog.models;
    connected = true;
    if (selected && !models.some(isModel)) {
      selected = null;
      save("model", null);
    }
  } catch (error) {
    connected = false;
    throw error;
  } finally {
    loading = false;
  }
}

async function changeProvider(changes) {
  await api("PUT", "/v1/providers/" + activeProvider, changes);
  await refresh();
  show("keys", "Provider settings saved.");
}

async function chat() {
  const text = draft.trim();
  if (!text || busy) return;
  if (!connected) { show("gateway"); return; }
  if (!selected) { show("models", "Choose a model first."); return; }
  const chosen = selected;
  const lastProvider = messages.findLast((item) => item.role === "assistant")?.provider;
  if (lastProvider && lastProvider !== chosen.provider) {
    confirmAction("Send context to " + chosen.providerName + "?",
      "The recent conversation will be sent with your next message.", "Send", () => sendChat(chosen, text));
  } else await sendChat(chosen, text);
}

async function sendChat(model, text) {
  const run = generation;
  busy = true;
  const history = [...messages, { role:"user", content:text }].slice(-40);
  while (history[0]?.role !== "user") history.shift();
  show("chat", "");
  try {
    const result = await api("POST", "/v1/chat", { provider:model.provider, model:model.id,
      messages:history.map(({ role, content }) => ({ role, content })) });
    if (run !== generation) return;
    messages.push({ role:"user", content:text }, { role:"assistant", content:result.text, label:model.label, provider:model.provider });
    save("messages", messages);
    if (draft.trim() === text) { draft = ""; save("draft", draft); }
  } catch (error) {
    announce(error.message);
    await refresh().catch(() => {});
  } finally {
    if (run === generation) {
      busy = false;
      if (page === "chat") show(page);
    }
  }
}

async function act(target, value) {
  switch (target) {
    case "open": show(value, ""); break;
    case "provider": activeProvider = value; show("keys", ""); break;
    case "reload": await refresh(); show(page, "Providers refreshed."); break;
    case "choose": selected = models[Number(value)] || null; save("model", selected); show("chat", ""); break;
    case "toggleProvider": await changeProvider({ enabled: !getProvider().enabled }); break;
    case "remove": confirmAction("Remove this API key?", "If it is the last verified key, the provider will be disabled.", "Remove",
      async () => { try { await api("DELETE", "/v1/keys/" + value); await refresh(); show("keys", "Key removed."); }
        catch (error) { announce(error.message); } }); break;
    case "newChat": {
      const reset = () => {
        generation++; busy = false; messages = []; draft = ""; save("messages", []); save("draft", ""); show("chat", "");
      };
      if (messages.length || draft || busy) confirmAction("Start a new chat?", "This clears the current conversation on this device.", "Start new chat", reset);
      else reset();
      break;
    }
    case "dictate": if (device) device.dictate(); else announce("Dictation is available in the Android app."); break;
  }
}

document.addEventListener("click", async (event) => {
  const control = event.target.closest("button");
  if (!control) return;
  if (control.dataset.page) show(control.dataset.page, "");
  if (control.dataset.action) {
    try { await act(control.dataset.action, control.dataset.value); }
    catch (error) { announce(error.message); }
  }
});

document.addEventListener("input", (event) => {
  if (event.target.name === "draft") { draft = event.target.value; save("draft", draft); }
});
document.addEventListener("change", (event) => {
  if (event.target.name === "theme") applyTheme(event.target.value);
});

document.addEventListener("submit", async (event) => {
  event.preventDefault();
  const form = event.target;
  if (form.dataset.form === "chat") { await chat(); return; }
  const submit = form.querySelector("[type=submit]");
  submit.disabled = true;
  announce("Working…");
  const values = new FormData(form);
  try {
    if (form.dataset.form === "gateway") {
      await nativeCall("connect", values.get("address"), values.get("token"));
      await refresh();
      show("providers", "Gateway connected.");
    }
    if (form.dataset.form === "key") {
      await api("POST", "/v1/keys", { provider:activeProvider, label:values.get("label"), secret:values.get("secret") });
      await refresh();
      show("keys", "Key verified and saved.");
    }
    if (form.dataset.form === "routing") {
      await changeProvider({ preferred:values.get("primary"), backup:values.has("backup") });
    }
  } catch (error) {
    announce(error.message);
  } finally {
    submit.disabled = false;
  }
});

globalThis.tomDictation = (text) => {
  if (!text) { announce("A speech recognizer is unavailable on this device."); return; }
  draft = draft ? draft + " " + text : text;
  save("draft", draft);
  show("chat", "Review the transcript before sending.");
  screen.querySelector("textarea").focus();
};

globalThis.tomBack = () => {
  if (modal.open) { modal.close(); return true; }
  if (!parents[page]) return false;
  show(parents[page], "");
  return true;
};

document.querySelector("#back").addEventListener("click", globalThis.tomBack);
show("chat");
refresh().then(() => show(page)).catch((error) => announce(error.message));
