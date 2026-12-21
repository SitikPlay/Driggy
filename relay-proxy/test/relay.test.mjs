import test from "node:test";
import assert from "node:assert/strict";
import { Readable } from "node:stream";
import { forwardNodeHttp } from "../src/relay.mjs";

function makeMockRes() {
  const headers = new Map();
  let body = Buffer.alloc(0);
  return {
    statusCode: 200,
    setHeader(k, v) {
      headers.set(k.toLowerCase(), v);
    },
    getHeader(k) {
      return headers.get(k.toLowerCase());
    },
    end(chunk) {
      if (chunk) body = Buffer.isBuffer(chunk) ? chunk : Buffer.from(String(chunk));
    },
    getBodyText() {
      return body.toString("utf8");
    },
  };
}

test("relay rejects unknown routes with 404 without calling upstream", async () => {
  let called = false;
  const req = Readable.from([]);
  req.url = "/etc/passwd";
  req.method = "GET";
  req.headers = {};
  const res = makeMockRes();

  await forwardNodeHttp(req, res, {
    fetchImpl: async () => {
      called = true;
      return new Response("{}");
    },
  });

  assert.equal(called, false);
  assert.equal(res.statusCode, 404);
});

test("relay forwards /v1/badges/snapshot with If-None-Match and ETag", async () => {
  let seenUrl = "";
  let seenEtag = "";
  const req = Readable.from([]);
  req.url = "/v1/badges/snapshot";
  req.method = "GET";
  req.headers = { "if-none-match": '"abc123"' };
  const res = makeMockRes();

  await forwardNodeHttp(req, res, {
    upstreamUrl: "https://example.invalid",
    fetchImpl: async (url, init) => {
      seenUrl = url;
      seenEtag = init.headers["if-none-match"] || "";
      return new Response(JSON.stringify({ badges: [], owners: {} }), {
        status: 200,
        headers: {
          "content-type": "application/json; charset=utf-8",
          etag: '"def456"',
        },
      });
    },
  });

  assert.equal(seenUrl, "https://example.invalid/v1/badges/snapshot");
  assert.equal(seenEtag, '"abc123"');
  assert.equal(res.statusCode, 200);
  assert.equal(res.getHeader("etag"), '"def456"');
});

test("relay forwards POST /v1/ads/report body to upstream", async () => {
  let seenBody = "";
  const payload = JSON.stringify({ aweme_id: "123", start_ms: 0, end_ms: 2000 });
  const req = Readable.from([Buffer.from(payload)]);
  req.url = "/v1/ads/report";
  req.method = "POST";
  req.headers = { "content-type": "application/json" };
  const res = makeMockRes();

  await forwardNodeHttp(req, res, {
    upstreamUrl: "https://example.invalid",
    fetchImpl: async (_url, init) => {
      seenBody = Buffer.from(init.body).toString("utf8");
      return new Response(JSON.stringify({ ok: true }), { status: 200 });
    },
  });

  assert.equal(seenBody, payload);
  assert.equal(res.statusCode, 200);
});

test("relay handles Vercel __driggy_path rewrite and preserves query parameters", async () => {
  let seenUrl = "";
  const req = Readable.from([]);
  req.url = "/api/index?__driggy_path=/v1/badges/prefix&p=be4d";
  req.method = "GET";
  req.headers = {};
  const res = makeMockRes();

  await forwardNodeHttp(req, res, {
    upstreamUrl: "https://example.invalid",
    fetchImpl: async (url) => {
      seenUrl = url;
      return new Response(JSON.stringify({ owners: {} }), { status: 200 });
    },
  });

  assert.equal(seenUrl, "https://example.invalid/v1/badges/prefix?p=be4d");
  assert.equal(res.statusCode, 200);
});

test("relay forwards authenticated admin badge user and owners routes", async () => {
  let seenUrl = "";
  let seenAuth = "";
  const req = Readable.from([]);
  req.url = "/v1/admin/badges/user?uid=7703223534797898774";
  req.method = "GET";
  req.headers = { authorization: "Bearer test-admin-secret" };
  const res = makeMockRes();

  await forwardNodeHttp(req, res, {
    upstreamUrl: "https://example.invalid",
    fetchImpl: async (url, init) => {
      seenUrl = url;
      seenAuth = init.headers.authorization || "";
      return new Response(JSON.stringify({ ok: true, uid: "7703223534797898774", badges: ["admin"] }), {
        status: 200,
      });
    },
  });

  assert.equal(seenUrl, "https://example.invalid/v1/admin/badges/user?uid=7703223534797898774");
  assert.equal(seenAuth, "Bearer test-admin-secret");
  assert.equal(res.statusCode, 200);
});

test("relay forwards POST /v1/ads/auto-analyze route to upstream", async () => {
  let seenUrl = "";
  const body = JSON.stringify({ aweme_id: "123", frames: [] });
  const req = Readable.from([Buffer.from(body)]);
  req.url = "/v1/ads/auto-analyze";
  req.method = "POST";
  req.headers = { "content-type": "application/json" };
  const res = makeMockRes();

  await forwardNodeHttp(req, res, {
    upstreamUrl: "https://example.invalid",
    fetchImpl: async (url) => {
      seenUrl = url;
      return new Response(JSON.stringify({ ok: true, segments: [] }), { status: 200 });
    },
  });

  assert.equal(seenUrl, "https://example.invalid/v1/ads/auto-analyze");
  assert.equal(res.statusCode, 200);
});

