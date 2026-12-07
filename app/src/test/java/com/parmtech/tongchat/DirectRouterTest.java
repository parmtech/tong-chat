package com.parmtech.tongchat;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.util.List;
import static org.junit.Assert.*;

public class DirectRouterTest {
    static final class Memory implements DirectRouter.Vault {
        String data = "";
        @Override public String load() { return data; }
        @Override public void save(String value) { data = value; }
    }

    private JSONObject body(String key, Object value) throws Exception {
        return new JSONObject().put(key, value);
    }

    @Test
    public void directSetupAndChatWorkForEveryBuiltInProvider() throws Exception {
        String[] ids = {"openai", "gemini", "anthropic", "openrouter"};
        String[] origins = {"https://api.openai.com/v1", "https://generativelanguage.googleapis.com/v1beta",
                "https://api.anthropic.com/v1", "https://openrouter.ai/api/v1"};
        String[] models = {"gpt-fixture", "gemini-fixture", "claude-fixture", "router/fixture"};
        String[] chatPaths = {"/responses", "/models/gemini-fixture:generateContent", "/messages", "/chat/completions"};
        String[] results = {
                "{\"output\":[{\"content\":[{\"type\":\"output_text\",\"text\":\"OK\"}]}]}",
                "{\"candidates\":[{\"content\":{\"parts\":[{\"thought\":true,\"text\":\"hidden\"},{\"text\":\"OK\"}]}}]}",
                "{\"content\":[{\"type\":\"text\",\"text\":\"OK\"}]}",
                "{\"choices\":[{\"message\":{\"content\":\"OK\"}}]}"
        };
        for (int index = 0; index < ids.length; index++) {
            int slot = index;
            DirectRouter router = new DirectRouter(new Memory(), (origin, path, headers, request) -> {
                assertEquals(origins[slot], origin);
                if (slot == 1) assertEquals("test-fixture-key", headers.get("x-goog-api-key"));
                else if (slot == 2) {
                    assertEquals("test-fixture-key", headers.get("x-api-key"));
                    assertEquals("2023-06-01", headers.get("anthropic-version"));
                } else assertEquals("Bearer test-fixture-key", headers.get("Authorization"));
                if (request != null) {
                    assertEquals(chatPaths[slot], path);
                    return new JSONObject(results[slot]);
                }
                if (path.equals("/key") && slot == 3) return new JSONObject();
                assertTrue(path.startsWith("/models"));
                if (slot == 1) return body("models", new JSONArray().put(body("name", "models/" + models[slot])
                        .put("supportedGenerationMethods", new JSONArray(List.of("generateContent")))));
                JSONObject model = body("id", models[slot]);
                if (slot == 3) model.put("architecture", body("output_modalities", new JSONArray(List.of("text"))));
                return body("data", new JSONArray().put(model));
            });
            assertEquals(4, router.request("GET", "/v1/providers", "").getJSONArray("providers").length());
            assertEquals(0, router.request("GET", "/v1/models", "").getJSONArray("models").length());
            JSONObject verified = router.request("POST", "/v1/keys", body("provider", ids[index]).put("secret","test-fixture-key").toString());
            assertTrue(verified.getBoolean("enabled"));
            assertEquals(1, router.request("GET", "/v1/models", "").getJSONArray("models").length());
            assertFalse(router.request("GET", "/v1/providers", "").toString().contains("test-fixture-key"));
            JSONObject input = body("provider", ids[index]).put("model", models[index])
                    .put("messages", new JSONArray().put(body("role","user").put("content","Hi")));
            assertEquals("OK", router.request("POST", "/v1/chat", input.toString()).getString("text"));
        }
    }

    @Test
    public void rejectedKeysNeverEnableModelsAndRemovingLastKeyDisablesProvider() throws Exception {
        Memory memory = new Memory();
        DirectRouter router = new DirectRouter(memory, (origin, path, headers, request) -> {
            if (headers.get("Authorization").endsWith("bad")) throw new DirectRouter.Failure(401, "Invalid key.");
            return new JSONObject("{\"data\":[{\"id\":\"gpt-fixture\"}]}");
        });
        JSONObject data = body("provider", "openai");
        try {
            router.request("POST", "/v1/keys", data.put("secret", "bad").toString());
            fail("An invalid key must be rejected.");
        } catch (DirectRouter.Failure error) {
            assertEquals(401, error.status);
        }
        assertTrue(memory.data.isEmpty());
        for (String key : List.of("first-fixture", "second-fixture")) {
            assertEquals(1, router.request("POST", "/v1/keys", data.put("secret", key).toString()).getInt("models"));
        }
        JSONObject provider = router.request("GET", "/v1/providers", "").getJSONArray("providers").getJSONObject(0);
        assertEquals(2, provider.getJSONArray("keys").length());
        for (int i = 0; i < 2; i++) {
            String id = provider.getJSONArray("keys").getJSONObject(i).getString("id");
            router.request("DELETE", "/v1/keys/" + id, "");
        }
        assertFalse(router.request("GET", "/v1/providers", "").getJSONArray("providers").getJSONObject(0).getBoolean("enabled"));
        assertEquals(0, router.request("GET", "/v1/models", "").getJSONArray("models").length());
    }
}
