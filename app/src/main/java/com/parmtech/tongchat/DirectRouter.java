package com.parmtech.tongchat;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.net.ssl.HttpsURLConnection;

final class DirectRouter {
    private static final String[] PROVIDERS = {"openai", "gemini", "anthropic", "openrouter"};
    private static final int MAX_BYTES = 6 * 1024 * 1024;

    interface Vault {
        String load() throws Exception;
        void save(String data) throws Exception;
    }

    interface Transport {
        JSONObject call(String origin, String path, Map<String, String> headers, JSONObject body) throws Exception;
    }

    static final class Failure extends Exception {
        final int status;
        Failure(int status, String message) {
            super(message);
            this.status = status;
        }
    }

    private final Vault vault;
    private final Transport transport;
    private JSONObject state;

    DirectRouter(Vault vault, Transport transport) {
        this.vault = vault;
        this.transport = transport;
    }

    JSONObject request(String method, String path, String body) throws Exception {
        if (method.equals("GET") && path.equals("/v1/providers")) return providers();
        if (method.equals("GET") && path.equals("/v1/models")) return models();
        if (method.equals("GET") && path.equals("/v1/voice")) return voice();
        if (path.startsWith("/v1/mcp")) return mcp(method, path, body);
        if (method.equals("POST") && path.equals("/v1/keys")) return addKey(new JSONObject(body));
        if (method.equals("POST") && path.equals("/v1/chat")) return chat(new JSONObject(body));
        if (method.equals("PUT") && path.startsWith("/v1/providers/")) {
            return updateProvider(path.substring("/v1/providers/".length()), new JSONObject(body));
        }
        if (method.equals("DELETE") && path.startsWith("/v1/keys/")) return remove(path.substring("/v1/keys/".length()));
        throw new Failure(404, "This request is not supported.");
    }

    private static String name(String provider) throws Failure {
        switch (provider) {
            case "openai": return "OpenAI";
            case "gemini": return "Google Gemini";
            case "anthropic": return "Anthropic";
            case "openrouter": return "OpenRouter";
            default: throw new Failure(404, "Unknown provider.");
        }
    }

    static String keyPage(String provider) throws Failure {
        switch (provider) {
            case "openai": return "https://platform.openai.com/api-keys";
            case "gemini": return "https://aistudio.google.com/app/apikey";
            case "anthropic": return "https://platform.claude.com/settings/keys";
            case "openrouter": return "https://openrouter.ai/settings/keys";
            default: throw new Failure(404, "Unknown provider.");
        }
    }

    private JSONObject read() throws Exception {
        if (state == null) {
            String stored = vault.load();
            state = stored.isEmpty() ? new JSONObject().put("keys", new JSONArray()).put("preferences", new JSONObject())
                    : new JSONObject(stored);
        }
        return state;
    }

    private JSONObject copy() throws Exception {
        return new JSONObject(read().toString());
    }

    private void save(JSONObject next) throws Exception {
        vault.save(next.toString());
        state = next;
    }

    private static JSONObject preferences(JSONObject source, String provider) throws Exception {
        JSONObject preferences = source.getJSONObject("preferences").optJSONObject(provider);
        return preferences == null ? new JSONObject().put("enabled", false).put("preferred", "").put("backup", true) : preferences;
    }

    private static List<JSONObject> keys(JSONObject source, String provider, boolean verifiedOnly) throws Exception {
        List<JSONObject> matching = new ArrayList<>();
        for (JSONObject item : objects(source.getJSONArray("keys"))) {
            if (item.getString("provider").equals(provider) && (!verifiedOnly || item.getBoolean("verified"))) matching.add(item);
        }
        return matching;
    }

    private static List<JSONObject> objects(JSONArray array) {
        List<JSONObject> result = new ArrayList<>();
        if (array != null) for (int i = 0; i < array.length(); i++) {
            JSONObject item = array.optJSONObject(i);
            if (item != null) result.add(item);
        }
        return result;
    }

