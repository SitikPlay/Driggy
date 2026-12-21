import assert from "node:assert/strict";
import test from "node:test";
import {
  DEFAULT_GEMINI_MODELS,
  EARLY_USER_PROMO_DEADLINE_MS,
  defaultCallGemini,
  handleRequest,
  sha256Hex,
} from "../src/handler.ts";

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
  const badgePrefs = new Map();
  const adSamples = [];
  const chapters = new Map();
  const rateLimits = new Map();

  const deps = {
    env: opts.env || { AI_API_KEY: "AQ.fake-key", ADMIN_SECRET: "very-strong-admin-secret-value" },
    chapterPrefixThreshold: opts.chapterPrefixThreshold,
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
      if (q.startsWith("INSERT INTO badges")) {
        if (!badges.some((b) => b.id === "early_user")) {
          badges.push({
            id: "early_user",
            name: "Ранний пользователь",
            description: "Один из первых участников сообщества Driggy (выдаётся всем до 1 января).",
            icon: "early_user",
            sort_order: 4,
          });
        }
        return { rows: [] };
      }
      if (q.startsWith("INSERT INTO user_badges")) {
        const uid = String(params[0] || "").trim();
        const badgeId = params.length > 1 ? String(params[1] || "").trim() : "early_user";
        if (uid && badgeId && !owners.some((o) => o.uid === uid && o.badge_id === badgeId)) {
          owners.push({ uid, badge_id: badgeId });
        }
        return { rows: [] };
      }
      if (q.startsWith("DELETE FROM user_badges")) {
        const uid = String(params[0] || "").trim();
        const badgeId = params.length > 1 ? String(params[1] || "").trim() : "early_user";
        const deleted = [];
        for (let i = owners.length - 1; i >= 0; i--) {
          if (owners[i].uid === uid && owners[i].badge_id === badgeId) {
            owners.splice(i, 1);
            deleted.push({ badge_id: badgeId });
          }
        }
        return { rows: deleted };
      }
      if (q.startsWith("DELETE FROM user_badge_prefs")) {
        const uid = String(params[0] || "").trim();
        const had = badgePrefs.delete(uid);
        return { rows: had ? [{ uid }] : [] };
      }
      if (q.startsWith("UPDATE video_chapters SET updated_by_sha256 = ''")) {
        const h = String(params[0] || "");
        for (const ch of chapters.values()) {
          if (ch.updated_by_sha256 === h) ch.updated_by_sha256 = "";
        }
        return { rows: [] };
      }
      if (q.startsWith("INSERT INTO video_chapters")) {
        const awemeId = String(params[0] || "");
        const row = {
          aweme_id: awemeId,
          duration_ms: Number(params[1] || 0),
          chapters: JSON.parse(String(params[2] || "[]")),
          updated_by_sha256: String(params[3] || ""),
          ai_model: String(params[4] || ""),
          updated_at: "2026-12-19T12:00:00Z",
        };
        chapters.set(awemeId, row);
        return { rows: [] };
      }
      if (q.includes("FROM video_chapters")) {
        if (q.includes("WHERE aweme_id = $1")) {
          const row = chapters.get(String(params[0] || ""));
          return { rows: row ? [row] : [] };
        }
        if (q.includes("LIKE ($1 || '%')")) {
          const prefix = String(params[0] || "").toLowerCase();
          const rows = [];
          for (const row of chapters.values()) {
            const h = sha256Hex(row.aweme_id);
            if (Array.isArray(row.chapters) && row.chapters.length > 0 && h.startsWith(prefix)) {
              rows.push({ aweme_id: row.aweme_id, aweme_sha256: h });
            }
          }
          return { rows };
        }
        return {
          rows: Array.from(chapters.values())
            .filter((r) => Array.isArray(r.chapters) && r.chapters.length > 0)
            .sort((a, b) => a.aweme_id.localeCompare(b.aweme_id)),
        };
      }
      if (q.includes("FROM api_rate_limits") && q.includes("blocked_until >")) {
        const key = String(params[0] || "");
        const nowMs = Date.parse(String(params[1] || "")) || Date.now();
        const entry = rateLimits.get(key);
        if (entry && entry.blocked_until_ms > nowMs) {
          return { rows: [{ blocked_until_ms: entry.blocked_until_ms }] };
        }
        return { rows: [] };
      }
      if (q.startsWith("DELETE FROM api_rate_limits")) {
        rateLimits.delete(String(params[0] || ""));
        return { rows: [] };
      }
      if (q.startsWith("INSERT INTO api_rate_limits")) {
        const key = String(params[0] || "");
        const nowMs = Date.parse(String(params[1] || "")) || Date.now();
        const windowMs = Number(params[2] || 60_000);
        const maxHits = Number(params[3] || 1);
        const blockMs = Number(params[4] || 0);
        let entry = rateLimits.get(key);
        if (!entry) {
          entry = {
            window_start_ms: nowMs,
            hit_count: 1,
            blocked_until_ms: maxHits <= 0 && blockMs > 0 ? nowMs + blockMs : 0,
          };
        } else if (entry.blocked_until_ms > nowMs) {
          entry.hit_count++;
        } else if (
          (entry.blocked_until_ms > 0 && entry.blocked_until_ms <= nowMs) ||
          entry.window_start_ms + windowMs <= nowMs
        ) {
          entry.window_start_ms = nowMs;
          entry.hit_count = 1;
          entry.blocked_until_ms = 0;
        } else {
          entry.hit_count++;
          if (entry.hit_count > maxHits && blockMs > 0) {
            entry.blocked_until_ms = nowMs + blockMs;
          }
        }
        rateLimits.set(key, entry);
        return { rows: [entry] };
      }
      if (q.includes("FROM user_badge_prefs")) {
        if (q.includes("WHERE uid = $1")) {
          const uid = String(params[0] || "").trim();
          const row = badgePrefs.get(uid);
          return { rows: row ? [row] : [] };
        }
        if (q.includes("WHERE driggy_uid_sha256(")) {
          const prefix = String(params[0] || "").toLowerCase();
          const rows = [];
          for (const [uid, row] of badgePrefs.entries()) {
            const h = sha256Hex(uid);
            if (h.startsWith(prefix)) rows.push({ uid_sha256: h, ...row });
          }
          return { rows };
        }
        return {
          rows: Array.from(badgePrefs.entries()).map(([uid, row]) => ({ uid, ...row })),
        };
      }
      if (q.startsWith("INSERT INTO user_badge_prefs")) {
        const uid = String(params[0] || "").trim();
        const row = {
          badges_enabled: params[1] !== false,
          primary_badge_id: String(params[2] || ""),
          hidden_badge_ids: JSON.parse(String(params[3] || "[]")),
          updated_at_ms: deps.nowMs ? deps.nowMs() : Date.now(),
        };
        badgePrefs.set(uid, row);
        return { rows: [row] };
      }
      if (q.startsWith("INSERT INTO ad_samples")) {
        const id = adSamples.length + 1;
        adSamples.push({
          id,
          aweme_id: params[0],
          author_uid: "",
          start_ms: params[1],
          end_ms: params[2],
          clip_key: "",
          clip_bytes: 0,
          is_ad: params[5],
          ad_type: params[6],
          brand: params[7],
          summary: params[8],
          confidence: params[9],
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

  return { deps, adSamples, chapters, owners, badgePrefs };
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

test("ads report never saves video clips or author_uid, and only persists metadata when opted in", async () => {
  const { deps, adSamples } = makeMemoryDeps();
  const fakeMp4 = Buffer.from("00000018667479706d703432", "hex");

  // 1) Без save_to_dataset — однократная проверка ИИ без записи в БД
  const oneShotRes = await handleRequest(
    new Request("https://fn.example/v1/ads/report", {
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
    }),
    deps,
  );
  assert.equal(oneShotRes.status, 200);
  const oneShotJson = await oneShotRes.json();
  assert.equal(oneShotJson.ok, true);
  assert.equal(oneShotJson.clip_saved, false);
  assert.equal(oneShotJson.saved_metadata, false);
  assert.equal(oneShotJson.ai.is_ad, true);
  assert.equal(adSamples.length, 0);

  // 2) С save_to_dataset: true — сохраняются только метаданные (без клипа и без author_uid)
  const res = await handleRequest(
    new Request("https://fn.example/v1/ads/report", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        aweme_id: "744000111222333",
        author_uid: "998877",
        start_ms: 2000,
        end_ms: 9500,
        duration_ms: 15000,
        save_to_dataset: true,
        video_base64: fakeMp4.toString("base64"),
        mime_type: "video/mp4",
      }),
    }),
    deps,
  );

  assert.equal(res.status, 200);
  const json = await res.json();
  assert.equal(json.ok, true);
  assert.equal(json.clip_saved, false);
  assert.equal(json.clip_bytes, 0);
  assert.equal(json.saved_metadata, true);
  assert.equal(json.ai.is_ad, true);
  assert.equal(json.ai.brand, "AcmeShop");
  assert.equal(adSamples.length, 1);
  assert.equal(adSamples[0].author_uid, "");
  assert.equal(adSamples[0].clip_key, "");
  assert.equal(adSamples[0].clip_bytes, 0);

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
          start_ms: params[1],
          end_ms: params[2],
          ad_type: params[5],
          brand: params[6],
          summary: params[7],
          confidence: params[8],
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
    save_to_dataset: true,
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

test("video chapters restrict creation/edits to tester or developer and are readable by everyone", async () => {
  const chapterStore = new Map();
  const badges = [
    { uid: "7703223534797898774", badge_id: "tester" },
    { uid: "111222333444", badge_id: "developer" },
  ];
  const deps = {
    env: { AI_API_KEY: "test-key", ADMIN_SECRET: "secret6" },
    analyzeWithAi: async (input) => {
      assert.ok(Array.isArray(input.extraParts) && input.extraParts.length >= 2);
      return {
        model: "gemini-flash-lite-latest",
        is_ad: false,
        ad_type: "",
        brand: "",
        summary: "Разделено на 2 части",
        confidence: 0.9,
        raw: {
          chapters: [
            { start_ms: 0, end_ms: 12000, title: "Завязка" },
            { start_ms: 12000, end_ms: 30000, title: "Развязка" },
          ],
        },
      };
    },
    query: async (sql, params = []) => {
      if (sql.includes("FROM user_badges") && sql.includes("tester")) {
        const uid = String(params[0] || "");
        return {
          rows: badges
            .filter((b) => b.uid === uid && (b.badge_id === "tester" || b.badge_id === "developer"))
            .map((b) => ({ badge_id: b.badge_id })),
        };
      }
      if (sql.includes("INSERT INTO video_chapters")) {
        chapterStore.set(params[0], {
          aweme_id: params[0],
          duration_ms: params[1],
          chapters: JSON.parse(params[2]),
          ai_model: params[4],
          updated_at: "2026-12-16T12:00:00Z",
        });
        return { rows: [] };
      }
      if (sql.includes("FROM video_chapters")) {
        const row = chapterStore.get(params[0]);
        return { rows: row ? [row] : [] };
      }
      return { rows: [] };
    },
  };

  // Обычный пользователь не может создавать/менять части
  const denied = await handleRequest(
    new Request("https://fn.example/v1/videos/chapters", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        uid: "9999999999",
        aweme_id: "744000123",
        duration_ms: 30000,
        frames: [{ ts_ms: 1000, image_base64: "/9j/4AAQ" }],
      }),
    }),
    deps,
  );
  assert.equal(denied.status, 403);

  // Тестер генерирует части через ИИ
  const created = await handleRequest(
    new Request("https://fn.example/v1/videos/chapters", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        uid: "7703223534797898774",
        aweme_id: "744000123",
        duration_ms: 30000,
        frames: [{ ts_ms: 1000, image_base64: "/9j/4AAQ" }],
      }),
    }),
    deps,
  );
  assert.equal(created.status, 200);
  const createdJson = await created.json();
  assert.equal(createdJson.chapters.length, 2);

  // Разработчик может отредактировать части вручную
  const edited = await handleRequest(
    new Request("https://fn.example/v1/videos/chapters", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        uid: "111222333444",
        aweme_id: "744000123",
        duration_ms: 30000,
        mode: "save",
        chapters: [{ start_ms: 0, end_ms: 15000, title: "Интро" }],
      }),
    }),
    deps,
  );
  assert.equal(edited.status, 200);

  // Просмотр частей доступен всем без UID
  const publicRead = await handleRequest(
    new Request("https://fn.example/v1/videos/chapters?aweme_id=744000123"),
    deps,
  );
  assert.equal(publicRead.status, 200);
  const pubJson = await publicRead.json();
  assert.equal(pubJson.has_chapters, true);
  assert.equal(pubJson.chapters[0].title, "Интро");
});

