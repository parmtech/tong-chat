"use strict";

const screen = document.querySelector("#screen");
const status = document.querySelector("#status");
const modal = document.querySelector("#confirmation");
const device = globalThis.Tom;
const pending = new Map();
const allowedPages = new Set(["chat", "settings", "providers", "keys", "addKey", "routing", "models","threads","attach","voice","connectors","addServer","tools","tool","target"]);
let thread = localStorage.getItem("thread") || String(Date.now());
let attachment = "";
let voiceMode = false;
let voiceModels = [];
let voiceModel = stored("voiceModel", "");
let voiceChoice = null;
let modelSearch = "";
let playback;
let servers = [];
let serverId = "";
let tools = [];
let toolName = "";
let toolResult = "";
let targets = stored("targets", {});
let targetRunning = false;
let targetStop = false;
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
const glyphs = {
  mic:'<rect x="9" y="2" width="6" height="13" rx="3"/><path d="M5 11v1a7 7 0 0 0 14 0v-1M12 19v3"/>',
  wave:'<path d="M2 11v2m4-6v10m4-14v18m4-16v14m4-12v10m4-6v2"/>',
  send:'<path d="M12 20V4m-7 7 7-7 7 7"/>',
  attach:'<path d="M12 5v14M5 12h14"/>',
  history:'<path d="M3 12a9 9 0 1 1 3 7m-3-7V5m0 7h7m2-5v5l3 2"/>',
  newChat:'<path d="M13 4H5a1 1 0 0 0-1 1v14a1 1 0 0 0 1 1h14a1 1 0 0 0 1-1v-8M10 14l1-4 7-7 3 3-7 7z"/>',
  close:'<path d="m6 6 12 12M18 6 6 18"/>',
  refresh:'<path d="M20 7a8 8 0 1 0 0 10m0-10V3m0 4h-4"/>'
};
const glyph = (name) => '<svg aria-hidden="true" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">' + glyphs[name] + '</svg>';
function iconButton(name, label, binding, target = "", options = "") {
  return '<button type="' + (binding === "submit" ? "submit" : "button") + '" class="icon chat-icon' + (binding === "submit" ? " primary" : "") +
    '" aria-label="' + esc(label) + '" title="' + esc(label) + '"' +
    (binding === "submit" ? "" : ' data-' + binding + '="' + target + '"') + options + '>' + glyph(name) + '</button>';
}
const row = (title, detail, target, value = "", tail = "›") => '<button type="button" class="row" data-action="' + target + '" data-value="' + esc(value) + '"><span>' + bold(title) + small(detail) + '</span><span>' + esc(tail) + '</span></button>';
const field = (label, control) => '<label class="field">' + esc(label) + control + '</label>';
const choice = (value, label, selected) => '<option value="' + esc(value) + '"' + (selected ? " selected" : "") + '>' + esc(label) + '</option>';
const getProvider = () => providers.find((provider) => provider.id === activeProvider);
const isModel = (model) => selected?.id === model.id && selected?.provider === model.provider;
function modelRows(talking, query = "") {
  const source = talking ? voiceModels : models;
  const search = query.trim().toLowerCase();
  const sorted = source.filter(m => [m.label,m.id,m.providerName].join(" ").toLowerCase().includes(search))
    .sort((a,b)=>a.providerName.localeCompare(b.providerName) || a.label.localeCompare(b.label,undefined,{numeric:true}) || a.id.localeCompare(b.id));
  let previous = "";
  return sorted.length ? sorted.map(m => {
    const group = previous === m.providerName ? "" : "<h3>" + esc(m.providerName) + "</h3>";
    previous=m.providerName;
    const checked=talking ? voiceModel === m.provider + "/" + m.id : isModel(m);
    return group + row(m.label,m.id,talking ? "chooseVoice" : "choose",source.indexOf(m),checked ? "✓" : "›");
  }).join("") : panel(small(search ? "No matching models." : "No compatible models found for enabled keys."));
}
const searchField = () => field("Search models",'<input type="search" name="modelSearch" autocomplete="off" placeholder="Model or provider">');