    private synchronized JSONObject providers() throws Exception {
        JSONObject source = read();
        JSONArray providers = new JSONArray();
        for (String provider : PROVIDERS) {
            JSONObject pref = preferences(source, provider);
            JSONArray masked = new JSONArray();
            for (JSONObject entry : keys(source, provider, false)) {
                masked.put(new JSONObject().put("id", entry.getString("id")).put("label", entry.getString("label"))
                        .put("suffix", entry.getString("suffix")).put("verified", entry.getBoolean("verified"))
                        .put("remainingCredits", entry.opt("remainingCredits")));
            }
            providers.put(new JSONObject().put("id", provider).put("name", name(provider)).put("keys", masked)
                    .put("enabled", pref.getBoolean("enabled") && !keys(source, provider, true).isEmpty())
                    .put("preferred", pref.getString("preferred")).put("backup", pref.getBoolean("backup")));
        }
        return new JSONObject().put("providers", providers);
    }

    private synchronized JSONObject models() throws Exception {
        JSONObject source = read();
        JSONArray models = new JSONArray();
        for (String provider : PROVIDERS) {
            if (!preferences(source, provider).getBoolean("enabled")) continue;
            Map<String, String> unique = new LinkedHashMap<>();
            for (JSONObject key : keys(source, provider, true)) for (JSONObject model : objects(key.getJSONArray("models"))) {
                if (!model.optBoolean("voice")) unique.put(model.getString("id"), model.getString("label"));
            }
            for (Map.Entry<String, String> model : unique.entrySet()) {
                models.put(new JSONObject().put("id", model.getKey()).put("label", model.getValue())
                        .put("provider", provider).put("providerName", name(provider)));
            }
        }
        return new JSONObject().put("models", models);
    }

    private JSONObject voice() throws Exception {
        JSONArray out = new JSONArray();
        for (String provider : PROVIDERS) {
            List<JSONObject> credentials;
            synchronized (this) {
                if (!preferences(read(), provider).getBoolean("enabled")) continue;
                credentials = keys(read(), provider, true);
            }
            Map<String, JSONObject> found = new LinkedHashMap<>();
            for (JSONObject key : credentials) {
                try {
                    JSONArray catalog = discover(provider, key.getString("secret"));
                    synchronized (this) {
                        JSONObject next=copy();
                        for (JSONObject entry : keys(next,provider,true)) if (entry.getString("id").equals(key.getString("id"))) {
                            entry.put("models",catalog); save(next); break;
                        }
                    }
                    for (JSONObject model : objects(catalog)) {
                        if (model.optBoolean("voice")) found.put(model.getString("id"), model
                            .put("provider", provider).put("providerName", name(provider)));
                    }
                } catch (Failure error) {
                    if (error.status == 401) changeKey(key.getString("id"), false);
                    else if (error.status != 403 && error.status != 429) throw error;
                }
            }
            for (JSONObject item : found.values()) out.put(item);
        }
        return new JSONObject().put("models", out);
    }

    private JSONObject mcp(String method, String path, String body) throws Exception {
        if (method.equals("GET")) {
            JSONArray result = new JSONArray();
            synchronized (this) {
                for (JSONObject entry : objects(read().optJSONArray("connectors"))) result.put(new JSONObject()
                        .put("id",entry.getString("id")).put("name",entry.getString("name")).put("url",entry.getString("url")));
            }
            return new JSONObject().put("servers",result);
        }
        JSONObject input = new JSONObject(body.isEmpty() ? "{}" : body);
        if (path.equals("/v1/mcp")) {
            McpClient client = new McpClient(input.getString("url"), input.optString("token"));
            JSONObject result = client.tools();
            synchronized (this) {
                JSONObject next = copy();
                JSONArray entries = next.optJSONArray("connectors");
                if (entries == null) { entries = new JSONArray(); next.put("connectors",entries); }
                entries.put(input.put("id",UUID.randomUUID().toString()));
                save(next);
            }
            return result;
        }
        String id = path.split("/")[3];
        JSONObject entry = null;
        synchronized (this) {
            JSONObject next = copy();
            JSONArray entries = next.optJSONArray("connectors");
            if (entries != null) for (int i=0;i<entries.length();i++) {
                if (!entries.getJSONObject(i).getString("id").equals(id)) continue;
                entry = entries.getJSONObject(i);
                if (method.equals("DELETE")) { entries.remove(i); save(next); return new JSONObject(); }
                break;
            }
        }
        if (entry == null) throw new Failure(404,"Connector not found.");
        McpClient client = new McpClient(entry.getString("url"),entry.optString("token"));
        return path.endsWith("/call") ? client.invoke(input.getString("tool"),input.getJSONObject("arguments")) : client.tools();
    }