test("voice transcribe returns clean Russian search query from audio via Gemini", async () => {
  const audioBytes = Buffer.alloc(512, 7);
  const deps = {
    env: { AI_API_KEY: "test-key" },
    query: async () => ({ rows: [] }),
    analyzeWithAi: async (input) => {
      assert.equal(input.mimeType, "audio/mp4");
      assert.equal(input.base64, audioBytes.toString("base64"));
      return {
        model: "gemini-flash-lite-latest",
        is_ad: null,
        ad_type: "",
        brand: "",
        summary: "",
        confidence: 0.96,
        raw: { query: "«Смешные котики под музыку.»", confidence: 0.96 },
      };
    },
  };

  const res = await handleRequest(
    new Request("https://fn.example/v1/voice/transcribe", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        audio_base64: audioBytes.toString("base64"),
        mime_type: "audio/m4a",
        lang: "ru-RU",
      }),
    }),
    deps,
  );
  assert.equal(res.status, 200);
  const json = await res.json();
  assert.equal(json.ok, true);
  assert.equal(json.query, "Смешные котики под музыку");
});

test("early-user promo claims badge before Jan 1 and stops new claims on/after Jan 1", async () => {
  const { deps } = makeMemoryDeps();
  deps.nowMs = () => EARLY_USER_PROMO_DEADLINE_MS - 60_000;

  const beforeRes = await handleRequest(
    new Request("https://fn.example/v1/badges/early-user", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ uid: "888777666555" }),
    }),
    deps,
  );
  assert.equal(beforeRes.status, 200);
  const beforeJson = await beforeRes.json();
  assert.equal(beforeJson.ok, true);
  assert.equal(beforeJson.active, true);
  assert.equal(beforeJson.granted, true);
  assert.equal(beforeJson.badge_id, "early_user");

  // Запись сохранилась в user_badges и видна через публичный snapshot
  const snapRes = await handleRequest(new Request("https://fn.example/v1/badges/snapshot"), deps);
  const snapJson = await snapRes.json();
  assert.deepEqual(snapJson.owners[sha256Hex("888777666555")], ["early_user"]);

  // Начиная с 1 января новые заявки не выдают значок, но уже выданное остаётся
  deps.nowMs = () => EARLY_USER_PROMO_DEADLINE_MS;
  const afterRes = await handleRequest(
    new Request("https://fn.example/v1/badges/early-user", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ uid: "999888777666" }),
    }),
    deps,
  );
  assert.equal(afterRes.status, 200);
  const afterJson = await afterRes.json();
  assert.equal(afterJson.ok, true);
  assert.equal(afterJson.active, false);
  assert.equal(afterJson.granted, false);
});

