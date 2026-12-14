import assert from "node:assert/strict";
import test from "node:test";
import { DEFAULT_GEMINI_MODELS, defaultCallGemini, handleRequest, sha256Hex } from "../src/handler.ts";

function makeMemoryDeps(opts = {}) {
  const badges = [
    {
      id: "tester",
      name: "супер-мега-дупер-ультра-мупер купер-тестер",
      description: "Выдано за тестирование",
      icon: "tester",
      sort_order: 1,
    },
    {
      id: "developer",
      name: "Разработчик",
      description: "Участник разработки",
      icon: "developer",
      sort_order: 2,
    },
  ];
  const owners = [{ uid: "7703223534797898774", badge_id: "tester" }];
  const adSamples = [];
  const uploadedClips = new Map();

  const deps = {
    env: opts.env || { AI_API_KEY: "AQ.fake-key", ADMIN_SECRET: "very-strong-admin-secret-value" },
    uploadClip: async (key, bytes) => {
      uploadedClips.set(key, Buffer.from(bytes));
    },
    analyzeWithAi: async () => ({
      model: "gemini-2.5-flash",
      is_ad: true,
      ad_type: "banner",
      brand: "AcmeShop",
      summary: "Обнаружен рекламный баннер и промокод.",
      confidence: 0.94,
      raw: { is_ad: true, ad_type: "banner", brand: "AcmeShop", confidence: 0.94 },
    }),
    query: async (sql, params = []) => {
      const q = sql.replace(/\s+/g, " ").trim();
      if (q.startsWith("SELECT id, name, description, icon, sort_order FROM badges")) {
        return { rows: [...badges] };
      }
      if (q.includes("FROM user_badges ub") && q.includes("WHERE driggy_uid_sha256(")) {
        const prefix = String(params[0] || "");
        const rows = [];
        for (const o of owners) {
          const h = sha256Hex(o.uid);
          if (h.startsWith(prefix)) rows.push({ uid_sha256: h, badge_id: o.badge_id });
        }
        return { rows };
      }
      if (q.includes("FROM user_badges ub") && q.includes("WHERE ub.uid = $1")) {
        const uid = String(params[0] || "");
        return { rows: owners.filter((o) => o.uid === uid).map((o) => ({ badge_id: o.badge_id, granted_at: "2026-12-14T18:00:00Z" })) };
      }
      if (q.includes("FROM user_badges ub")) {
        return { rows: owners.map((o) => ({ uid: o.uid, badge_id: o.badge_id, granted_at: "2026-12-14T18:00:00Z" })) };
      }
      if (q.startsWith("INSERT INTO ad_samples")) {
        const id = adSamples.length + 1;
        adSamples.push({
          id,
          aweme_id: params[0],
          start_ms: params[2],
          end_ms: params[3],
          clip_key: params[5],
          is_ad: params[8],
          ad_type: params[9],
          brand: params[10],
          summary: params[11],
          confidence: params[12],
        });
        return { rows: [{ id }] };
      }
      if (q.includes("FROM ad_samples")) {
        const awemeId = params[0];
        return { rows: adSamples.filter((s) => s.aweme_id === awemeId && s.is_ad === true) };
      }
      throw new Error(`Unhandled SQL: ${q}`);
    },
  };

  return { deps, adSamples, uploadedClips };
}

test("badges snapshot returns sha256 hashes with ETag and 304", async () => {
  const { deps } = makeMemoryDeps();
  const res1 = await handleRequest(new Request("https://fn.example/v1/badges/snapshot"), deps);
  assert.equal(res1.status, 200);
  const etag = res1.headers.get("ETag");
  assert.ok(etag);
  const body = await res1.json();
  const expectedHash = sha256Hex("7703223534797898774");
  assert.deepEqual(body.owners[expectedHash], ["tester"]);

  const res2 = await handleRequest(
    new Request("https://fn.example/v1/badges/snapshot", { headers: { "If-None-Match": etag } }),
    deps,
  );
  assert.equal(res2.status, 304);
});

test("ads report uploads clip to storage, analyzes via Gemini, and persists to ad_samples", async () => {
  const { deps, adSamples, uploadedClips } = makeMemoryDeps();
  const fakeMp4 = Buffer.from("00000018667479706d703432", "hex");
  const req = new Request("https://fn.example/v1/ads/report", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      aweme_id: "744000111222333",
      author_uid: "998877",
      start_ms: 2000,
      end_ms: 9500,
      duration_ms: 15000,
      video_base64: fakeMp4.toString("base64"),
      mime_type: "video/mp4",
    }),
  });

  const res = await handleRequest(req, deps);
  assert.equal(res.status, 200);
  const json = await res.json();
  assert.equal(json.ok, true);
  assert.equal(json.clip_saved, true);
  assert.equal(json.ai.is_ad, true);
  assert.equal(json.ai.brand, "AcmeShop");
  assert.equal(uploadedClips.size, 1);
  assert.equal(adSamples.length, 1);

  const segRes = await handleRequest(
    new Request("https://fn.example/v1/ads/segments?aweme_id=744000111222333"),
    deps,
  );
  assert.equal(segRes.status, 200);
  const segBody = await segRes.json();
  assert.equal(segBody.segments.length, 1);
  assert.equal(segBody.segments[0].start_ms, 2000);
});