    private JSONObject addKey(JSONObject body) throws Exception {
        String provider = body.optString("provider");
        name(provider);
        String secret = body.optString("secret").trim();
        if (secret.isEmpty() || secret.length() > 2500 || !secret.matches("[!-~]+")) {
            throw new Failure(400, "Paste a valid API key.");
        }
        JSONArray catalog = discover(provider, secret);
        boolean enabled;
        synchronized (this) {
            JSONObject next = copy();
            List<JSONObject> existing = keys(next, provider, false);
            JSONObject rejected = null;
            for (JSONObject item : existing) {
                if (!item.getString("secret").equals(secret)) continue;
                if (item.getBoolean("verified")) throw new Failure(409, "This key is already saved.");
                rejected = item;
                break;
            }
            boolean first = keys(next, provider, true).isEmpty();
            String id = rejected == null ? UUID.randomUUID().toString() : rejected.getString("id");
            JSONObject entry = rejected == null ? new JSONObject().put("id", id).put("provider", provider)
                    .put("label", "Key " + (existing.size() + 1)) : rejected;
            entry.put("secret", secret).put("suffix", secret.substring(Math.max(0, secret.length() - 4)))
                    .put("verified", true).put("models", catalog);
            if (rejected == null) next.getJSONArray("keys").put(entry);
            if (first) next.getJSONObject("preferences").put(provider, preferences(next, provider)
                    .put("enabled", true).put("preferred", id));
            enabled = preferences(next, provider).getBoolean("enabled");
            save(next);
        }
        return new JSONObject().put("models", catalog.length()).put("enabled", enabled);
    }

    private synchronized JSONObject updateProvider(String provider, JSONObject body) throws Exception {
        name(provider);
        JSONObject next = copy();
        List<JSONObject> available = keys(next, provider, true);
        JSONObject pref = preferences(next, provider);
        if (body.has("enabled")) {
            boolean enabled = body.getBoolean("enabled");
            if (enabled && available.isEmpty()) throw new Failure(409, "Add a verified key to enable this provider.");
            pref.put("enabled", enabled);
        }
        if (body.has("preferred")) {
            String chosen = body.getString("preferred");
            if (available.stream().noneMatch(item -> item.optString("id").equals(chosen))) {
                throw new Failure(400, "Choose a verified key from this provider.");
            }
            pref.put("preferred", chosen);
        }
        if (body.has("backup")) pref.put("backup", body.getBoolean("backup"));
        next.getJSONObject("preferences").put(provider, pref);
        save(next);
        return new JSONObject().put("ok", true);
    }

    private synchronized JSONObject remove(String id) throws Exception {
        if (!changeKey(id, true)) throw new Failure(404, "Key not found.");
        return new JSONObject().put("ok", true);
    }

    private synchronized boolean changeKey(String id, boolean remove) throws Exception {
        JSONObject next = copy();
        JSONArray records = next.getJSONArray("keys");
        for (int i = 0; i < records.length(); i++) {
            JSONObject record = records.getJSONObject(i);
            if (!record.getString("id").equals(id)) continue;
            String provider = record.getString("provider");
            if (remove) records.remove(i);
            else record.put("verified", false);
            List<JSONObject> available = keys(next, provider, true);
            JSONObject pref = preferences(next, provider);
            if (available.isEmpty()) pref.put("enabled", false);
            if (pref.getString("preferred").equals(id)) pref.put("preferred", available.isEmpty() ? "" : available.get(0).getString("id"));
            next.getJSONObject("preferences").put(provider, pref);
            save(next);
            return true;
        }
        return false;
    }