test("ads auto-analyze sanitizes non-finite duration_ms without propagating NaN", async () => {
  const { deps } = makeMemoryDeps();
  const res = await handleRequest(
    new Request("https://fn.example/v1/ads/auto-analyze", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        aweme_id: "744000999888",
        duration_ms: "not-a-number",
        frames: [{ ts_ms: 500, image_base64: "/9j/4AAQ" }],
      }),
    }),
    deps,
  );
  assert.equal(res.status, 200);
  const json = await res.json();
  assert.equal(json.ok, true);
});

test("badge display prefs persist per UID on server and appear hashed in snapshot and prefix", async () => {
  const { deps } = makeMemoryDeps();
  let clockMs = 1_797_400_000_000;
  deps.nowMs = () => clockMs;

  const emptyGet = await handleRequest(
    new Request("https://fn.example/v1/badges/prefs?uid=7703223534797898774"),
    deps,
  );
  assert.equal(emptyGet.status, 200);
  const emptyJson = await emptyGet.json();
  assert.equal(emptyJson.found, false);
  assert.equal(emptyJson.prefs.badges_enabled, true);
  assert.equal(emptyJson.prefs.primary_badge_id, "");

  const postRes = await handleRequest(
    new Request("https://fn.example/v1/badges/prefs", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        uid: "7703223534797898774",
        badges_enabled: false,
        primary_badge_id: "developer",
        hidden_badge_ids: ["tester", "developer", "bad!!slug"],
      }),
    }),
    deps,
  );
  assert.equal(postRes.status, 200);
  const postJson = await postRes.json();
  assert.equal(postJson.ok, true);
  assert.equal(postJson.prefs.badges_enabled, false);
  assert.equal(postJson.prefs.primary_badge_id, "developer");
  assert.deepEqual(postJson.prefs.hidden_badge_ids, ["tester"]);
  assert.equal(postJson.prefs.updated_at_ms, clockMs);

  const expectedHash = sha256Hex("7703223534797898774");
  const snapRes = await handleRequest(new Request("https://fn.example/v1/badges/snapshot"), deps);
  assert.equal(snapRes.status, 200);
  const snapJson = await snapRes.json();
  assert.equal(snapJson.prefs[expectedHash].badges_enabled, false);
  assert.equal(snapJson.prefs[expectedHash].primary_badge_id, "developer");
  assert.deepEqual(snapJson.prefs[expectedHash].hidden_badge_ids, ["tester"]);

  const prefRes = await handleRequest(
    new Request(`https://fn.example/v1/badges/prefix?p=${expectedHash.slice(0, 4)}`),
    deps,
  );
  assert.equal(prefRes.status, 200);
  const prefJson = await prefRes.json();
  assert.deepEqual(prefJson.prefs[expectedHash], postJson.prefs);
});

