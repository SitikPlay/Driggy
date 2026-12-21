const DEFAULT_UPSTREAM =
  "https://br-steep-meadow-bgyc3zkw-api.compute.c-9.eu-central-1.aws.neon.tech";

const ALLOWED_EXACT = new Set([
  "/",
  "/health",
  "/v1/badges/snapshot",
  "/v1/badges/prefix",
  "/v1/badges/early-user",
  "/v1/badges/prefs",
  "/v1/badges/data/delete",
  "/v1/ads/segments",
  "/v1/ads/report",
  "/v1/ads/auto-analyze",
  "/v1/videos/chapters",
  "/v1/videos/chapters/catalog",
  "/v1/videos/chapters/prefix",
  "/v1/voice/transcribe",
  "/v1/admin/badges/user",
  "/v1/admin/badges/owners",
  "/v1/admin/badges/grant",
  "/v1/admin/badges/revoke",
]);

function extractClientIp(req) {
  const realIp = req.headers?.["x-real-ip"];
  if (typeof realIp === "string" && realIp.trim().length > 0) {
    return realIp.trim().slice(0, 64);
  }
  const forwarded = req.headers?.["x-forwarded-for"];
  if (typeof forwarded === "string" && forwarded.trim().length > 0) {
    return forwarded.split(",")[0].trim().slice(0, 64);
  }
  const remote = req.socket?.remoteAddress;
  return typeof remote === "string" && remote.trim().length > 0 ? remote.trim().slice(0, 64) : "";
}

function resolveUpstreamBase(raw) {
  const clean = String(raw || DEFAULT_UPSTREAM).trim().replace(/\/+$/, "");
  return clean.startsWith("https://") ? clean : DEFAULT_UPSTREAM;
}

function readRawBody(req) {
  return new Promise((resolve, reject) => {
    if (req.body !== undefined && req.body !== null) {
      if (Buffer.isBuffer(req.body)) return resolve(req.body);
      if (typeof req.body === "string") return resolve(Buffer.from(req.body, "utf8"));
      return resolve(Buffer.from(JSON.stringify(req.body), "utf8"));
    }
    const chunks = [];
    req.on("data", (chunk) => chunks.push(chunk));
    req.on("end", () => resolve(Buffer.concat(chunks)));
    req.on("error", reject);
  });
}

export async function forwardNodeHttp(req, res, options = {}) {
  const upstreamBase = resolveUpstreamBase(options.upstreamUrl || process.env.UPSTREAM_URL);
  const fetchImpl = options.fetchImpl || fetch;

  const incomingUrl = new URL(req.url || "/", "http://localhost");
  const rewrittenPath = incomingUrl.searchParams.get("__driggy_path");
  let rawPath = incomingUrl.pathname;
  if (rewrittenPath !== null) {
    rawPath = rewrittenPath;
    incomingUrl.searchParams.delete("__driggy_path");
  }
  const normalizedPath = ("/" + rawPath.replace(/^\/+/, "")).replace(/\/+$/, "") || "/";
  if (!ALLOWED_EXACT.has(normalizedPath)) {
    res.statusCode = 404;
    res.setHeader("Content-Type", "application/json; charset=utf-8");
    res.end(JSON.stringify({ error: "Маршрут не найден." }));
    return;
  }

  const targetUrl = `${upstreamBase}${normalizedPath}${incomingUrl.search}`;
  const method = String(req.method || "GET").toUpperCase();
  const forwardHeaders = {};
  for (const key of ["accept", "content-type", "if-none-match", "authorization"]) {
    const val = req.headers?.[key];
    if (typeof val === "string" && val.length > 0) {
      forwardHeaders[key] = val;
    }
  }
  const clientIp = extractClientIp(req);
  if (clientIp) {
    forwardHeaders["x-driggy-client-ip"] = clientIp;
  }
  const relaySecret = String(options.relaySecret ?? process.env.RELAY_SHARED_SECRET ?? "").trim();
  if (relaySecret.length > 0) {
    forwardHeaders["x-driggy-relay-secret"] = relaySecret;
  }

  let body;
  if (method !== "GET" && method !== "HEAD") {
    body = await readRawBody(req);
  }

  try {
    const upstreamRes = await fetchImpl(targetUrl, {
      method,
      headers: forwardHeaders,
      body: body && body.length > 0 ? body : undefined,
    });

    res.statusCode = upstreamRes.status;
    for (const hdr of ["content-type", "etag", "cache-control", "x-content-type-options", "retry-after"]) {
      const val = upstreamRes.headers.get(hdr);
      if (val) res.setHeader(hdr, val);
    }
    const buf = Buffer.from(await upstreamRes.arrayBuffer());
    res.end(buf);
  } catch (err) {
    res.statusCode = 502;
    res.setHeader("Content-Type", "application/json; charset=utf-8");
    res.end(
      JSON.stringify({
        error: "Не удалось связаться с upstream-сервером Driggy.",
      }),
    );
  }
}