    private JSONObject chat(JSONObject body) throws Exception {
        String provider = body.optString("provider");
        name(provider);
        String model = body.optString("model");
        boolean talking = body.optBoolean("talking");
        JSONArray messages = messages(body.optJSONArray("messages"));
        if (body.has("attachmentData")) {
            String type = body.getString("attachmentType");
            if (!provider.equals("openai") || !model.matches("^gpt-(4o|4\\.1|5|6).*") ||
                    !type.matches("image/(jpeg|png|webp|gif)|application/pdf"))
                throw new Failure(400,"This build sends images and PDFs with supported OpenAI chat models.");
            JSONObject lastMessage = messages.getJSONObject(messages.length()-1);
            String uri = "data:" + type + ";base64," + body.getString("attachmentData");
            JSONObject part = type.equals("application/pdf")
                    ? new JSONObject().put("type","input_file").put("filename","attachment.pdf").put("file_data",uri)
                    : new JSONObject().put("type","input_image").put("image_url",uri);
            lastMessage.put("content",new JSONArray().put(new JSONObject().put("type","input_text")
                    .put("text",lastMessage.getString("content"))).put(part));
        }
        List<JSONObject> available = new ArrayList<>();
        boolean backup;
        String preferred;
        synchronized (this) {
            JSONObject source = read();
            JSONObject pref = preferences(source, provider);
            if (!pref.getBoolean("enabled")) throw new Failure(409, "Enable this provider before sending a message.");
            for (JSONObject key : keys(source, provider, true)) {
                if (objects(key.getJSONArray("models")).stream().anyMatch(item -> item.optBoolean("voice") == talking && item.optString("id").equals(model))) available.add(key);
            }
            backup = pref.getBoolean("backup");
            preferred = pref.getString("preferred");
        }
        if (available.isEmpty()) throw new Failure(409, "This model has no verified key.");
        available.sort((a, b) -> Boolean.compare(b.optString("id").equals(preferred), a.optString("id").equals(preferred)));
        if (!backup && !preferred.isEmpty() && !available.get(0).optString("id").equals(preferred)) {
            throw new Failure(409, "Choose a model available to your primary key, or enable backup routing.");
        }
        Failure last = null;
        for (JSONObject credential : available) {
            String id = credential.getString("id");
            synchronized (this) {
                if (!preferences(read(), provider).getBoolean("enabled") ||
                        keys(read(), provider, true).stream().noneMatch(item -> item.optString("id").equals(id))) continue;
            }
            try {
                if (talking) return VoiceTurn.run(provider,model,credential.getString("secret"),messages);
                if (provider.equals("openrouter")) {
                    String secret = credential.getString("secret");
                    JSONObject data = call(provider,secret,"/key",null).optJSONObject("data");
                    if (data != null && data.opt("limit_remaining") instanceof Number) {
                        double remaining = data.getDouble("limit_remaining");
                        recordCredits(id,remaining);
                        if (remaining <= 0) throw new Failure(402,"This OpenRouter key has reached its credit limit.");
                    }
                }
                String answer = send(provider, credential.getString("secret"), model, messages);
                if (answer.trim().isEmpty()) throw new Failure(502, "The provider returned no text.");
                return new JSONObject().put("text", answer);
            } catch (Failure error) {
                if (error.status == 401) changeKey(id, false);
                if (!backup || !(error.status == 401 || error.status == 402 || error.status == 403 || error.status == 429)) throw error;
                last = error;
            }
        }
        throw last == null ? new Failure(409, "The provider or its keys changed. Choose a model again.") : last;
    }

    private synchronized void recordCredits(String id,double remaining) throws Exception {
        JSONObject next=copy();
        for (JSONObject key : objects(next.getJSONArray("keys"))) {
            if (key.getString("id").equals(id)) { key.put("remainingCredits",remaining); save(next); return; }
        }
    }