test("relay shared secret rejects direct calls and allows relay calls", async () => {
  const { deps } = makeMemoryDeps({
    env: {
      AI_API_KEY: "AQ.fake-key",
      ADMIN_SECRET: "very-strong-admin-secret-value",
      RELAY_SHARED_SECRET: "shared-proxy-secret-xyz",
    },
  });

  const directRes = await handleRequest(new Request("https://fn.example/health"), deps);
  assert.equal(directRes.status, 403);

  const wrongRes = await handleRequest(
    new Request("https://fn.example/health", { headers: { "x-driggy-relay-secret": "wrong" } }),
    deps,
  );
  assert.equal(wrongRes.status, 403);

  const okRes = await handleRequest(
    new Request("https://fn.example/health", { headers: { "x-driggy-relay-secret": "shared-proxy-secret-xyz" } }),
    deps,
  );
  assert.equal(okRes.status, 200);
});

test("rate limits lock out admin brute-force and throttle voice/ads/chapters", async () => {
  const { deps } = makeMemoryDeps();
  const baseMs = 1_800_000_000_000;
  deps.nowMs = () => baseMs;

  for (let i = 0; i < 4; i++) {
    const r = await handleRequest(
      new Request("https://fn.example/v1/admin/badges/owners", {
        headers: { Authorization: "Bearer wrong-pass", "x-driggy-client-ip": "1.2.3.4" },
      }),
      deps,
    );
    assert.equal(r.status, 401);
  }
  const locked = await handleRequest(
    new Request("https://fn.example/v1/admin/badges/owners", {
      headers: { Authorization: "Bearer wrong-pass", "x-driggy-client-ip": "1.2.3.4" },
    }),
    deps,
  );
  assert.equal(locked.status, 429);
  assert.ok(Number(locked.headers.get("Retry-After")) > 0);

  // Даже верный пароль с заблокированного IP временно отклонён до истечения 15 минут
  const blockedValid = await handleRequest(
    new Request("https://fn.example/v1/admin/badges/owners", {
      headers: { Authorization: "Bearer very-strong-admin-secret-value", "x-driggy-client-ip": "1.2.3.4" },
    }),
    deps,
  );
  assert.equal(blockedValid.status, 429);

  // После истечения 15 минут вход снова разрешён
  deps.nowMs = () => baseMs + 16 * 60_000;
  const unlocked = await handleRequest(
    new Request("https://fn.example/v1/admin/badges/owners", {
      headers: { Authorization: "Bearer very-strong-admin-secret-value", "x-driggy-client-ip": "1.2.3.4" },
    }),
    deps,
  );
  assert.equal(unlocked.status, 200);

  // Голосовой поиск ограничен 20 запросами в час
  const audioPayload = JSON.stringify({ audio_base64: Buffer.alloc(256, 5).toString("base64"), mime_type: "audio/mp4" });
  for (let i = 0; i < 20; i++) {
    const r = await handleRequest(
      new Request("https://fn.example/v1/voice/transcribe", {
        method: "POST",
        headers: { "Content-Type": "application/json", "x-driggy-client-ip": "5.6.7.8" },
        body: audioPayload,
      }),
      deps,
    );
    assert.equal(r.status, 200);
  }
  const voiceBlocked = await handleRequest(
    new Request("https://fn.example/v1/voice/transcribe", {
      method: "POST",
      headers: { "Content-Type": "application/json", "x-driggy-client-ip": "5.6.7.8" },
      body: audioPayload,
    }),
    deps,
  );
  assert.equal(voiceBlocked.status, 429);
});