const views = {
  chat: () => '<div class="between">' + actions(button("Text · " + (selected?.label || "Choose model") + " ▾", "models"),
      action("Talking · " + (voiceChoice?.label || (voiceModel ? voiceModel.split("/").slice(1).join("/") : "Choose model")) + " ▾","voices"))
    + actions(iconButton("history","Chat history","page","threads"),iconButton("newChat","New chat","action","newChat")) + '</div>'
    + '<div class="story" role="log" aria-label="Conversation">'
    + (messages.length ? messages.map((item) => '<div>' + (item.role === "assistant" ? small(item.label) : "")
      + '<p class="message ' + item.role + '">' + esc(item.content) + '</p></div>').join("")
      : heading("What would you like to work on?", models.length ? "Choose a model and send a message." : "Add your API key to start chatting."))
    + (busy ? small("Waiting for the provider…") : "")
    + (targets[thread] ? panel(bold("Target · " + targets[thread].status),small(targets[thread].prompt),
      targetRunning ? action("Pause target","pauseTarget") :
        targets[thread].status !== "Complete" ? action("Resume target","resumeTarget") : "") : "") + '</div>'
    + (!models.length ? '<div class="actions">' + button("Add API key", "providers", "primary") + '</div>' : "")
    + '<form class="compose" data-form="chat"><textarea name="draft" rows="1" maxlength="12000" aria-label="Message" placeholder="Write a message…">' + esc(draft) + '</textarea><div class="between">'
    + actions(iconButton("attach","Add attachment","page","attach"),
        iconButton("wave","Talking mode","action","voiceMode",' aria-pressed="' + voiceMode + '"'),
        iconButton("mic","Dictate","action","dictate"))
    + iconButton("send","Send message","submit","",busy ? " disabled" : "") + '</div>'
    + (attachment ? actions(small(attachment),iconButton("close","Remove attachment","action","removeAttachment")) : "") + '</form>',
  threads: () => heading("Chat history") + list(...Object.entries(stored("threads",{})).reverse().map(([id,items]) =>
    row(items[0]?.content.slice(0,70) || "New chat","Saved on this device","thread",id))),
  attach: () => heading("Add attachment","Up to 100 MB. Model and provider limits also apply.") + list(
    row("Camera","Take a photo","pick","camera"),row("Upload photo","Choose an image","pick","photo"),
    row("Upload file","Choose a document, video, audio or other file","pick","file"),
    row("Target","Work through a multi-step task","open","target")),
  target: () => heading("Target","Works while the app is open. Review after up to six model requests.")
    + '<form data-form="target">' + field("What should the target accomplish?",
          '<textarea name="target" rows="5" maxlength="4000" required placeholder="Example: Turn my notes into a study guide. Cover every topic, check for gaps, and finish with five practice questions."></textarea>')
    + '<button class="primary" type="submit">Start target</button></form>',
  voice: () => heading("Talking models","OpenAI Realtime and Gemini Live reply with audio. Dictated and typed turns share this chat.")
    + actions(iconButton("refresh","Refresh voice models","action","voices"),
        iconButton("wave","Talking mode","action","voiceMode",' aria-pressed="' + voiceMode + '"'))
    + searchField() + '<div class="list" data-model-results>' + modelRows(true) + '</div>',
  connectors: () => heading("MCP connectors","Connect an HTTPS Streamable HTTP server.") + button("Add MCP server","addServer","primary")
    + list(...servers.map(s=>row(s.name,s.url,"server",s.id))),
  addServer: () => heading("Add MCP server") + '<form data-form="mcp">'
    + field("Name",'<input name="name" required>') + field("HTTPS endpoint",'<input name="url" type="url" required>')
    + field("Bearer token (optional)",'<input name="token" type="password" autocomplete="off">')
    + '<button class="primary" type="submit">Connect</button></form>',
  tools: () => heading("Available tools") + list(...tools.map(t=>row(t.name,t.description || "MCP tool","tool",t.name)))
    + action("Disconnect","disconnect"),
  tool: () => heading(toolName,"Review the arguments before running this tool.")
    + '<form data-form="tool">' + field("Arguments (JSON)",'<textarea name="arguments" rows="5">{}</textarea>')
    + '<button class="primary" type="submit">Review and run</button></form>' + (toolResult ? panel(small(toolResult)) : ""),
  settings: () => heading("Settings") + list(row("API providers", "Connect directly with your API keys", "open", "providers"),
    row("Voice models","Separate from chat models","voices"),row("MCP connectors","Connect external MCP servers","connectors"))
    + field("Appearance", '<select name="theme">' + ["System", "Light", "Dark"].map((mode) => choice(mode, mode, mode === theme)).join("") + '</select>'),
  providers: () => heading("API providers", "Choose a provider and paste its API key.")
    + (connected ? list(...providers.map((item) => row(item.name,
      (item.enabled ? "Enabled" : "Disabled") + " · " + item.keys.length + (item.keys.length === 1 ? " key" : " keys"), "provider", item.id)))
      : action(loading ? "Loading…" : "Try again", "reload", "primary")),
  keys: () => {
    const item = getProvider();
    if (!item) return views.providers();
    return heading(item.name + " keys")
      + panel(bold(item.enabled ? "Provider enabled" : "Provider disabled"),
        small(item.keys.some((credential) => credential.verified) ? "A verified key is available." : "Add a verified key to enable this provider."),
        action(item.enabled ? "Disable provider" : "Enable provider", "toggleProvider"))
      + list(...item.keys.map((credential) => row(credential.label, "•••• " + credential.suffix + (credential.verified ? " · Verified" : " · Rejected")
        + (typeof credential.remainingCredits === "number" ? " · Key limit remaining: $" + credential.remainingCredits.toFixed(2) : ""),
        "remove", credential.id, "Remove")))
      + actions(button("+ Add key", "addKey", "primary"), button("Key routing", "routing"));
  },
  addKey: () => heading("Add an API key", getProvider()?.name || "") + '<form data-form="key">'
    + field("API key", '<input name="secret" type="password" maxlength="2500" autocomplete="off" required>')
    + actions('<button type="submit" class="primary">Connect</button>', action("Get an API key", "keyPage")) + '</form>',
  routing: () => {
    const item = getProvider();
    if (!item) return views.providers();
    const candidates = item.keys.filter((credential) => credential.verified);
    return heading("Key routing", item.name) + (candidates.length ? '<form data-form="routing">'
      + field("Primary key", '<select name="primary">' + candidates.map((credential) => choice(credential.id, credential.label, item.preferred === credential.id)).join("") + '</select>')
      + '<label class="check"><input name="backup" type="checkbox"' + (item.backup ? " checked" : "") + '> Try a backup after eligible failures</label>'
      + '<button type="submit" class="primary">Save routing</button></form>' : button("Add a verified key", "addKey", "primary"));
  },
  models: () => heading("Text models", "Available from enabled providers.")
    + searchField() + '<div class="list" data-model-results>' + modelRows(false) + '</div>'
    + button("Manage providers", "providers", "primary"),
};