    private static JSONArray messages(JSONArray input) throws Exception {
        if (input == null || input.length() == 0 || input.length() > 50) throw new Failure(400, "Enter a message.");
        JSONArray result = new JSONArray();
        for (int i = 0; i < input.length(); i++) {
            JSONObject item = input.optJSONObject(i);
            String role = item == null ? "" : item.optString("role");
            String content = item == null ? "" : item.optString("content");
            if ((!role.equals("user") && !role.equals("assistant")) || content.trim().isEmpty() || content.length() > 30000 ||
                    ((i == 0 || i == input.length() - 1) && !role.equals("user"))) {
                throw new Failure(400, "Send a conversation ending with a user message.");
            }
            result.put(new JSONObject().put("role", role).put("content", content));
        }
        return result;
    }

    private JSONObject call(String provider, String secret, String path, JSONObject body) throws Exception {
        Map<String, String> headers = new LinkedHashMap<>();
        String origin;
        switch (provider) {
            case "openai": origin = "https://api.openai.com/v1"; headers.put("Authorization", "Bearer " + secret); break;
            case "gemini": origin = "https://generativelanguage.googleapis.com/v1beta"; headers.put("x-goog-api-key", secret); break;
            case "anthropic": origin = "https://api.anthropic.com/v1"; headers.put("x-api-key", secret); headers.put("anthropic-version", "2023-06-01"); break;
            case "openrouter": origin = "https://openrouter.ai/api/v1"; headers.put("Authorization", "Bearer " + secret); break;
            default: throw new Failure(404, "Unknown provider.");
        }
        return transport.call(origin, path, headers, body);
    }

    private String urlPart(String value) throws java.io.UnsupportedEncodingException {
        return URLEncoder.encode(value, StandardCharsets.UTF_8.name());
    }

    private static boolean contains(JSONArray values, String query) {
        if (values != null) for (int i = 0; i < values.length(); i++) if (values.optString(i).equals(query)) return true;
        return false;
    }

    private JSONArray discover(String provider, String secret) throws Exception {
        JSONArray models = new JSONArray();
        if (provider.equals("openrouter")) call(provider, secret, "/key", null);
        String page = "";
        for (int index = 0; index < 10; index++) {
            String path = "/models";
            if (provider.equals("gemini")) path += "?pageSize=100" + (page.isEmpty() ? "" : "&pageToken=" + urlPart(page));
            if (provider.equals("anthropic")) path += "?limit=100" + (page.isEmpty() ? "" : "&after_id=" + urlPart(page));
            JSONObject response = call(provider, secret, path, null);
            for (JSONObject item : objects(response.optJSONArray(provider.equals("gemini") ? "models" : "data"))) {
                String id = item.optString("id");
                String label = id;
                boolean voice = false;
                switch (provider) {
                    case "openai":
                        voice = id.startsWith("gpt-realtime") && !id.matches(".*(whisper|transcrib|translation|translate).*");
                        if (!voice && (!(id.startsWith("gpt-") || id.matches("o[134](-.*)?")) ||
                                id.matches(".*(image|realtime|audio|tts|transcrib|whisper|embedding|moderation|instruct|codex).*"))) continue;
                        break;
                    case "gemini":
                        id = item.optString("name").replaceFirst("^models/", "");
                        voice = contains(item.optJSONArray("supportedGenerationMethods"), "bidiGenerateContent")
                                || id.matches("(?i).*(live|native-audio).*");
                        if (!voice && (!contains(item.optJSONArray("supportedGenerationMethods"), "generateContent") ||
                                id.matches("(?i).*(embed|imagen|image|live|native-audio|tts|robotics|omni|veo).*"))) continue;
                        label = item.optString("displayName", id);
                        break;
                    case "anthropic": label = item.optString("display_name", id); break;
                    case "openrouter":
                        JSONObject modality = item.optJSONObject("architecture");
                        if (modality == null || !contains(modality.optJSONArray("output_modalities"), "text")) continue;
                        label = item.optString("name", id);
                        break;
                }
                if (!id.isEmpty()) models.put(new JSONObject().put("id", id).put("label", label).put("voice", voice));
            }
            String next = provider.equals("gemini") ? response.optString("nextPageToken")
                    : provider.equals("anthropic") && response.optBoolean("has_more") ? response.optString("last_id") : "";
            if (next.isEmpty() || next.equals(page)) break;
            page = next;
        }
        return models;
    }