test("video chapters catalog returns full hash list or prefix mode with ETag and 304", async () => {
  const { deps, chapters } = makeMemoryDeps({ chapterPrefixThreshold: 1 });
  chapters.set("744000123", {
    aweme_id: "744000123",
    duration_ms: 30000,
    chapters: [{ start_ms: 0, end_ms: 15000, title: "Вступление" }],
    updated_by_sha256: "",
  });

  // 1 ролик <= threshold (1): полный список хешей + ETag/304
  const fullRes = await handleRequest(new Request("https://fn.example/v1/videos/chapters/catalog"), deps);
  assert.equal(fullRes.status, 200);
  const etag = fullRes.headers.get("ETag");
  assert.ok(etag);
  const fullJson = await fullRes.json();
  assert.equal(fullJson.mode, "full");
  assert.deepEqual(fullJson.hashes, [sha256Hex("744000123")]);

  const notMod = await handleRequest(
    new Request("https://fn.example/v1/videos/chapters/catalog", { headers: { "If-None-Match": etag } }),
    deps,
  );
  assert.equal(notMod.status, 304);

  // Добавляем второй ролик -> > threshold: включается режим префиксов + запрос по префиксу
  chapters.set("744000999", {
    aweme_id: "744000999",
    duration_ms: 25000,
    chapters: [{ start_ms: 0, end_ms: 10000, title: "Часть 1" }],
    updated_by_sha256: "",
  });
  const prefixModeRes = await handleRequest(new Request("https://fn.example/v1/videos/chapters/catalog"), deps);
  const prefixModeJson = await prefixModeRes.json();
  assert.equal(prefixModeJson.mode, "prefix");
  assert.equal(prefixModeJson.prefix_len, 4);
  assert.deepEqual(prefixModeJson.hashes, []);

  const targetHash = sha256Hex("744000999");
  const prefRes = await handleRequest(
    new Request(`https://fn.example/v1/videos/chapters/prefix?p=${targetHash.slice(0, 4)}`),
    deps,
  );
  assert.equal(prefRes.status, 200);
  const prefJson = await prefRes.json();
  assert.ok(prefJson.hashes.includes(targetHash));
});

