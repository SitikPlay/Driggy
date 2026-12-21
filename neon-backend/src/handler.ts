import crypto from "node:crypto";

export interface QueryResult<T = Record<string, unknown>> {
  rows: T[];
}

export interface GeminiExtraPart {
  text?: string;
  inlineData?: {
    mimeType: string;
    data: string;
  };
}

export interface GeminiCallInput {
  apiKey: string;
  prompt: string;
  mimeType: string;
  base64: string;
  extraParts?: GeminiExtraPart[];
  preferredModel?: string;
}

export const DEFAULT_GEMINI_MODELS = [
  "gemini-2.5-flash-lite",
  "gemini-2.5-flash",
  "gemini-flash-lite-latest",
  "gemini-3.1-flash-lite",
  "gemini-3-flash-preview",
  "gemini-3.1-flash-lite-preview",
  "gemini-flash-latest",
] as const;

export interface GeminiParsedResult {
  model: string;
  is_ad: boolean | null;
  ad_type: string;
  brand: string;
  summary: string;
  confidence: number | null;
  raw: Record<string, unknown>;
}

export interface HandlerDeps {
  query: <T = Record<string, unknown>>(sql: string, params?: unknown[]) => Promise<QueryResult<T>>;
  analyzeWithAi?: (input: GeminiCallInput) => Promise<GeminiParsedResult>;
  nowMs?: () => number;
  chapterPrefixThreshold?: number;
  env: {
    AI_API_KEY?: string;
    AI_MODEL?: string;
    ADMIN_SECRET?: string;
    RELAY_SHARED_SECRET?: string;
  };
}

// 2027-01-01T00:00:00+03:00 (2026-12-31T21:00:00.000Z)
export const EARLY_USER_PROMO_DEADLINE_MS = Date.UTC(2026, 11, 31, 21, 0, 0);
export const DEFAULT_CHAPTER_PREFIX_THRESHOLD = 2000;

const HOUR_MS = 3_600_000;
const DAY_MS = 86_400_000;
const ADMIN_FAIL_WINDOW_MS = 15 * 60_000;
const ADMIN_LOCK_MS = 15 * 60_000;

const VALID_PREFIX_RE = /^[0-9a-f]{4,5}$/;
const VALID_UID_RE = /^[0-9]{4,32}$/;
const VALID_BADGE_ID_RE = /^[a-z0-9_]{2,40}$/;
const VALID_AWEME_ID_RE = /^[0-9A-Za-z_-]{1,64}$/;
const MAX_CLIP_BYTES = 16 * 1024 * 1024;
const MAX_AUDIO_BYTES = 6 * 1024 * 1024;
const ALLOWED_AUDIO_MIMES = new Set([
  "audio/mp4",
  "audio/m4a",
  "audio/aac",
  "audio/wav",
  "audio/x-wav",
  "audio/mpeg",
  "audio/ogg",
  "audio/webm",
]);

export function sha256Hex(text: string): string {
  return crypto.createHash("sha256").update(text, "utf8").digest("hex");
}

export function constantTimeEqual(a: string, b: string): boolean {
  if (typeof a !== "string" || typeof b !== "string") return false;
  const maxLen = Math.max(a.length, b.length);
  let diff = a.length ^ b.length;
  for (let i = 0; i < maxLen; i++) {
    const ca = i < a.length ? a.charCodeAt(i) : 0;
    const cb = i < b.length ? b.charCodeAt(i) : 0;
    diff |= ca ^ cb;
  }
  return diff === 0;
}

function clampFiniteInt(value: unknown, fallback: number, min: number, max: number): number {
  const num = Number(value);
  if (!Number.isFinite(num)) return fallback;
  return Math.max(min, Math.min(max, Math.round(num)));
}

function jsonResponse(body: unknown, status = 200, extraHeaders: Record<string, string> = {}): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "X-Content-Type-Options": "nosniff",
      ...extraHeaders,
    },
  });
}

function normalizeBadges(rows: Record<string, unknown>[]) {
  return (rows || []).map((r) => ({
    id: String(r.id),
    name: String(r.name),
    description: String(r.description),
    icon: String(r.icon),
    sort_order: Number(r.sort_order ?? 0),
  }));
}

function groupOwnersBySha256(rows: Record<string, unknown>[]): Record<string, string[]> {
  const byHash: Record<string, string[]> = Object.create(null);
  for (const row of rows || []) {
    const uid = String(row.uid ?? "").trim();
    const precomputed = String(row.uid_sha256 ?? "").trim().toLowerCase();
    const badgeId = String(row.badge_id ?? "").trim();
    if ((!uid && !precomputed) || !badgeId) continue;
    const hash = precomputed || sha256Hex(uid);
    if (!byHash[hash]) byHash[hash] = [];
    if (!byHash[hash].includes(badgeId)) byHash[hash].push(badgeId);
  }
  const ordered: Record<string, string[]> = {};
  for (const h of Object.keys(byHash).sort()) {
    ordered[h] = byHash[h];
  }
  return ordered;
}

interface BadgeDisplayPref {
  badges_enabled: boolean;
  primary_badge_id: string;
  hidden_badge_ids: string[];
  updated_at_ms: number;
}

function normalizePrefRecord(row: Record<string, unknown>): BadgeDisplayPref {
  let hiddenRaw: unknown[] = [];
  if (Array.isArray(row.hidden_badge_ids)) {
    hiddenRaw = row.hidden_badge_ids;
  } else if (typeof row.hidden_badge_ids === "string") {
    try {
      const parsed = JSON.parse(row.hidden_badge_ids);
      if (Array.isArray(parsed)) hiddenRaw = parsed;
    } catch {
      hiddenRaw = [];
    }
  }
  const hiddenSet = new Set<string>();
  for (const item of hiddenRaw) {
    const id = String(item ?? "").trim();
    if (VALID_BADGE_ID_RE.test(id)) hiddenSet.add(id);
    if (hiddenSet.size >= 50) break;
  }
  const rawPrimary = String(row.primary_badge_id ?? "").trim();
  const primary = VALID_BADGE_ID_RE.test(rawPrimary) ? rawPrimary : "";
  if (primary) hiddenSet.delete(primary);
  const updatedMsRaw = Number(row.updated_at_ms ?? 0);
  const updatedAtMs = Number.isFinite(updatedMsRaw) && updatedMsRaw > 0 ? Math.round(updatedMsRaw) : 0;
  return {
    badges_enabled: row.badges_enabled !== false,
    primary_badge_id: primary,
    hidden_badge_ids: Array.from(hiddenSet).sort(),
    updated_at_ms: updatedAtMs,
  };
}

function groupPrefsBySha256(rows: Record<string, unknown>[]): Record<string, BadgeDisplayPref> {
  const byHash: Record<string, BadgeDisplayPref> = Object.create(null);
  for (const row of rows || []) {
    const uid = String(row.uid ?? "").trim();
    const precomputed = String(row.uid_sha256 ?? "").trim().toLowerCase();
    if (!uid && !precomputed) continue;
    const hash = precomputed || sha256Hex(uid);
    byHash[hash] = normalizePrefRecord(row);
  }
  const ordered: Record<string, BadgeDisplayPref> = {};
  for (const h of Object.keys(byHash).sort()) {
    ordered[h] = byHash[h];
  }
  return ordered;
}

function isMissingBadgePrefsTableError(err: unknown): boolean {
  const code = err && typeof err === "object" && "code" in err ? String((err as { code?: unknown }).code) : "";
  const msg = err instanceof Error ? err.message : String(err);
  return code === "42P01" || /relation .*user_badge_prefs.* does not exist/i.test(msg);
}

async function fetchPrefsSafely(
  deps: HandlerDeps,
  prefix?: string,
): Promise<Record<string, BadgeDisplayPref>> {
  try {
    const res = prefix
      ? await deps.query(
          `SELECT driggy_uid_sha256(uid) AS uid_sha256,
                  badges_enabled,
                  primary_badge_id,
                  hidden_badge_ids,
                  FLOOR(EXTRACT(EPOCH FROM updated_at) * 1000)::bigint AS updated_at_ms
           FROM user_badge_prefs
           WHERE driggy_uid_sha256(uid) LIKE ($1 || '%')`,
          [prefix],
        )
      : await deps.query(
          `SELECT uid,
                  badges_enabled,
                  primary_badge_id,
                  hidden_badge_ids,
                  FLOOR(EXTRACT(EPOCH FROM updated_at) * 1000)::bigint AS updated_at_ms
           FROM user_badge_prefs`,
        );
    return groupPrefsBySha256(res.rows);
  } catch (err) {
    if (isMissingBadgePrefsTableError(err)) {
      return {};
    }
    throw err;
  }
}

function extractClientIpHash(request: Request): string {
  const fromRelay = (request.headers.get("x-driggy-client-ip") || "").trim();
  const forwarded = (request.headers.get("x-forwarded-for") || "").split(",")[0].trim();
  const realIp = (request.headers.get("x-real-ip") || "").trim();
  const raw = fromRelay || forwarded || realIp || "unknown";
  return sha256Hex(`rate_ip:${raw}`).slice(0, 32);
}