const parents = { settings:"chat", providers:"settings", keys:"providers", addKey:"keys", routing:"keys", models:"chat",
  threads:"chat",attach:"chat",voice:"chat",connectors:"settings",addServer:"connectors",tools:"connectors",tool:"tools",target:"attach" };

async function runTarget(prompt) {
  if (busy || targetRunning) return;
  if (!selected) { show("models","Choose a chat model for the target."); return; }
  const active = thread;
  const model = selected;
  const existing = targets[active];
  if (existing && !prompt && existing.provider !== model.provider) {
    announce("Select the original provider before resuming this target."); return;
  }
  const item = prompt ? {prompt,steps:[],status:"Running",provider:model.provider} : existing;
  if (!item) return;
  if (prompt) {
    targets[active] = item;
    messages.push({role:"user",content:"Target: " + prompt});
    saveThread();
  }
  targetRunning=true; targetStop=false; busy=true; item.status="Running";
  show("chat","");
  try {
    for (let turn=0;turn<6 && !targetStop && thread===active && !document.hidden;turn++) {
      const input = "Work on the next useful step toward this target. Use only the conversation and your own response. If outside work or input is required, set blocked to true. Reply as JSON with text, done (boolean), and blocked (boolean). Mark done only if the requested deliverable is present.\nTarget: " + item.prompt;
      const context = messages.slice(-12).map(m=>({role:m.role,content:m.content}));
      while (context[0]?.role === "assistant") context.shift();
      const reply=await api("POST","/v1/chat",{provider:model.provider,model:model.id,messages:[...context,{role:"user",content:input}]});
      if (thread !== active || targetStop || document.hidden) break;
      let progress;
      try { progress=JSON.parse(reply.text.replace(/^\s*```(?:json)?\s*|\s*```\s*$/gi,"")); }
      catch { progress={text:reply.text,blocked:true}; }
      const update=typeof progress?.text === "string" && progress.text.trim() ? progress.text : reply.text;
      item.steps.push(update.slice(0,300));
      messages.push({role:"assistant",content:update,label:model.label,provider:model.provider});
      saveThread();
      if (progress?.done === true && progress?.blocked !== true) item.status="Complete";
      else if (progress?.blocked === true) item.status="Needs review";
      save("targets",targets);
      if (page==="chat") show("chat");
      if (item.status !== "Running") break;
    }
  } catch (error) { announce(error.message); }
  finally {
    if (item.status==="Running") item.status="Paused";
    save("targets",targets);
    targetRunning=false; busy=false;
    if (item.status === "Complete" || item.status === "Needs review") device?.notifyStatus("Target " + item.status.toLowerCase(),item.prompt.slice(0,160));
    if (page==="chat") show("chat");
  }
}