    private String send(String provider, String secret, String model, JSONArray messages) throws Exception {
        JSONObject body = new JSONObject().put("model", model);
        StringBuilder text = new StringBuilder();
        switch (provider) {
            case "openai":
                JSONObject response = call(provider, secret, "/responses", body.put("input", messages).put("store", false).put("max_output_tokens", 2048));
                for (JSONObject output : objects(response.optJSONArray("output"))) for (JSONObject part : objects(output.optJSONArray("content"))) {
                    if (part.optString("type").equals("output_text")) text.append(part.optString("text"));
                    if (part.optString("type").equals("refusal")) text.append(part.optString("refusal"));
                }
                break;
            case "gemini":
                JSONArray contents = new JSONArray();
                for (JSONObject message : objects(messages)) contents.put(new JSONObject()
                        .put("role", message.getString("role").equals("assistant") ? "model" : "user")
                        .put("parts", new JSONArray().put(new JSONObject().put("text", message.getString("content")))));
                JSONObject generated = call(provider, secret, "/models/" + urlPart(model) + ":generateContent", new JSONObject()
                        .put("contents", contents).put("generationConfig", new JSONObject().put("maxOutputTokens", 2048)));
                List<JSONObject> candidates = objects(generated.optJSONArray("candidates"));
                JSONObject content = candidates.isEmpty() ? null : candidates.get(0).optJSONObject("content");
                if (content != null) for (JSONObject part : objects(content.optJSONArray("parts"))) {
                    if (!part.optBoolean("thought")) text.append(part.optString("text"));
                }
                break;
            case "anthropic":
                JSONObject claude = call(provider, secret, "/messages", body.put("messages", messages).put("max_tokens", 2048));
                for (JSONObject part : objects(claude.optJSONArray("content"))) {
                    if (part.optString("type").equals("text")) text.append(part.optString("text"));
                }
                break;
            case "openrouter":
                JSONObject routed = call(provider, secret, "/chat/completions", body.put("messages", messages).put("max_tokens", 2048));
                List<JSONObject> choices = objects(routed.optJSONArray("choices"));
                JSONObject message = choices.isEmpty() ? null : choices.get(0).optJSONObject("message");
                if (message != null) text.append(message.optString("content"));
                break;
        }
        return text.toString();
    }

    static JSONObject https(String origin, String path, Map<String, String> headers, JSONObject body) throws Exception {
        HttpsURLConnection connection = (HttpsURLConnection) URI.create(origin + path).toURL().openConnection();
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(12000);
            connection.setReadTimeout(90000);
            connection.setRequestProperty("Accept", "application/json");
            headers.forEach(connection::setRequestProperty);
            if (body != null) {
                byte[] contents = body.toString().getBytes(StandardCharsets.UTF_8);
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setFixedLengthStreamingMode(contents.length);
                connection.setRequestProperty("Content-Type", "application/json");
                try (var output = connection.getOutputStream()) { output.write(contents); }
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) {
                try (InputStream error = connection.getErrorStream()) {
                    if (status == 400 && error != null && origin.contains("generativelanguage.googleapis.com") &&
                            new String(read(error), StandardCharsets.UTF_8).contains("API_KEY_INVALID")) status = 401;
                }
                if (status == 401) throw new Failure(status, "The provider rejected this API key.");
                if (status == 402) throw new Failure(status, "The provider reported insufficient credits. Check billing or add another key.");
                if (status == 403) throw new Failure(status, "This key or account cannot access the requested provider or model.");
                if (status == 429) throw new Failure(status, "The provider reported a rate limit or exhausted quota.");
                throw new Failure(status, "The provider rejected the request (HTTP " + status + ").");
            }
            try (InputStream input = connection.getInputStream()) {
                return new JSONObject(new String(read(input), StandardCharsets.UTF_8));
            }
        } catch (IOException error) {
            throw new Failure(502, "Could not reach the provider. Check your connection and try again.");
        } finally {
            connection.disconnect();
        }
    }

    private static byte[] read(InputStream input) throws IOException {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (bytes.size() + count > MAX_BYTES) throw new IOException("Provider response too large.");
                bytes.write(buffer, 0, count);
            }
            return bytes.toByteArray();
        }
    }
}