test("POST /v1/badges/data/delete clears prefs, early_user badge and chapter attribution", async () => {
  const { deps, chapters } = makeMemoryDeps();
  const uid = "7703223534797898774";
  chapters.set("744000123", {
    aweme_id: "744000123",
    duration_ms: 20000,
    chapters: [{ start_ms: 0, end_ms: 10000, title: "Глава" }],
    updated_by_sha256: sha256Hex(uid),
  });
  deps.nowMs = () => EARLY_USER_PROMO_DEADLINE_MS - 10_000;

  await handleRequest(
    new Request("https://fn.example/v1/badges/early-user", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ uid }),
    }),
    deps,
  );
  await handleRequest(
    new Request("https://fn.example/v1/badges/prefs", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ uid, badges_enabled: true, primary_badge_id: "tester" }),
    }),
    deps,
  );

  const delRes = await handleRequest(
    new Request("https://fn.example/v1/badges/data/delete", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ uid }),
    }),
    deps,
  );
  assert.equal(delRes.status, 200);
  const delJson = await delRes.json();
  assert.equal(delJson.ok, true);
  assert.equal(delJson.deleted_prefs, 1);
  assert.equal(delJson.deleted_early_user, 1);
  assert.equal(chapters.get("744000123").updated_by_sha256, "");
});