test("relay forwards /v1/videos/chapters and /v1/voice/transcribe routes", async () => {
  const seen = [];
  const req1 = Readable.from([]);
  req1.url = "/v1/videos/chapters?aweme_id=744000123";
  req1.method = "GET";
  req1.headers = {};
  const res1 = makeMockRes();
  await forwardNodeHttp(req1, res1, {
    upstreamUrl: "https://example.invalid",
    fetchImpl: async (url) => {
      seen.push(url);
      return new Response(JSON.stringify({ ok: true, chapters: [] }), { status: 200 });
    },
  });
  assert.equal(res1.statusCode, 200);

  const req2 = Readable.from([Buffer.from(JSON.stringify({ audio_base64: "AAAA", mime_type: "audio/mp4" }))]);
  req2.url = "/v1/voice/transcribe";
  req2.method = "POST";
  req2.headers = { "content-type": "application/json" };
  const res2 = makeMockRes();
  await forwardNodeHttp(req2, res2, {
    upstreamUrl: "https://example.invalid",
    fetchImpl: async (url) => {
      seen.push(url);
      return new Response(JSON.stringify({ ok: true, query: "привет" }), { status: 200 });
    },
  });
  assert.equal(res2.statusCode, 200);
  assert.deepEqual(seen, [
    "https://example.invalid/v1/videos/chapters?aweme_id=744000123",
    "https://example.invalid/v1/voice/transcribe",
  ]);
});

test("relay forwards POST /v1/badges/early-user to upstream", async () => {
  let seenUrl = "";
  let seenBody = "";
  const req = Readable.from([Buffer.from(JSON.stringify({ uid: "7703223534797898774" }))]);
  req.url = "/v1/badges/early-user";
  req.method = "POST";
  req.headers = { "content-type": "application/json" };
  const res = makeMockRes();

  await forwardNodeHttp(req, res, {
    upstreamUrl: "https://example.invalid",
    fetchImpl: async (url, init) => {
      seenUrl = url;
      seenBody = Buffer.from(init.body).toString("utf8");
      return new Response(JSON.stringify({ ok: true, granted: true }), { status: 200 });
    },
  });

  assert.equal(seenUrl, "https://example.invalid/v1/badges/early-user");
  assert.equal(JSON.parse(seenBody).uid, "7703223534797898774");
  assert.equal(res.statusCode, 200);
});

test("relay forwards GET and POST /v1/badges/prefs to upstream", async () => {
  const seen = [];
  const req1 = Readable.from([]);
  req1.url = "/v1/badges/prefs?uid=7703223534797898774";
  req1.method = "GET";
  req1.headers = {};
  const res1 = makeMockRes();
  await forwardNodeHttp(req1, res1, {
    upstreamUrl: "https://example.invalid",
    fetchImpl: async (url) => {
      seen.push({ url, method: "GET" });
      return new Response(JSON.stringify({ ok: true, found: false }), { status: 200 });
    },
  });
  assert.equal(res1.statusCode, 200);

  const req2 = Readable.from([
    Buffer.from(JSON.stringify({ uid: "7703223534797898774", primary_badge_id: "tester" })),
  ]);
  req2.url = "/v1/badges/prefs";
  req2.method = "POST";
  req2.headers = { "content-type": "application/json" };
  const res2 = makeMockRes();
  await forwardNodeHttp(req2, res2, {
    upstreamUrl: "https://example.invalid",
    fetchImpl: async (url, init) => {
      seen.push({ url, method: init.method, body: Buffer.from(init.body).toString("utf8") });
      return new Response(JSON.stringify({ ok: true }), { status: 200 });
    },
  });
  assert.equal(res2.statusCode, 200);
  assert.equal(seen[0].url, "https://example.invalid/v1/badges/prefs?uid=7703223534797898774");
  assert.equal(seen[1].url, "https://example.invalid/v1/badges/prefs");
  assert.equal(JSON.parse(seen[1].body).primary_badge_id, "tester");
});

test("relay forwards shared secret, client ip, chapters catalog/prefix, data/delete and retry-after", async () => {
  const seen = [];
  const req1 = Readable.from([]);
  req1.url = "/v1/videos/chapters/catalog";
  req1.method = "GET";
  req1.headers = { "x-forwarded-for": "9.8.7.6, 1.1.1.1" };
  const res1 = makeMockRes();
  await forwardNodeHttp(req1, res1, {
    upstreamUrl: "https://example.invalid",
    relaySecret: "secret-relay-token",
    fetchImpl: async (url, init) => {
      seen.push({ url, headers: init.headers });
      return new Response(JSON.stringify({ error: "slow down" }), {
        status: 429,
        headers: { "retry-after": "120" },
      });
    },
  });
  assert.equal(res1.statusCode, 429);
  assert.equal(res1.getHeader("retry-after"), "120");
  assert.equal(seen[0].headers["x-driggy-relay-secret"], "secret-relay-token");
  assert.equal(seen[0].headers["x-driggy-client-ip"], "9.8.7.6");

  const req2 = Readable.from([Buffer.from(JSON.stringify({ uid: "7703223534797898774" }))]);
  req2.url = "/v1/badges/data/delete";
  req2.method = "POST";
  req2.headers = { "content-type": "application/json" };
  const res2 = makeMockRes();
  await forwardNodeHttp(req2, res2, {
    upstreamUrl: "https://example.invalid",
    relaySecret: "secret-relay-token",
    fetchImpl: async (url) => {
      seen.push({ url });
      return new Response(JSON.stringify({ ok: true }), { status: 200 });
    },
  });
  assert.equal(res2.statusCode, 200);
  assert.equal(seen[1].url, "https://example.invalid/v1/badges/data/delete");
});
