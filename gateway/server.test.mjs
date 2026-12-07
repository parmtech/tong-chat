import assert from "node:assert/strict";
import { randomBytes } from "node:crypto";
import { mkdtempSync, readFileSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { createGateway } from "./server.mjs";
import { ApiError } from "./providers.mjs";

test("verified keys gate provider models and eligible backup routing", async () => {
  const folder = mkdtempSync(join(tmpdir(), "tong-chat-test-"));
  const token = randomBytes(32).toString("hex");
  const vaultKey = randomBytes(32);
  const file = join(folder, "vault.json");
  const primary = "test-only-openai-primary";
  const backup = "test-only-openai-backup";
  const attempts = [];
  const upstream = {
    openai: {
      name: "OpenAI",
      async models(secret) {
        if (![primary, backup].includes(secret)) throw new ApiError(401, "Rejected.");
        return [{ id: "gpt-test", label: "Test model" }];
      },
      async chat(secret) {
        attempts.push(secret);
        if (secret === primary) throw new ApiError(429, "Quota.");
        return "Test reply";
      },
    },
  };
  const server = createGateway({ token, vaultKey, file, upstream });
  try {
    await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
    const origin = "http://127.0.0.1:" + server.address().port;
    const request = async (path, method = "GET", body, authenticated = true) => {
      const response = await fetch(origin + path, {
        method,
        headers: { ...(authenticated ? { Authorization: "Bearer " + token } : {}), "Content-Type": "application/json" },
        ...(body ? { body: JSON.stringify(body) } : {}),
      });
      return { status: response.status, data: await response.json() };
    };
    assert.equal((await request("/v1/providers", "GET", null, false)).status, 401);
    assert.equal((await request("/v1/providers/openai", "PUT", { enabled: true })).status, 409);
    assert.equal((await request("/v1/keys", "POST", { provider:"openai", secret:"invalid", label:"Invalid" })).status, 401);
    assert.deepEqual((await request("/v1/models")).data.models, []);

    for (const [secret, label] of [[primary, "Primary"], [backup, "Backup"]]) {
      assert.equal((await request("/v1/keys", "POST", { provider:"openai", secret, label })).status, 201);
    }
    assert.equal((await request("/v1/keys", "POST", { provider:"openai", secret:primary, label:"Duplicate" })).status, 409);
    const config = (await request("/v1/providers")).data.providers[0];
    assert.equal(config.keys.length, 2);
    assert.equal(config.enabled, true);
    assert(!JSON.stringify(config).includes(primary));
    assert(!readFileSync(file, "utf8").includes(backup));
    assert.equal((await request("/v1/models")).data.models.length, 1);

    const body = { provider:"openai", model:"gpt-test", messages:[{ role:"user", content:"Hello" }] };
    assert.equal((await request("/v1/chat", "POST", { ...body, model:"missing" })).status, 409);
    assert.equal((await request("/v1/chat", "POST", body)).data.text, "Test reply");
    assert.deepEqual(attempts, [primary, backup]);
    await request("/v1/providers/openai", "PUT", { backup:false });
    assert.equal((await request("/v1/chat", "POST", body)).status, 429);
    assert.equal(attempts.at(-1), primary);
    await request("/v1/providers/openai", "PUT", { enabled:false });
    assert.deepEqual((await request("/v1/models")).data.models, []);
    await request("/v1/providers/openai", "PUT", { enabled:true });
    for (const key of config.keys) assert.equal((await request("/v1/keys/" + key.id, "DELETE")).status, 200);
    assert.equal((await request("/v1/providers")).data.providers[0].enabled, false);
    assert.deepEqual((await request("/v1/models")).data.models, []);
  } finally {
    await new Promise((resolve) => server.close(resolve));
    rmSync(folder, { recursive: true, force: true });
  }
});