function saveThread() {
  const threads = stored("threads",{});
  if (messages.length) threads[thread] = messages;
  save("threads",threads);
  save("messages",messages);
  localStorage.setItem("thread",thread);
}

function show(next, notice) {
  if (!allowedPages.has(next)) return;
  page = next;
  screen.classList.toggle("chat", next === "chat");
  screen.innerHTML = views[next]();
  if (screen.querySelector('[name="modelSearch"]')) {
    screen.querySelector('[name="modelSearch"]').value=modelSearch;
    screen.querySelector("[data-model-results]").innerHTML=modelRows(next==="voice",modelSearch);
  }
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
  loading = true;
  try {
    const [configuration, catalog] = await Promise.all([api("GET", "/v1/providers"), api("GET", "/v1/models")]);
    providers = configuration.providers;
    models = catalog.models;
    voiceModels = voiceModels.filter(m=>providers.some(p=>p.id===m.provider && p.enabled));
    if (voiceChoice && !voiceModels.some(m=>m.provider===voiceChoice.provider && m.id===voiceChoice.id)) {
      voiceChoice=null; voiceModel=""; save("voiceModel",""); voiceMode=false;
    }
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
  if (!connected) { show("providers", "Add a provider key first."); return; }
  if (voiceMode && !voiceChoice) { await act("voices"); return; }
  if (voiceMode && attachment) { announce("Switch to text mode to send an attachment."); return; }
  if (!voiceMode && !selected) { show("models", "Choose a text model first."); return; }
  const chosen = voiceMode ? voiceChoice : selected;
  const talking = voiceMode;
  const lastProvider = messages.findLast((item) => item.role === "assistant")?.provider;
  if (lastProvider && lastProvider !== chosen.provider) {
    confirmAction("Send context to " + chosen.providerName + "?",
      "The recent conversation will be sent with your next message.", "Send", () => sendChat(chosen, text,talking));
  } else await sendChat(chosen, text,talking);
}

async function sendChat(model, text, talking) {
  const run = generation;
  busy = true;
  const history = [...messages, { role:"user", content:text }].slice(-40);
  while (history[0]?.role !== "user") history.shift();
  show("chat", "");
  try {
    const result = await api("POST", "/v1/chat", { provider:model.provider, model:model.id, attach:!!attachment, talking,
      messages:history.map(({ role, content }) => ({ role, content })) });
    if (run !== generation) return;
    messages.push({ role:"user", content:text }, { role:"assistant", content:result.text, label:model.label, provider:model.provider });
    saveThread();
    attachment = "";
    if (talking && result.audio) {
      playback?.pause();
      playback=new Audio("data:audio/wav;base64," + result.audio);
      playback.play().catch(()=>announce("The reply was saved. Audio playback could not start."));
    }
    if (draft.trim() === text) { draft = ""; save("draft", draft); }
  } catch (error) {
    announce(error.message);
    if (/credit|quota|rate limit/i.test(error.message)) device?.notifyStatus("TONG Chat needs attention",error.message);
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
    case "thread":
      if (targetRunning) { announce("Pause the target before switching chats."); break; }
      generation++; busy=false; saveThread(); thread=value; messages=stored("threads",{})[value] || [];
      draft=""; attachment=""; save("draft",""); saveThread(); show("chat",""); break;
    case "pick": device?.pick(value); break;
    case "pauseTarget": targetStop=true; announce("Pausing after the active request."); break;
    case "resumeTarget": await runTarget(); break;
    case "removeAttachment": attachment=""; show("chat",""); break;
    case "voiceMode": voiceMode=!voiceMode;
      if (voiceMode && !voiceChoice) { await act("voices"); break; }
      if (!voiceMode) playback?.pause();
      show("chat",voiceMode ? "Talking mode uses this same conversation." : "Text mode."); break;
    case "voices": {
      voiceModels=voiceModels.filter(m=>providers.some(p=>p.id===m.provider && p.enabled));
      show("voice","Checking enabled keys…");
      voiceModels=(await api("GET","/v1/voice")).models;
      voiceChoice=voiceModels.find(m=>voiceModel === m.provider + "/" + m.id) || null;
      if (!voiceChoice) { voiceModel=""; save("voiceModel",""); }
      if (page==="voice") show("voice",voiceModels.length ? "" : "No realtime voice models found for enabled keys.");
      break;
    }
    case "chooseVoice": {
      const m=voiceModels[Number(value)]; if (!m) break;
      voiceChoice=m; voiceModel=m.provider + "/" + m.id; save("voiceModel",voiceModel);
      voiceMode=true; modelSearch=""; show("chat","Talking model selected."); break;
    }
    case "connectors": servers=(await api("GET","/v1/mcp")).servers; show("connectors",""); break;
    case "server": serverId=value; tools=(await api("POST","/v1/mcp/"+value+"/tools",{})).tools || []; show("tools",""); break;
    case "tool": toolName=value; toolResult=""; show("tool",""); break;
    case "disconnect": await api("DELETE","/v1/mcp/"+serverId); await act("connectors"); break;
    case "open": show(value, ""); break;
    case "provider": activeProvider = value; show(getProvider()?.keys.length ? "keys" : "addKey", ""); break;
    case "keyPage": device?.keyPage(activeProvider); break;
    case "reload": await refresh(); show(page, "Providers refreshed."); break;
    case "choose": selected = models[Number(value)] || null; save("model", selected); voiceMode=false; modelSearch=""; show("chat", ""); break;
    case "toggleProvider": await changeProvider({ enabled: !getProvider().enabled }); break;
    case "remove": confirmAction("Remove this API key?", "If it is the last verified key, the provider will be disabled.", "Remove",
      async () => { try { await api("DELETE", "/v1/keys/" + value); await refresh(); show("keys", "Key removed."); }
        catch (error) { announce(error.message); } }); break;
    case "newChat": {
      if (targetRunning) { announce("Pause the target before starting a new chat."); break; }
      const reset = () => {
        generation++; busy = false; saveThread(); thread=String(Date.now()); messages = []; draft = ""; attachment=""; saveThread(); save("draft", ""); show("chat", "");
      };
      if (messages.length || draft || busy) confirmAction("Start a new chat?", "Your current conversation stays in History.", "Start new chat", reset);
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
  if (event.target.name === "modelSearch") {
    modelSearch=event.target.value;
    screen.querySelector("[data-model-results]").innerHTML=modelRows(page==="voice",modelSearch);
  }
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
    if (form.dataset.form === "target") await runTarget(String(values.get("target")).trim());
    if (form.dataset.form === "mcp") {
      await api("POST","/v1/mcp",Object.fromEntries(values));
      await act("connectors"); announce("MCP server connected.");
    }
    if (form.dataset.form === "tool") {
      const args = JSON.parse(values.get("arguments"));
      if (!args || Array.isArray(args) || typeof args !== "object") throw Error("Enter a JSON object.");
      const id = serverId, tool = toolName;
      confirmAction("Run " + tool + "?", JSON.stringify(args), "Run tool", async () => {
        try {
          toolResult=JSON.stringify(await api("POST","/v1/mcp/"+id+"/call",{tool,arguments:args}));
          show("tool","Tool completed.");
        } catch (error) { announce(error.message); }
      });
    }
    if (form.dataset.form === "key") {
      const configuredProvider = activeProvider;
      const result = await api("POST", "/v1/keys", { provider:configuredProvider, secret:values.get("secret") });
      await refresh();
      if (!result.enabled) {
        show("keys", "Key verified and saved. Enable this provider to use its models.");
        return;
      }
      if (models.length === 1) {
        selected = models[0];
        save("model", selected);
      }
      show(result.models ? (selected ? "chat" : "models") : "keys",
        result.models ? "API key connected." : "The key is verified. This account returned no supported chat models.");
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

globalThis.tomAttachment = (name,error) => {
  if (name) attachment=name;
  show("chat",error || (name ? "Attachment ready." : "Could not open the picker."));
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