function isMissingRateLimitTableError(err: unknown): boolean {
  const code = err && typeof err === "object" && "code" in err ? String((err as { code?: unknown }).code) : "";
  const msg = err instanceof Error ? err.message : String(err);
  return code === "42P01" || /relation .*api_rate_limits.* does not exist/i.test(msg);
}

function rateLimitExceededResponse(retryAfterSec: number, message: string): Response {
  const safeRetry = Math.max(1, Math.round(retryAfterSec || 60));
  return jsonResponse({ error: message, retry_after_sec: safeRetry }, 429, {
    "Retry-After": String(safeRetry),
    "Cache-Control": "no-store",
  });
}

async function consumeRateLimit(
  deps: HandlerDeps,
  bucketKey: string,
  windowMs: number,
  maxHits: number,
  blockMs = 0,
): Promise<{ allowed: boolean; hitCount: number; retryAfterSec: number }> {
  const nowMs = deps.nowMs ? deps.nowMs() : Date.now();
  const nowIso = new Date(nowMs).toISOString();
  try {
    const res = await deps.query<{
      hit_count: number;
      window_start_ms: number;
      blocked_until_ms: number;
    }>(
      `INSERT INTO api_rate_limits (bucket_key, window_start, hit_count, blocked_until)
       VALUES (
         $1,
         $2::timestamptz,
         1,
         CASE WHEN $4 <= 0 AND $5 > 0 THEN $2::timestamptz + ($5::bigint * interval '1 millisecond') ELSE NULL END
       )
       ON CONFLICT (bucket_key) DO UPDATE SET
         window_start = CASE
           WHEN api_rate_limits.blocked_until IS NOT NULL AND api_rate_limits.blocked_until > $2::timestamptz
             THEN api_rate_limits.window_start
           WHEN api_rate_limits.blocked_until IS NOT NULL AND api_rate_limits.blocked_until <= $2::timestamptz
             THEN $2::timestamptz
           WHEN api_rate_limits.window_start + ($3::bigint * interval '1 millisecond') <= $2::timestamptz
             THEN $2::timestamptz
           ELSE api_rate_limits.window_start
         END,
         hit_count = CASE
           WHEN api_rate_limits.blocked_until IS NOT NULL AND api_rate_limits.blocked_until > $2::timestamptz
             THEN api_rate_limits.hit_count + 1
           WHEN api_rate_limits.blocked_until IS NOT NULL AND api_rate_limits.blocked_until <= $2::timestamptz
             THEN 1
           WHEN api_rate_limits.window_start + ($3::bigint * interval '1 millisecond') <= $2::timestamptz
             THEN 1
           ELSE api_rate_limits.hit_count + 1
         END,
         blocked_until = CASE
           WHEN api_rate_limits.blocked_until IS NOT NULL AND api_rate_limits.blocked_until > $2::timestamptz
             THEN api_rate_limits.blocked_until
           WHEN (
             CASE
               WHEN api_rate_limits.window_start + ($3::bigint * interval '1 millisecond') <= $2::timestamptz THEN 1
               ELSE api_rate_limits.hit_count + 1
             END
           ) > $4 AND $5 > 0
             THEN $2::timestamptz + ($5::bigint * interval '1 millisecond')
           ELSE NULL
         END
       RETURNING
         hit_count,
         FLOOR(EXTRACT(EPOCH FROM window_start) * 1000)::bigint AS window_start_ms,
         CASE WHEN blocked_until IS NULL THEN 0 ELSE FLOOR(EXTRACT(EPOCH FROM blocked_until) * 1000)::bigint END AS blocked_until_ms`,
      [bucketKey, nowIso, windowMs, maxHits, blockMs],
    );
    if (!res.rows || res.rows.length === 0) {
      return { allowed: true, hitCount: 1, retryAfterSec: 0 };
    }
    const row = res.rows[0];
    const hitCount = Number(row.hit_count ?? 1);
    const windowStartMs = Number(row.window_start_ms ?? nowMs);
    const blockedUntilMs = Number(row.blocked_until_ms ?? 0);
    if (blockedUntilMs > nowMs) {
      return {
        allowed: false,
        hitCount,
        retryAfterSec: Math.max(1, Math.ceil((blockedUntilMs - nowMs) / 1000)),
      };
    }
    if (hitCount > maxHits) {
      return {
        allowed: false,
        hitCount,
        retryAfterSec: Math.max(1, Math.ceil((windowStartMs + windowMs - nowMs) / 1000)),
      };
    }
    return { allowed: true, hitCount, retryAfterSec: 0 };
  } catch (err) {
    if (isMissingRateLimitTableError(err)) {
      return { allowed: true, hitCount: 1, retryAfterSec: 0 };
    }
    throw err;
  }
}

async function checkBlockedBucket(deps: HandlerDeps, bucketKey: string): Promise<number> {
  const nowMs = deps.nowMs ? deps.nowMs() : Date.now();
  const nowIso = new Date(nowMs).toISOString();
  try {
    const res = await deps.query<{ blocked_until_ms: number }>(
      `SELECT FLOOR(EXTRACT(EPOCH FROM blocked_until) * 1000)::bigint AS blocked_until_ms
       FROM api_rate_limits
       WHERE bucket_key = $1 AND blocked_until > $2::timestamptz
       LIMIT 1`,
      [bucketKey, nowIso],
    );
    if (!res.rows || res.rows.length === 0) return 0;
    const until = Number(res.rows[0].blocked_until_ms ?? 0);
    return until > nowMs ? Math.max(1, Math.ceil((until - nowMs) / 1000)) : 0;
  } catch (err) {
    if (isMissingRateLimitTableError(err)) return 0;
    throw err;
  }
}

async function enforceRateLimits(
  request: Request,
  deps: HandlerDeps,
  checks: Array<{ scope: string; windowMs: number; maxHits: number; message: string }>,
): Promise<Response | null> {
  const ipHash = extractClientIpHash(request);
  for (const check of checks) {
    const res = await consumeRateLimit(deps, `${check.scope}:${ipHash}`, check.windowMs, check.maxHits, 0);
    if (!res.allowed) {
      return rateLimitExceededResponse(res.retryAfterSec, check.message);
    }
  }
  return null;
}

async function authorizeAdmin(request: Request, deps: HandlerDeps): Promise<Response | null> {
  const ipHash = extractClientIpHash(request);
  const ipKey = `admin_fail_ip:${ipHash}`;
  const globalKey = "admin_fail_global";

  const ipBlocked = await checkBlockedBucket(deps, ipKey);
  if (ipBlocked > 0) {
    return rateLimitExceededResponse(
      ipBlocked,
      "Слишком много неверных попыток входа администратора. Попробуйте через 15 минут.",
    );
  }
  const globalBlocked = await checkBlockedBucket(deps, globalKey);
  if (globalBlocked > 0) {
    return rateLimitExceededResponse(
      globalBlocked,
      "Вход администратора временно ограничен из-за частых неверных попыток. Попробуйте позже.",
    );
  }

  const expected = typeof deps.env?.ADMIN_SECRET === "string" ? deps.env.ADMIN_SECRET.trim() : "";
  if (expected.length < 6) {
    return jsonResponse(
      { error: "Пароль администратора не задан на сервере (переменная ADMIN_SECRET)." },
      503,
    );
  }
  const header = request.headers.get("Authorization") || "";
  const match = header.match(/^Bearer\s+(.+)$/i);
  const presented = match ? match[1].trim() : "";
  if (!presented || !constantTimeEqual(presented, expected)) {
    const ipFail = await consumeRateLimit(deps, ipKey, ADMIN_FAIL_WINDOW_MS, 4, ADMIN_LOCK_MS);
    const globalFail = await consumeRateLimit(deps, globalKey, HOUR_MS, 19, ADMIN_LOCK_MS);
    if (!ipFail.allowed || !globalFail.allowed) {
      return rateLimitExceededResponse(
        Math.max(ipFail.retryAfterSec, globalFail.retryAfterSec),
        "Слишком много неверных попыток входа администратора. Доступ заблокирован на 15 минут.",
      );
    }
    return jsonResponse({ error: "Неверный пароль администратора." }, 401);
  }
  try {
    await deps.query("DELETE FROM api_rate_limits WHERE bucket_key = $1", [ipKey]);
  } catch {
    // Best-effort cleanup
  }
  return null;
}