test("defaultCallGemini fails over across models on 503 and uses reliable default models", async () => {
  assert.ok(!DEFAULT_GEMINI_MODELS.includes("gemini-3.5-flash-lite"));
  const triedUrls = [];
  const res = await defaultCallGemini(
    {
      apiKey: "AQ.fake-key",
      prompt: "analyze",
      mimeType: "video/mp4",
      base64: "AAAA",
    },
    {
      fetchImpl: async (url) => {
        triedUrls.push(String(url));
        if (triedUrls.length === 1) {
          return new Response(JSON.stringify({ error: { code: 503, message: "high demand" } }), { status: 503 });
        }
        return new Response(
          JSON.stringify({
            candidates: [
              {
                content: {
                  parts: [
                    {
                      text: JSON.stringify({
                        is_ad: true,
                        ad_type: "sponsor",
                        brand: "TestBrand",
                        confidence: 0.91,
                        summary: "Спонсорская вставка",
                      }),
                    },
                  ],
                },
              },
            ],
          }),
          { status: 200 },
        );
      },
    },
  );
  assert.equal(triedUrls.length, 2);
  assert.match(triedUrls[0], new RegExp(DEFAULT_GEMINI_MODELS[0]));
  assert.match(triedUrls[1], new RegExp(DEFAULT_GEMINI_MODELS[1]));
  assert.equal(res.model, DEFAULT_GEMINI_MODELS[1]);
  assert.equal(res.is_ad, true);
  assert.equal(res.brand, "TestBrand");
});

test("admin user badges and owners endpoints require Bearer ADMIN_SECRET and return target data", async () => {
  const { deps } = makeMemoryDeps();
  const unauthRes = await handleRequest(
    new Request("https://fn.example/v1/admin/badges/user?uid=7703223534797898774"),
    deps,
  );
  assert.equal(unauthRes.status, 401);

  const authHeaders = { Authorization: "Bearer very-strong-admin-secret-value" };
  const userRes = await handleRequest(
    new Request("https://fn.example/v1/admin/badges/user?uid=7703223534797898774", { headers: authHeaders }),
    deps,
  );
  assert.equal(userRes.status, 200);
  const userJson = await userRes.json();
  assert.equal(userJson.uid, "7703223534797898774");
  assert.deepEqual(userJson.badges, ["tester"]);
  assert.equal(userJson.catalog.length, 2);

  const ownersRes = await handleRequest(
    new Request("https://fn.example/v1/admin/badges/owners", { headers: authHeaders }),
    deps,
  );
  assert.equal(ownersRes.status, 200);
  const ownersJson = await ownersRes.json();
  assert.equal(ownersJson.owners.length, 1);
  assert.equal(ownersJson.owners[0].uid, "7703223534797898774");
});

test("ads auto-analyze calls AI once on timestamped frames and caches negative/positive results in DB", async () => {
  let aiCalls = 0;
  const rows = [];
  const deps = {
    env: { AI_API_KEY: "test-key", ADMIN_SECRET: "short6" },
    analyzeWithAi: async (input) => {
      aiCalls++;
      assert.ok(Array.isArray(input.extraParts) && input.extraParts.length >= 2);
      return {
        model: "gemini-flash-lite-latest",
        is_ad: true,
        ad_type: "sponsor",
        brand: "BrandX",
        summary: "Спонсорский блок",
        confidence: 0.92,
        raw: {
          has_ad: true,
          segments: [
            { start_ms: 4000, end_ms: 9500, ad_type: "sponsor", brand: "BrandX", confidence: 0.92, summary: "Спонсорский блок" },
          ],
        },
      };
    },
    query: async (sql, params) => {
      if (sql.includes("FROM ad_samples")) {
        const matched = rows.filter((r) => r.aweme_id === params[0]);
        return { rows: matched };
      }
      if (sql.includes("INSERT INTO ad_samples")) {
        rows.push({
          aweme_id: params[0],
          start_ms: params[2],
          end_ms: params[3],
          ad_type: params[7],
          brand: params[8],
          summary: params[9],
          confidence: params[10],
          is_ad: true,
        });
        return { rows: [] };
      }
      return { rows: [] };
    },
  };

  const payload = JSON.stringify({
    aweme_id: "744000999888777",
    duration_ms: 20000,
    caption: "Обзор",
    frames: [{ ts_ms: 5000, image_base64: "/9j/4AAQSkZJRg==" }],
  });
  const first = await handleRequest(
    new Request("https://fn.example/v1/ads/auto-analyze", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: payload,
    }),
    deps,
  );
  assert.equal(first.status, 200);
  const firstJson = await first.json();
  assert.equal(firstJson.cached, false);
  assert.equal(firstJson.segments.length, 1);
  assert.equal(firstJson.segments[0].brand, "BrandX");
  assert.equal(aiCalls, 1);

  const second = await handleRequest(
    new Request("https://fn.example/v1/ads/auto-analyze", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: payload,
    }),
    deps,
  );
  const secondJson = await second.json();
  assert.equal(secondJson.cached, true);
  assert.equal(secondJson.segments.length, 1);
  assert.equal(aiCalls, 1);
});