async function handlePublicSnapshot(request: Request, deps: HandlerDeps): Promise<Response> {
  const badgeRes = await deps.query(
    "SELECT id, name, description, icon, sort_order FROM badges ORDER BY sort_order ASC, id ASC",
  );
  const ownerRes = await deps.query(
    `SELECT ub.uid, ub.badge_id
     FROM user_badges ub
     JOIN badges b ON b.id = ub.badge_id
     ORDER BY b.sort_order ASC, ub.badge_id ASC, ub.granted_at ASC`,
  );

  const badges = normalizeBadges(badgeRes.rows);
  const owners = groupOwnersBySha256(ownerRes.rows);
  const prefs = await fetchPrefsSafely(deps);
  const versionHash = sha256Hex(JSON.stringify({ badges, owners, prefs }));
  const etag = `"${versionHash.slice(0, 24)}"`;

  const ifNoneMatch = request.headers.get("If-None-Match");
  if (ifNoneMatch && ifNoneMatch.replace(/^W\//, "").trim() === etag) {
    return new Response(null, {
      status: 304,
      headers: {
        ETag: etag,
        "Cache-Control": "public, max-age=120",
      },
    });
  }

  return jsonResponse(
    {
      version: versionHash.slice(0, 24),
      hash_scheme: "sha256-uid-v1",
      badges,
      owners,
      prefs,
    },
    200,
    {
      ETag: etag,
      "Cache-Control": "public, max-age=120",
    },
  );
}

async function handlePublicPrefix(request: Request, url: URL, deps: HandlerDeps): Promise<Response> {
  const prefix = (url.searchParams.get("p") || "").trim().toLowerCase();
  if (!VALID_PREFIX_RE.test(prefix)) {
    return jsonResponse({ error: "Параметр p должен содержать 4 или 5 hex-символов префикса SHA-256." }, 400);
  }

  const badgeRes = await deps.query(
    "SELECT id, name, description, icon, sort_order FROM badges ORDER BY sort_order ASC, id ASC",
  );
  const ownerRes = await deps.query(
    `SELECT driggy_uid_sha256(ub.uid) AS uid_sha256, ub.badge_id
     FROM user_badges ub
     JOIN badges b ON b.id = ub.badge_id
     WHERE driggy_uid_sha256(ub.uid) LIKE ($1 || '%')
     ORDER BY b.sort_order ASC, ub.badge_id ASC`,
    [prefix],
  );

  const badges = normalizeBadges(badgeRes.rows);
  const owners = groupOwnersBySha256(ownerRes.rows);
  const prefs = await fetchPrefsSafely(deps, prefix);
  const etag = `"${sha256Hex(JSON.stringify({ prefix, badges, owners, prefs })).slice(0, 24)}"`;

  const ifNoneMatch = request.headers.get("If-None-Match");
  if (ifNoneMatch && ifNoneMatch.replace(/^W\//, "").trim() === etag) {
    return new Response(null, {
      status: 304,
      headers: {
        ETag: etag,
        "Cache-Control": "public, max-age=120",
      },
    });
  }

  return jsonResponse(
    {
      prefix,
      hash_scheme: "sha256-uid-v1",
      badges,
      owners,
      prefs,
    },
    200,
    {
      ETag: etag,
      "Cache-Control": "public, max-age=120",
    },
  );
}

async function handleAdminBadgeMutation(request: Request, deps: HandlerDeps, grant: boolean): Promise<Response> {
  const authError = await authorizeAdmin(request, deps);
  if (authError) return authError;

  let body: Record<string, unknown>;
  try {
    body = (await request.json()) as Record<string, unknown>;
  } catch {
    return jsonResponse({ error: "Ожидался корректный JSON-объект." }, 400);
  }

  const uid = typeof body?.uid === "string" ? body.uid.trim() : "";
  const badgeId = typeof body?.badge_id === "string" ? body.badge_id.trim() : "";
  if (!VALID_UID_RE.test(uid)) {
    return jsonResponse({ error: "Поле uid должно содержать от 4 до 32 цифр." }, 400);
  }
  if (!VALID_BADGE_ID_RE.test(badgeId)) {
    return jsonResponse({ error: "Некорректный идентификатор badge_id." }, 400);
  }

  if (grant) {
    const existing = await deps.query("SELECT id FROM badges WHERE id = $1 LIMIT 1", [badgeId]);
    if (existing.rows.length === 0) {
      return jsonResponse({ error: `Значок '${badgeId}' не найден в таблице badges.` }, 404);
    }
    await deps.query(
      "INSERT INTO user_badges (uid, badge_id) VALUES ($1, $2) ON CONFLICT (uid, badge_id) DO NOTHING",
      [uid, badgeId],
    );
    return jsonResponse({ ok: true, action: "granted", uid, badge_id: badgeId }, 200);
  }

  await deps.query("DELETE FROM user_badges WHERE uid = $1 AND badge_id = $2", [uid, badgeId]);
  return jsonResponse({ ok: true, action: "revoked", uid, badge_id: badgeId }, 200);
}

async function handleClaimEarlyUser(request: Request, deps: HandlerDeps): Promise<Response> {
  const rlErr = await enforceRateLimits(request, deps, [
    { scope: "badge_write_h", windowMs: HOUR_MS, maxHits: 60, message: "Слишком много запросов значка. Попробуйте позже." },
  ]);
  if (rlErr) return rlErr;

  let body: Record<string, unknown>;
  try {
    body = (await request.json()) as Record<string, unknown>;
  } catch {
    return jsonResponse({ error: "Ожидался корректный JSON-объект." }, 400);
  }

  const uid = typeof body?.uid === "string" ? body.uid.trim() : "";
  if (!VALID_UID_RE.test(uid)) {
    return jsonResponse({ error: "Поле uid должно содержать от 4 до 32 цифр." }, 400);
  }

  const nowMs = deps.nowMs ? deps.nowMs() : Date.now();
  if (nowMs >= EARLY_USER_PROMO_DEADLINE_MS) {
    return jsonResponse(
      {
        ok: true,
        active: false,
        granted: false,
        badge_id: "early_user",
        deadline_iso: "2027-01-01T00:00:00+03:00",
        message: "Раздача значка «Ранний пользователь» завершилась 1 января.",
      },
      200,
    );
  }

  await deps.query(
    `INSERT INTO badges (id, name, description, icon, sort_order)
     VALUES ('early_user', 'Ранний пользователь', 'Один из первых участников сообщества Driggy (выдаётся всем до 1 января).', 'early_user', 4)
     ON CONFLICT (id) DO NOTHING`,
  );
  await deps.query(
    "INSERT INTO user_badges (uid, badge_id) VALUES ($1, 'early_user') ON CONFLICT (uid, badge_id) DO NOTHING",
    [uid],
  );
  return jsonResponse(
    {
      ok: true,
      active: true,
      granted: true,
      badge_id: "early_user",
      deadline_iso: "2027-01-01T00:00:00+03:00",
    },
    200,
  );
}

async function handleGetBadgePrefs(url: URL, deps: HandlerDeps): Promise<Response> {
  const uid = (url.searchParams.get("uid") || "").trim();
  if (!VALID_UID_RE.test(uid)) {
    return jsonResponse({ error: "Параметр uid должен содержать от 4 до 32 цифр." }, 400);
  }

  try {
    const res = await deps.query(
      `SELECT badges_enabled,
              primary_badge_id,
              hidden_badge_ids,
              FLOOR(EXTRACT(EPOCH FROM updated_at) * 1000)::bigint AS updated_at_ms
       FROM user_badge_prefs
       WHERE uid = $1
       LIMIT 1`,
      [uid],
    );
    const found = res.rows.length > 0;
    const prefs = found
      ? normalizePrefRecord(res.rows[0])
      : { badges_enabled: true, primary_badge_id: "", hidden_badge_ids: [], updated_at_ms: 0 };
    return jsonResponse(
      {
        ok: true,
        found,
        uid_sha256: sha256Hex(uid),
        prefs,
      },
      200,
      { "Cache-Control": "no-store" },
    );
  } catch (err) {
    if (isMissingBadgePrefsTableError(err)) {
      return jsonResponse(
        {
          ok: true,
          found: false,
          uid_sha256: sha256Hex(uid),
          prefs: { badges_enabled: true, primary_badge_id: "", hidden_badge_ids: [], updated_at_ms: 0 },
        },
        200,
        { "Cache-Control": "no-store" },
      );
    }
    throw err;
  }
}

async function handlePostBadgePrefs(request: Request, deps: HandlerDeps): Promise<Response> {
  const rlErr = await enforceRateLimits(request, deps, [
    { scope: "badge_write_h", windowMs: HOUR_MS, maxHits: 60, message: "Слишком много сохранений настроек. Попробуйте позже." },
  ]);
  if (rlErr) return rlErr;

  let body: Record<string, unknown>;
  try {
    body = (await request.json()) as Record<string, unknown>;
  } catch {
    return jsonResponse({ error: "Ожидался корректный JSON-объект." }, 400);
  }

  const uid = typeof body?.uid === "string" ? body.uid.trim() : "";
  if (!VALID_UID_RE.test(uid)) {
    return jsonResponse({ error: "Поле uid должно содержать от 4 до 32 цифр." }, 400);
  }

  const badgesEnabled = typeof body?.badges_enabled === "boolean" ? body.badges_enabled : true;
  const primaryBadgeId = typeof body?.primary_badge_id === "string" ? body.primary_badge_id.trim() : "";
  if (primaryBadgeId && !VALID_BADGE_ID_RE.test(primaryBadgeId)) {
    return jsonResponse({ error: "Некорректный идентификатор primary_badge_id." }, 400);
  }

  const hiddenSet = new Set<string>();
  if (Array.isArray(body?.hidden_badge_ids)) {
    for (const item of body.hidden_badge_ids) {
      const id = typeof item === "string" ? item.trim() : "";
      if (VALID_BADGE_ID_RE.test(id)) hiddenSet.add(id);
      if (hiddenSet.size >= 50) break;
    }
  }
  if (primaryBadgeId) hiddenSet.delete(primaryBadgeId);
  const hiddenList = Array.from(hiddenSet).sort();

  const res = await deps.query(
    `INSERT INTO user_badge_prefs (uid, badges_enabled, primary_badge_id, hidden_badge_ids, updated_at)
     VALUES ($1, $2, $3, $4::jsonb, NOW())
     ON CONFLICT (uid) DO UPDATE SET
         badges_enabled = EXCLUDED.badges_enabled,
         primary_badge_id = EXCLUDED.primary_badge_id,
         hidden_badge_ids = EXCLUDED.hidden_badge_ids,
         updated_at = NOW()
     RETURNING badges_enabled,
               primary_badge_id,
               hidden_badge_ids,
               FLOOR(EXTRACT(EPOCH FROM updated_at) * 1000)::bigint AS updated_at_ms`,
    [uid, badgesEnabled, primaryBadgeId, JSON.stringify(hiddenList)],
  );

  const fallbackRow = {
    badges_enabled: badgesEnabled,
    primary_badge_id: primaryBadgeId,
    hidden_badge_ids: hiddenList,
    updated_at_ms: deps.nowMs ? deps.nowMs() : Date.now(),
  };
  const prefs = normalizePrefRecord(res.rows[0] || fallbackRow);
  return jsonResponse(
    {
      ok: true,
      uid_sha256: sha256Hex(uid),
      prefs,
    },
    200,
    { "Cache-Control": "no-store" },
  );
}

async function handleDeleteUserData(request: Request, deps: HandlerDeps): Promise<Response> {
  const rlErr = await enforceRateLimits(request, deps, [
    { scope: "badge_write_h", windowMs: HOUR_MS, maxHits: 60, message: "Слишком много запросов удаления данных. Попробуйте позже." },
  ]);
  if (rlErr) return rlErr;

  let body: Record<string, unknown>;
  try {
    body = (await request.json()) as Record<string, unknown>;
  } catch {
    return jsonResponse({ error: "Ожидался корректный JSON-объект." }, 400);
  }

  const uid = typeof body?.uid === "string" ? body.uid.trim() : "";
  if (!VALID_UID_RE.test(uid)) {
    return jsonResponse({ error: "Поле uid должно содержать от 4 до 32 цифр." }, 400);
  }

  let deletedPrefs = 0;
  try {
    const prefsRes = await deps.query("DELETE FROM user_badge_prefs WHERE uid = $1 RETURNING uid", [uid]);
    deletedPrefs = prefsRes.rows?.length ?? 0;
  } catch (err) {
    if (!isMissingBadgePrefsTableError(err)) throw err;
  }

  const earlyRes = await deps.query(
    "DELETE FROM user_badges WHERE uid = $1 AND badge_id = 'early_user' RETURNING badge_id",
    [uid],
  );
  const deletedEarlyUser = earlyRes.rows?.length ?? 0;

  try {
    await deps.query("UPDATE video_chapters SET updated_by_sha256 = '' WHERE updated_by_sha256 = $1", [sha256Hex(uid)]);
  } catch {
    // Best-effort cleanup if optional column/table absent
  }

  return jsonResponse(
    {
      ok: true,
      deleted_prefs: deletedPrefs,
      deleted_early_user: deletedEarlyUser,
    },
    200,
    { "Cache-Control": "no-store" },
  );
}

async function handleAdminUserBadges(request: Request, url: URL, deps: HandlerDeps): Promise<Response> {
  const authError = await authorizeAdmin(request, deps);
  if (authError) return authError;

  const uid = (url.searchParams.get("uid") || "").trim();
  if (!VALID_UID_RE.test(uid)) {
    return jsonResponse({ error: "Параметр uid должен содержать от 4 до 32 цифр." }, 400);
  }

  const badgeRes = await deps.query(
    "SELECT id, name, description, icon, sort_order FROM badges ORDER BY sort_order ASC, id ASC",
  );
  const grantsRes = await deps.query<{ badge_id: string; granted_at: string }>(
    `SELECT ub.badge_id, ub.granted_at
     FROM user_badges ub
     JOIN badges b ON b.id = ub.badge_id
     WHERE ub.uid = $1
     ORDER BY b.sort_order ASC, ub.badge_id ASC`,
    [uid],
  );
  const badgeIds = grantsRes.rows.map((r) => String(r.badge_id));
  return jsonResponse({
    ok: true,
    uid,
    badges: badgeIds,
    grants: grantsRes.rows,
    catalog: normalizeBadges(badgeRes.rows),
  });
}

async function handleAdminOwnersList(request: Request, deps: HandlerDeps): Promise<Response> {
  const authError = await authorizeAdmin(request, deps);
  if (authError) return authError;

  const res = await deps.query<{ uid: string; badge_id: string; granted_at: string }>(
    `SELECT ub.uid, ub.badge_id, ub.granted_at
     FROM user_badges ub
     JOIN badges b ON b.id = ub.badge_id
     ORDER BY ub.granted_at DESC, b.sort_order ASC, ub.badge_id ASC
     LIMIT 300`,
  );
  const byUid = new Map<string, { uid: string; badges: string[]; last_granted_at: string }>();
  for (const row of res.rows) {
    const uid = String(row.uid || "").trim();
    const badgeId = String(row.badge_id || "").trim();
    const grantedAt = String(row.granted_at || "");
    if (!uid || !badgeId) continue;
    let entry = byUid.get(uid);
    if (!entry) {
      entry = { uid, badges: [], last_granted_at: grantedAt };
      byUid.set(uid, entry);
    }
    if (!entry.badges.includes(badgeId)) entry.badges.push(badgeId);
  }
  return jsonResponse({
    ok: true,
    owners: Array.from(byUid.values()),
    total_rows: res.rows.length,
  });
}

export interface GeminiCallOptions {
  fetchImpl?: typeof fetch;
  attemptTimeoutMs?: number;
}

export async function defaultCallGemini(
  input: GeminiCallInput,
  options: GeminiCallOptions = {},
): Promise<GeminiParsedResult> {
  const apiKey = input.apiKey.trim();
  const isExpressKey = apiKey.startsWith("AQ.");
  const fetchImpl = options.fetchImpl || fetch;
  const attemptTimeoutMs = options.attemptTimeoutMs ?? 24_000;

  const preferred = (input.preferredModel || "").trim();
  const models: string[] = [];
  if (preferred) models.push(preferred);
  for (const m of DEFAULT_GEMINI_MODELS) {
    if (!models.includes(m)) models.push(m);
  }

  const hosts = isExpressKey
    ? [
        (m: string) => `https://generativelanguage.googleapis.com/v1beta/models/${m}:generateContent`,
        (m: string) => `https://aiplatform.googleapis.com/v1/publishers/google/models/${m}:generateContent`,
      ]
    : [(m: string) => `https://generativelanguage.googleapis.com/v1beta/models/${m}:generateContent`];

  const parts: Record<string, unknown>[] = [{ text: input.prompt }];
  if (Array.isArray(input.extraParts) && input.extraParts.length > 0) {
    for (const part of input.extraParts) {
      if (part && (part.text || part.inlineData)) {
        parts.push(part as Record<string, unknown>);
      }
    }
  } else if (input.base64 && input.base64.length > 0) {
    parts.push({
      inlineData: {
        mimeType: input.mimeType || "video/mp4",
        data: input.base64,
      },
    });
  }

  const payload = {
    contents: [{ role: "user", parts }],
    generationConfig: {
      temperature: 0.1,
      responseMimeType: "application/json",
    },
  };

  let lastErr = "";
  for (const makeUrl of hosts) {
    for (const model of models) {
      const controller = new AbortController();
      const timer = setTimeout(() => controller.abort(), attemptTimeoutMs);
      let res: Response;
      try {
        res = await fetchImpl(makeUrl(model), {
          method: "POST",
          headers: {
            "Content-Type": "application/json",
            "x-goog-api-key": apiKey,
          },
          body: JSON.stringify(payload),
          signal: controller.signal,
        });
      } catch (err) {
        lastErr = `NETWORK (${model}): ${err instanceof Error ? err.message : String(err)}`;
        continue;
      } finally {
        clearTimeout(timer);
      }

      if (!res.ok) {
        const errText = await res.text().catch(() => "");
        lastErr = `HTTP ${res.status} (${model}): ${errText.slice(0, 260)}`;
        // При 503 (high demand), 429, 404 и т.п. автоматически пробуем следующую модель / хост.
        continue;
      }

      const data = (await res.json()) as Record<string, unknown>;
      const textOut = extractGeminiText(data);
      const parsed = parseGeminiJson(textOut);
      return {
        model,
        is_ad: typeof parsed.is_ad === "boolean" ? parsed.is_ad : null,
        ad_type: typeof parsed.ad_type === "string" ? parsed.ad_type : "",
        brand: typeof parsed.brand === "string" ? parsed.brand : "",
        summary: typeof parsed.summary === "string" ? parsed.summary : textOut.slice(0, 300),
        confidence: typeof parsed.confidence === "number" ? parsed.confidence : null,
        raw: parsed,
      };
    }
  }
  throw new Error(lastErr || "Модель Gemini не ответила.");
}

function extractGeminiText(data: Record<string, unknown>): string {
  const candidates = Array.isArray(data?.candidates) ? data.candidates : [];
  if (candidates.length === 0) return "";
  const content = (candidates[0] as Record<string, unknown>)?.content as Record<string, unknown> | undefined;
  const parts = Array.isArray(content?.parts) ? content.parts : [];
  const texts: string[] = [];
  for (const part of parts) {
    const t = (part as Record<string, unknown>)?.text;
    if (typeof t === "string" && t.trim().length > 0) texts.push(t);
  }
  return texts.join("\n").trim();
}

function parseGeminiJson(rawText: string): Record<string, unknown> {
  if (!rawText) return {};
  const cleaned = rawText
    .replace(/^```(?:json)?\s*/i, "")
    .replace(/\s*```$/i, "")
    .trim();
  try {
    const obj = JSON.parse(cleaned);
    if (obj && typeof obj === "object" && !Array.isArray(obj)) {
      return obj as Record<string, unknown>;
    }
  } catch {
    // Fallback below
  }
  return { summary: cleaned.slice(0, 400) };
}

async function handleReportAd(request: Request, deps: HandlerDeps): Promise<Response> {
  const rlErr = await enforceRateLimits(request, deps, [
    { scope: "ads_h", windowMs: HOUR_MS, maxHits: 30, message: "Превышен часовой лимит отправки отчётов о рекламе (30 в час)." },
    { scope: "ads_d", windowMs: DAY_MS, maxHits: 100, message: "Превышен суточный лимит отправки отчётов о рекламе (100 в сутки)." },
  ]);
  if (rlErr) return rlErr;

  let body: Record<string, unknown>;
  try {
    body = (await request.json()) as Record<string, unknown>;
  } catch {
    return jsonResponse({ error: "Ожидался корректный JSON с фрагментом видео." }, 400);
  }

  const awemeId = typeof body.aweme_id === "string" ? body.aweme_id.trim() : "";
  const startMs = Math.round(Number(body.start_ms ?? 0));
  const endMs = Math.round(Number(body.end_ms ?? 0));
  const durationMs = clampFiniteInt(body.duration_ms ?? 0, 0, 0, 1_200_000);
  const videoBase64 = typeof body.video_base64 === "string" ? body.video_base64.trim() : "";
  const mimeType = typeof body.mime_type === "string" && body.mime_type.trim()
    ? body.mime_type.trim()
    : "video/mp4";
  const saveToDataset = body.save_to_dataset === true;

  if (!VALID_AWEME_ID_RE.test(awemeId)) {
    return jsonResponse({ error: "Некорректный номер ролика." }, 400);
  }
  if (!Number.isFinite(startMs) || !Number.isFinite(endMs) || startMs < 0 || endMs <= startMs) {
    return jsonResponse({ error: "Неверный интервал: конец должен быть больше начала." }, 400);
  }
  if (endMs - startMs > 90_000) {
    return jsonResponse({ error: "Фрагмент не должен превышать 90 секунд." }, 400);
  }

  if (videoBase64.length > 0) {
    const buf = Buffer.from(videoBase64, "base64");
    if (buf.byteLength === 0 || buf.byteLength > MAX_CLIP_BYTES) {
      return jsonResponse({ error: "Размер вырезанного клипа должен быть до 16 МБ." }, 400);
    }
  }

  const aiKey = typeof deps.env?.AI_API_KEY === "string" ? deps.env.AI_API_KEY.trim() : "";
  let aiResult: GeminiParsedResult = {
    model: "",
    is_ad: null,
    ad_type: "reported",
    brand: "",
    summary: saveToDataset
      ? (videoBase64.length === 0
          ? "Отметка сохранена в общую базу метаданных (клип не передавался)."
          : "Метаданные отметки сохранены (сервис распознавания временно недоступен).")
      : "Однократная проверка завершена без сохранения фрагмента.",
    confidence: null,
    raw: {},
  };
  let aiError = "";

  if (aiKey.length > 0 && videoBase64.length > 0) {
    const prompt = [
      "Ты анализируешь временный фрагмент ролика TikTok для выявления встроенной рекламы.",
      `Выделенный интервал ролика: от ${(startMs / 1000).toFixed(1)} с до ${(endMs / 1000).toFixed(1)} с.`,
      "Определи, содержит ли фрагмент нативную интеграцию, рекламный баннер на экране, промокод, спонсорскую вставку или рекламу товара.",
      "Верни строго JSON без markdown:",
      '{"is_ad": boolean, "ad_type": "banner"|"sponsor"|"promo"|"shop"|"none", "brand": "название или пусто", "confidence": 0.0..1.0, "summary": "короткое объяснение по-русски 1-2 предложения"}',
    ].join("\n");

    try {
      const caller = deps.analyzeWithAi || defaultCallGemini;
      aiResult = await caller({
        apiKey: aiKey,
        prompt,
        mimeType,
        base64: videoBase64,
        preferredModel: deps.env?.AI_MODEL,
      });
    } catch (err) {
      aiError = err instanceof Error ? err.message : String(err);
      aiResult.summary = saveToDataset
        ? "Метаданные отметки сохранены; сервис проверки временно недоступен."
        : "Не удалось выполнить автоматическую проверку ролика.";
    }
  }

  let sampleId: number | null = null;
  if (saveToDataset) {
    const inserted = await deps.query<{ id: number }>(
      `INSERT INTO ad_samples
        (aweme_id, author_uid, start_ms, end_ms, duration_ms, clip_key, clip_bytes,
         ai_provider, ai_model, is_ad, ad_type, brand, summary, confidence, ai_raw)
       VALUES ($1, '', $2, $3, $4, '', 0, 'gemini', $5, $6, $7, $8, $9, $10, $11::jsonb)
       RETURNING id`,
      [
        awemeId,
        startMs,
        endMs,
        durationMs,
        aiResult.model,
        aiResult.is_ad,
        aiResult.ad_type,
        aiResult.brand,
        aiResult.summary,
        aiResult.confidence,
        JSON.stringify(aiResult.raw || {}),
      ],
    );
    sampleId = inserted.rows[0]?.id ?? null;
  }

  return jsonResponse(
    {
      ok: true,
      sample_id: sampleId,
      saved_metadata: saveToDataset,
      clip_saved: false,
      clip_bytes: 0,
      ai_error: aiError || undefined,
      ai: {
        is_ad: aiResult.is_ad,
        ad_type: aiResult.ad_type,
        brand: aiResult.brand,
        summary: aiResult.summary,
        confidence: aiResult.confidence,
        model: aiResult.model,
      },
    },
    200,
    { "Cache-Control": "no-store" },
  );
}

async function handleGetAdSegments(url: URL, deps: HandlerDeps): Promise<Response> {
  const awemeId = (url.searchParams.get("aweme_id") || "").trim();
  if (!VALID_AWEME_ID_RE.test(awemeId)) {
    return jsonResponse({ error: "Некорректный параметр aweme_id." }, 400);
  }
  const res = await deps.query(
    `SELECT id, start_ms, end_ms, ad_type, brand, confidence, summary, created_at
     FROM ad_samples
     WHERE aweme_id = $1 AND is_ad = TRUE
     ORDER BY created_at DESC
     LIMIT 20`,
    [awemeId],
  );
  return jsonResponse({ aweme_id: awemeId, segments: res.rows });
}

interface NormalizedAutoSegment {
  start_ms: number;
  end_ms: number;
  ad_type: string;
  brand: string;
  confidence: number;
  summary: string;
}

async function handleAutoAnalyzeAd(request: Request, deps: HandlerDeps): Promise<Response> {
  const rlErr = await enforceRateLimits(request, deps, [
    { scope: "ads_h", windowMs: HOUR_MS, maxHits: 30, message: "Превышен часовой лимит проверки рекламы (30 в час)." },
    { scope: "ads_d", windowMs: DAY_MS, maxHits: 100, message: "Превышен суточный лимит проверки рекламы (100 в сутки)." },
  ]);
  if (rlErr) return rlErr;

  let body: Record<string, unknown>;
  try {
    body = (await request.json()) as Record<string, unknown>;
  } catch {
    return jsonResponse({ error: "Ожидался корректный JSON для автоанализа." }, 400);
  }

  const awemeId = typeof body.aweme_id === "string" ? body.aweme_id.trim() : "";
  if (!VALID_AWEME_ID_RE.test(awemeId)) {
    return jsonResponse({ error: "Некорректный aweme_id." }, 400);
  }
  const saveToDataset = body.save_to_dataset === true;
  const durationMs = clampFiniteInt(body.duration_ms ?? 0, 15_000, 1000, 900_000);
  const caption = typeof body.caption === "string" ? body.caption.trim().slice(0, 400) : "";
  const rawFrames = Array.isArray(body.frames) ? body.frames : [];

  // Проверяем кэш базы данных до обращения к ИИ
  const cachedRes = await deps.query<{
    start_ms: number;
    end_ms: number;
    ad_type: string;
    brand: string;
    confidence: number;
    summary: string;
    is_ad: boolean;
  }>(
    `SELECT start_ms, end_ms, ad_type, brand, confidence, summary, is_ad
     FROM ad_samples
     WHERE aweme_id = $1 AND (is_ad = TRUE OR ad_type = 'auto_clean')
     ORDER BY created_at DESC
     LIMIT 20`,
    [awemeId],
  );
  if (cachedRes.rows.length > 0) {
    const segs = cachedRes.rows
      .filter((r) => r.is_ad === true)
      .map((r) => ({
        start_ms: Number(r.start_ms ?? 0),
        end_ms: Number(r.end_ms ?? 0),
        ad_type: String(r.ad_type ?? "sponsor"),
        brand: String(r.brand ?? ""),
        confidence: Number(r.confidence ?? 0.9),
        summary: String(r.summary ?? ""),
      }));
    return jsonResponse({ ok: true, cached: true, aweme_id: awemeId, segments: segs });
  }

  const aiKey = typeof deps.env?.AI_API_KEY === "string" ? deps.env.AI_API_KEY.trim() : "";
  if (!aiKey || rawFrames.length === 0) {
    return jsonResponse({ ok: true, cached: false, aweme_id: awemeId, segments: [] });
  }

  const extraParts: GeminiExtraPart[] = [];
  let frameBytesTotal = 0;
  let validFrames = 0;
  for (const item of rawFrames.slice(0, 10)) {
    if (!item || typeof item !== "object") continue;
    const obj = item as Record<string, unknown>;
    const tsMs = clampFiniteInt(obj.ts_ms ?? 0, 0, 0, durationMs);
    const imgB64 = typeof obj.image_base64 === "string" ? obj.image_base64.trim() : "";
    if (!imgB64 || imgB64.length > 260_000) continue;
    frameBytesTotal += Math.floor((imgB64.length * 3) / 4);
    validFrames++;
    extraParts.push({ text: `Кадр @${(tsMs / 1000).toFixed(1)}s (${tsMs}ms):` });
    extraParts.push({ inlineData: { mimeType: "image/jpeg", data: imgB64 } });
  }
  if (validFrames === 0) {
    return jsonResponse({ ok: true, cached: false, aweme_id: awemeId, segments: [] });
  }

  const prompt = [
    "Ты определяешь встроенную рекламу, спонсорские вставки, баннеры, промокоды, интеграции товаров или полностью рекламный ролик TikTok по набору кадров с точными таймкодами.",
    `Длительность ролика: ${durationMs} ms.`,
    caption ? `Описание ролика: ${caption}` : "",
    "Верни строго JSON без markdown:",
    '{"has_ad": boolean, "full_video_ad": boolean, "segments": [{"start_ms": int, "end_ms": int, "ad_type": "banner"|"sponsor"|"promo"|"shop"|"full", "brand": string, "confidence": 0.0..1.0, "summary": "кратко 1 фраза"}]}',
  ]
    .filter(Boolean)
    .join("\n");

  let segments: NormalizedAutoSegment[] = [];
  let aiModel = "";
  try {
    const caller = deps.analyzeWithAi || defaultCallGemini;
    const aiOut = await caller({
      apiKey: aiKey,
      prompt,
      mimeType: "image/jpeg",
      base64: "",
      extraParts,
      preferredModel: deps.env?.AI_MODEL,
    });
    aiModel = aiOut.model || "";
    const rawObj = aiOut.raw || {};
    const rawSegs = Array.isArray(rawObj.segments) ? rawObj.segments : [];
    for (const s of rawSegs) {
      if (!s || typeof s !== "object") continue;
      const seg = s as Record<string, unknown>;
      const startMs = clampFiniteInt(seg.start_ms ?? 0, 0, 0, Math.max(0, durationMs - 500));
      const endMs = clampFiniteInt(seg.end_ms ?? durationMs, durationMs, startMs + 800, durationMs);
      const conf = Number(seg.confidence ?? aiOut.confidence ?? 0.75);
      if (!Number.isFinite(conf) || conf < 0.55 || endMs - startMs < 900) continue;
      segments.push({
        start_ms: startMs,
        end_ms: endMs,
        ad_type: typeof seg.ad_type === "string" && seg.ad_type ? seg.ad_type.slice(0, 32) : "sponsor",
        brand: typeof seg.brand === "string" ? seg.brand.slice(0, 80) : "",
        confidence: Math.min(1, Math.max(0, conf)),
        summary: typeof seg.summary === "string" ? seg.summary.slice(0, 220) : "Рекламная вставка",
      });
    }
    if (segments.length === 0 && rawObj.full_video_ad === true && aiOut.is_ad !== false) {
      segments.push({
        start_ms: 0,
        end_ms: durationMs,
        ad_type: "full",
        brand: aiOut.brand || "",
        confidence: Math.min(1, Math.max(0.65, Number(aiOut.confidence ?? 0.8))),
        summary: aiOut.summary || "Полностью рекламный ролик",
      });
    }
  } catch (err) {
    return jsonResponse({
      ok: true,
      cached: false,
      aweme_id: awemeId,
      segments: [],
      ai_error: err instanceof Error ? err.message : String(err),
    });
  }

  if (saveToDataset) {
    if (segments.length > 0) {
      for (const seg of segments.slice(0, 4)) {
        await deps.query(
          `INSERT INTO ad_samples
            (aweme_id, author_uid, start_ms, end_ms, duration_ms, clip_key, clip_bytes,
             ai_provider, ai_model, is_ad, ad_type, brand, summary, confidence, ai_raw)
           VALUES ($1, '', $2, $3, $4, 'auto_meta', 0, 'gemini', $5, TRUE, $6, $7, $8, $9, $10::jsonb)`,
          [
            awemeId,
            seg.start_ms,
            seg.end_ms,
            durationMs,
            aiModel,
            seg.ad_type,
            seg.brand,
            seg.summary,
            seg.confidence,
            JSON.stringify(seg),
          ],
        );
      }
    } else {
      await deps.query(
        `INSERT INTO ad_samples
          (aweme_id, author_uid, start_ms, end_ms, duration_ms, clip_key, clip_bytes,
           ai_provider, ai_model, is_ad, ad_type, brand, summary, confidence, ai_raw)
         VALUES ($1, '', 0, $2, $3, 'auto_meta', 0, 'gemini', $4, FALSE, 'auto_clean', '', 'Реклама не найдена', 0.9, '{}'::jsonb)`,
        [awemeId, Math.min(1000, durationMs), durationMs, aiModel],
      );
    }
  }

  return jsonResponse({ ok: true, cached: false, aweme_id: awemeId, model: aiModel, segments });
}

interface NormalizedChapter {
  start_ms: number;
  end_ms: number;
  title: string;
}

function normalizeChapters(rawList: unknown, durationMs: number): NormalizedChapter[] {
  if (!Array.isArray(rawList)) return [];
  const capDur = Math.max(1000, durationMs || 60_000);
  const cleaned: NormalizedChapter[] = [];
  for (const item of rawList.slice(0, 15)) {
    if (!item || typeof item !== "object") continue;
    const obj = item as Record<string, unknown>;
    const startRaw = Math.round(Number(obj.start_ms ?? 0));
    const endRaw = Math.round(Number(obj.end_ms ?? capDur));
    if (!Number.isFinite(startRaw) || !Number.isFinite(endRaw)) continue;
    const startMs = Math.max(0, Math.min(capDur - 500, startRaw));
    const endMs = Math.max(startMs + 500, Math.min(capDur, endRaw));
    const titleRaw = typeof obj.title === "string" ? obj.title.replace(/\s+/g, " ").trim() : "";
    if (!titleRaw) continue;
    cleaned.push({
      start_ms: startMs,
      end_ms: endMs,
      title: titleRaw.slice(0, 48),
    });
  }
  cleaned.sort((a, b) => a.start_ms - b.start_ms || a.end_ms - b.end_ms);
  return cleaned;
}

async function handleGetVideoChaptersCatalog(request: Request, deps: HandlerDeps): Promise<Response> {
  const res = await deps.query<{ aweme_id: string }>(
    `SELECT aweme_id
     FROM video_chapters
     WHERE jsonb_array_length(chapters) > 0
     ORDER BY aweme_id ASC`,
  );
  const hashSet = new Set<string>();
  for (const row of res.rows || []) {
    const id = String(row.aweme_id ?? "").trim();
    if (id) hashSet.add(sha256Hex(id));
  }
  const allHashes = Array.from(hashSet).sort();
  const threshold = Math.max(1, Math.round(deps.chapterPrefixThreshold ?? DEFAULT_CHAPTER_PREFIX_THRESHOLD));
  const usePrefix = allHashes.length > threshold;
  const version = sha256Hex(JSON.stringify({ total: allHashes.length, hashes: allHashes })).slice(0, 24);
  const etag = `"${version}"`;

  const ifNoneMatch = request.headers.get("If-None-Match");
  if (ifNoneMatch && ifNoneMatch.replace(/^W\//, "").trim() === etag) {
    return new Response(null, {
      status: 304,
      headers: {
        ETag: etag,
        "Cache-Control": "public, max-age=1800",
      },
    });
  }

  return jsonResponse(
    {
      ok: true,
      hash_scheme: "sha256-aweme-v1",
      mode: usePrefix ? "prefix" : "full",
      prefix_len: usePrefix ? 4 : 0,
      total: allHashes.length,
      version,
      hashes: usePrefix ? [] : allHashes,
    },
    200,
    {
      ETag: etag,
      "Cache-Control": "public, max-age=1800",
    },
  );
}

async function handleGetVideoChaptersPrefix(request: Request, url: URL, deps: HandlerDeps): Promise<Response> {
  const prefix = (url.searchParams.get("p") || "").trim().toLowerCase();
  if (!VALID_PREFIX_RE.test(prefix)) {
    return jsonResponse({ error: "Параметр p должен содержать 4 или 5 символов префикса SHA-256." }, 400);
  }

  const res = await deps.query<{ aweme_id?: string; aweme_sha256?: string }>(
    `SELECT aweme_id
     FROM video_chapters
     WHERE jsonb_array_length(chapters) > 0
       AND encode(sha256(convert_to(aweme_id, 'UTF8')), 'hex') LIKE ($1 || '%')
     ORDER BY aweme_id ASC`,
    [prefix],
  );
  const hashSet = new Set<string>();
  for (const row of res.rows || []) {
    const pre = String(row.aweme_sha256 ?? "").trim().toLowerCase();
    const id = String(row.aweme_id ?? "").trim();
    const h = pre || (id ? sha256Hex(id) : "");
    if (h && h.startsWith(prefix)) hashSet.add(h);
  }
  const hashes = Array.from(hashSet).sort();
  const version = sha256Hex(JSON.stringify({ prefix, hashes })).slice(0, 24);
  const etag = `"${version}"`;

  const ifNoneMatch = request.headers.get("If-None-Match");
  if (ifNoneMatch && ifNoneMatch.replace(/^W\//, "").trim() === etag) {
    return new Response(null, {
      status: 304,
      headers: {
        ETag: etag,
        "Cache-Control": "public, max-age=1800",
      },
    });
  }

  return jsonResponse(
    {
      ok: true,
      hash_scheme: "sha256-aweme-v1",
      prefix,
      version,
      hashes,
    },
    200,
    {
      ETag: etag,
      "Cache-Control": "public, max-age=1800",
    },
  );
}

async function handleGetVideoChapters(url: URL, deps: HandlerDeps): Promise<Response> {
  const awemeId = (url.searchParams.get("aweme_id") || "").trim();
  if (!VALID_AWEME_ID_RE.test(awemeId)) {
    return jsonResponse({ error: "Некорректный параметр aweme_id." }, 400);
  }
  const res = await deps.query<{
    aweme_id: string;
    duration_ms: number;
    chapters: unknown;
    ai_model: string;
    updated_at: string;
  }>(
    `SELECT aweme_id, duration_ms, chapters, ai_model, updated_at
     FROM video_chapters
     WHERE aweme_id = $1
     LIMIT 1`,
    [awemeId],
  );
  if (res.rows.length === 0) {
    return jsonResponse(
      { ok: true, aweme_id: awemeId, duration_ms: 0, has_chapters: false, chapters: [] },
      200,
      { "Cache-Control": "public, max-age=60" },
    );
  }
  const row = res.rows[0];
  const durationMs = Math.max(0, Number(row.duration_ms ?? 0));
  let rawChapters = row.chapters;
  if (typeof rawChapters === "string") {
    try {
      rawChapters = JSON.parse(rawChapters);
    } catch {
      rawChapters = [];
    }
  }
  const chapters = normalizeChapters(rawChapters, durationMs || 600_000);
  return jsonResponse(
    {
      ok: true,
      aweme_id: awemeId,
      duration_ms: durationMs,
      has_chapters: chapters.length > 0,
      chapters,
      model: String(row.ai_model ?? ""),
      updated_at: row.updated_at ? String(row.updated_at) : undefined,
    },
    200,
    { "Cache-Control": "public, max-age=120" },
  );
}

async function handlePostVideoChapters(request: Request, deps: HandlerDeps): Promise<Response> {
  const rlErr = await enforceRateLimits(request, deps, [
    { scope: "chapters_h", windowMs: HOUR_MS, maxHits: 15, message: "Превышен лимит создания и правки частей видео (15 в час)." },
  ]);
  if (rlErr) return rlErr;

  let body: Record<string, unknown>;
  try {
    body = (await request.json()) as Record<string, unknown>;
  } catch {
    return jsonResponse({ error: "Ожидался корректный JSON." }, 400);
  }

  const uid = typeof body.uid === "string" ? body.uid.trim() : "";
  const awemeId = typeof body.aweme_id === "string" ? body.aweme_id.trim() : "";
  const durationMs = clampFiniteInt(body.duration_ms ?? 0, 60_000, 1000, 1_200_000);
  const caption = typeof body.caption === "string" ? body.caption.trim().slice(0, 400) : "";
  const mode = typeof body.mode === "string" ? body.mode.trim().toLowerCase() : "";

  if (!VALID_UID_RE.test(uid)) {
    return jsonResponse({ error: "Некорректный UID пользователя." }, 400);
  }
  if (!VALID_AWEME_ID_RE.test(awemeId)) {
    return jsonResponse({ error: "Некорректный aweme_id." }, 400);
  }

  const roleRes = await deps.query<{ badge_id: string }>(
    `SELECT badge_id
     FROM user_badges
     WHERE uid = $1 AND badge_id IN ('tester', 'developer')
     LIMIT 1`,
    [uid],
  );
  if (roleRes.rows.length === 0) {
    return jsonResponse(
      { error: "Разделять видео и изменять части могут только пользователи со значком «Тестер» или «Разработчик»." },
      403,
    );
  }

  const uidHash = sha256Hex(uid);

  if (mode === "save" || (Array.isArray(body.chapters) && !Array.isArray(body.frames))) {
    const editedChapters = normalizeChapters(body.chapters, durationMs);
    await deps.query(
      `INSERT INTO video_chapters (aweme_id, duration_ms, chapters, updated_by_sha256, ai_model, updated_at)
       VALUES ($1, $2, $3::jsonb, $4, 'manual', NOW())
       ON CONFLICT (aweme_id) DO UPDATE SET
         duration_ms = EXCLUDED.duration_ms,
         chapters = EXCLUDED.chapters,
         updated_by_sha256 = EXCLUDED.updated_by_sha256,
         ai_model = EXCLUDED.ai_model,
         updated_at = NOW()`,
      [awemeId, durationMs, JSON.stringify(editedChapters), uidHash],
    );
    return jsonResponse({
      ok: true,
      edited: true,
      aweme_id: awemeId,
      duration_ms: durationMs,
      chapters: editedChapters,
      model: "manual",
    });
  }

  const aiKey = typeof deps.env?.AI_API_KEY === "string" ? deps.env.AI_API_KEY.trim() : "";
  if (!aiKey) {
    return jsonResponse({ error: "Ключ ИИ не настроен на сервере." }, 503);
  }

  const rawFrames = Array.isArray(body.frames) ? body.frames : [];
  const extraParts: GeminiExtraPart[] = [];
  let validFrames = 0;
  for (const item of rawFrames.slice(0, 12)) {
    if (!item || typeof item !== "object") continue;
    const obj = item as Record<string, unknown>;
    const tsMs = clampFiniteInt(obj.ts_ms ?? 0, 0, 0, durationMs);
    const imgB64 = typeof obj.image_base64 === "string" ? obj.image_base64.trim() : "";
    if (!imgB64 || imgB64.length > 260_000) continue;
    validFrames++;
    extraParts.push({ text: `Кадр @${(tsMs / 1000).toFixed(1)}s (${tsMs}ms):` });
    extraParts.push({ inlineData: { mimeType: "image/jpeg", data: imgB64 } });
  }
  if (validFrames === 0) {
    return jsonResponse({ error: "Не переданы кадры видео для анализа частей." }, 400);
  }

  const prompt = [
    "Ты разбиваешь видеоролик TikTok на логические смысловые части (главы), чтобы зритель мог удобно переключаться по фрагментам.",
    `Длительность ролика: ${durationMs} ms.`,
    caption ? `Описание ролика: ${caption}` : "",
    "Правила:",
    "- Верни от 2 до 8 частей по порядку от начала ролика до конца.",
    "- Названия частей короткие и понятные на русском (2-4 слова, например: «Завязка», «Основная тема», «Пример на экране», «Итог»).",
    "- Если в ролике есть рекламная интеграция — выдели её отдельной частью с пометкой «Реклама».",
    "Верни строго JSON без markdown:",
    '{"chapters": [{"start_ms": int, "end_ms": int, "title": "название"}], "summary": "1 фраза"}',
  ]
    .filter(Boolean)
    .join("\n");

  let chapters: NormalizedChapter[] = [];
  let aiModel = "";
  try {
    const caller = deps.analyzeWithAi || defaultCallGemini;
    const aiOut = await caller({
      apiKey: aiKey,
      prompt,
      mimeType: "image/jpeg",
      base64: "",
      extraParts,
      preferredModel: deps.env?.AI_MODEL,
    });
    aiModel = aiOut.model || "";
    const rawObj = aiOut.raw || {};
    chapters = normalizeChapters(rawObj.chapters, durationMs);
  } catch (err) {
    return jsonResponse(
      { error: `Ошибка ИИ: ${err instanceof Error ? err.message : String(err)}` },
      502,
    );
  }

  if (chapters.length === 0) {
    return jsonResponse({ error: "Нейросеть не смогла выделить части в этом видео." }, 422);
  }

  await deps.query(
    `INSERT INTO video_chapters (aweme_id, duration_ms, chapters, updated_by_sha256, ai_model, updated_at)
     VALUES ($1, $2, $3::jsonb, $4, $5, NOW())
     ON CONFLICT (aweme_id) DO UPDATE SET
       duration_ms = EXCLUDED.duration_ms,
       chapters = EXCLUDED.chapters,
       updated_by_sha256 = EXCLUDED.updated_by_sha256,
       ai_model = EXCLUDED.ai_model,
       updated_at = NOW()`,
    [awemeId, durationMs, JSON.stringify(chapters), uidHash, aiModel],
  );

  return jsonResponse({
    ok: true,
    edited: false,
    aweme_id: awemeId,
    duration_ms: durationMs,
    chapters,
    model: aiModel,
  });
}

async function handleVoiceTranscribe(request: Request, deps: HandlerDeps): Promise<Response> {
  const rlErr = await enforceRateLimits(request, deps, [
    { scope: "voice_h", windowMs: HOUR_MS, maxHits: 20, message: "Превышен часовой лимит голосового поиска (20 в час)." },
    { scope: "voice_d", windowMs: DAY_MS, maxHits: 60, message: "Превышен суточный лимит голосового поиска (60 в сутки)." },
  ]);
  if (rlErr) return rlErr;

  let body: Record<string, unknown>;
  try {
    body = (await request.json()) as Record<string, unknown>;
  } catch {
    return jsonResponse({ error: "Ожидался корректный JSON с аудиозаписью." }, 400);
  }

  const audioBase64 = typeof body.audio_base64 === "string" ? body.audio_base64.trim() : "";
  const rawMime = typeof body.mime_type === "string" ? body.mime_type.trim().toLowerCase() : "audio/mp4";
  const lang = typeof body.lang === "string" && body.lang.trim() ? body.lang.trim().slice(0, 24) : "ru-RU";

  if (!audioBase64) {
    return jsonResponse({ error: "Аудиозапись не передана." }, 400);
  }
  if (!ALLOWED_AUDIO_MIMES.has(rawMime)) {
    return jsonResponse({ error: "Неподдерживаемый формат аудио." }, 400);
  }
  const buf = Buffer.from(audioBase64, "base64");
  if (buf.byteLength < 128 || buf.byteLength > MAX_AUDIO_BYTES) {
    return jsonResponse({ error: "Размер аудиозаписи должен быть от 128 байт до 6 МБ." }, 400);
  }

  const aiKey = typeof deps.env?.AI_API_KEY === "string" ? deps.env.AI_API_KEY.trim() : "";
  if (!aiKey) {
    return jsonResponse({ error: "Распознавание голоса временно недоступно (не задан ключ ИИ)." }, 503);
  }

  const geminiMime = rawMime === "audio/m4a" ? "audio/mp4" : rawMime === "audio/x-wav" ? "audio/wav" : rawMime;
  const prompt = [
    "Ты распознаёшь голосовой поисковый запрос для TikTok.",
    `Язык пользователя: ${lang}.`,
    "Точно расшифруй речь на аудиозаписи в краткий поисковый запрос (преимущественно на русском, сохраняя английские названия игр, брендов, фильмов и песен как звучит в запросе).",
    "Убери слова-паразиты, не добавляй кавычек, точки в конце и пояснений. Если речь неразборчива или тишина — верни пустую строку.",
    "Верни строго JSON без markdown:",
    '{"query": "распознанный запрос", "confidence": 0.0..1.0}',
  ].join("\n");

  try {
    const caller = deps.analyzeWithAi || defaultCallGemini;
    const aiOut = await caller({
      apiKey: aiKey,
      prompt,
      mimeType: geminiMime,
      base64: audioBase64,
      preferredModel: deps.env?.AI_MODEL,
    });
    const rawObj = aiOut.raw || {};
    const queryRaw = typeof rawObj.query === "string" ? rawObj.query : "";
    const query = queryRaw
      .replace(/^["«»„"]+|["«»„".!?]+$/g, "")
      .replace(/\s+/g, " ")
      .trim()
      .slice(0, 140);
    const conf = typeof rawObj.confidence === "number" ? rawObj.confidence : aiOut.confidence ?? 0.9;
    return jsonResponse({
      ok: true,
      query,
      confidence: Math.min(1, Math.max(0, Number(conf) || 0)),
      model: aiOut.model || "",
    });
  } catch (err) {
    return jsonResponse(
      { error: `Ошибка распознавания речи: ${err instanceof Error ? err.message : String(err)}` },
      502,
    );
  }
}

export async function handleRequest(request: Request, deps: HandlerDeps): Promise<Response> {
  const expectedRelay = typeof deps.env?.RELAY_SHARED_SECRET === "string" ? deps.env.RELAY_SHARED_SECRET.trim() : "";
  if (expectedRelay.length > 0) {
    const presentedRelay = (request.headers.get("x-driggy-relay-secret") || "").trim();
    if (!presentedRelay || !constantTimeEqual(presentedRelay, expectedRelay)) {
      return jsonResponse(
        { error: "Прямой доступ отключён. Используйте адрес https://driggy-api.vercel.app." },
        403,
      );
    }
  }

  const url = new URL(request.url);
  const path = url.pathname.replace(/\/+$/, "") || "/";

  if ((request.method === "GET" || request.method === "HEAD") && (path === "/health" || path === "/")) {
    if (request.method === "HEAD") {
      return new Response(null, {
        status: 200,
        headers: {
          "Content-Type": "application/json; charset=utf-8",
          "Cache-Control": "no-store",
        },
      });
    }
    return jsonResponse({ ok: true, service: "driggy-api", schema: "sha256-uid-v1" });
  }
  if (request.method === "GET" && path === "/v1/badges/snapshot") {
    return handlePublicSnapshot(request, deps);
  }
  if (request.method === "GET" && path === "/v1/badges/prefix") {
    return handlePublicPrefix(request, url, deps);
  }
  if (request.method === "POST" && path === "/v1/badges/early-user") {
    return handleClaimEarlyUser(request, deps);
  }
  if (request.method === "GET" && path === "/v1/badges/prefs") {
    return handleGetBadgePrefs(url, deps);
  }
  if (request.method === "POST" && path === "/v1/badges/prefs") {
    return handlePostBadgePrefs(request, deps);
  }
  if (request.method === "POST" && path === "/v1/badges/data/delete") {
    return handleDeleteUserData(request, deps);
  }
  if (request.method === "GET" && path === "/v1/admin/badges/user") {
    return handleAdminUserBadges(request, url, deps);
  }
  if (request.method === "GET" && path === "/v1/admin/badges/owners") {
    return handleAdminOwnersList(request, deps);
  }
  if (request.method === "POST" && path === "/v1/admin/badges/grant") {
    return handleAdminBadgeMutation(request, deps, true);
  }
  if (request.method === "POST" && path === "/v1/admin/badges/revoke") {
    return handleAdminBadgeMutation(request, deps, false);
  }
  if (request.method === "POST" && path === "/v1/ads/report") {
    return handleReportAd(request, deps);
  }
  if (request.method === "POST" && path === "/v1/ads/auto-analyze") {
    return handleAutoAnalyzeAd(request, deps);
  }
  if (request.method === "GET" && path === "/v1/ads/segments") {
    return handleGetAdSegments(url, deps);
  }
  if (request.method === "GET" && path === "/v1/videos/chapters/catalog") {
    return handleGetVideoChaptersCatalog(request, deps);
  }
  if (request.method === "GET" && path === "/v1/videos/chapters/prefix") {
    return handleGetVideoChaptersPrefix(request, url, deps);
  }
  if (request.method === "GET" && path === "/v1/videos/chapters") {
    return handleGetVideoChapters(url, deps);
  }
  if (request.method === "POST" && path === "/v1/videos/chapters") {
    return handlePostVideoChapters(request, deps);
  }
  if (request.method === "POST" && path === "/v1/voice/transcribe") {
    return handleVoiceTranscribe(request, deps);
  }

  return jsonResponse({ error: "Маршрут не найден." }, 404);
}
