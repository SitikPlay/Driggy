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
  uploadClip?: (key: string, bytes: Uint8Array, contentType: string) => Promise<void>;
  analyzeWithAi?: (input: GeminiCallInput) => Promise<GeminiParsedResult>;
  env: {
    AI_API_KEY?: string;
    AI_MODEL?: string;
    ADMIN_SECRET?: string;
  };
}

const VALID_PREFIX_RE = /^[0-9a-f]{4,5}$/;
const VALID_UID_RE = /^[0-9]{4,32}$/;
const VALID_BADGE_ID_RE = /^[a-z0-9_]{2,40}$/;
const VALID_AWEME_ID_RE = /^[0-9A-Za-z_-]{1,64}$/;
const MAX_CLIP_BYTES = 16 * 1024 * 1024;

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

function authorizeAdmin(request: Request, deps: HandlerDeps): Response | null {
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
    return jsonResponse({ error: "Неверный пароль администратора." }, 401);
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
  const versionHash = sha256Hex(JSON.stringify({ badges, owners }));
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
  const etag = `"${sha256Hex(JSON.stringify({ prefix, badges, owners })).slice(0, 24)}"`;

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
    },
    200,
    {
      ETag: etag,
      "Cache-Control": "public, max-age=120",
    },
  );
}

async function handleAdminBadgeMutation(request: Request, deps: HandlerDeps, grant: boolean): Promise<Response> {
  const authError = authorizeAdmin(request, deps);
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

async function handleAdminUserBadges(request: Request, url: URL, deps: HandlerDeps): Promise<Response> {
  const authError = authorizeAdmin(request, deps);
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
  const authError = authorizeAdmin(request, deps);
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
  let body: Record<string, unknown>;
  try {
    body = (await request.json()) as Record<string, unknown>;
  } catch {
    return jsonResponse({ error: "Ожидался корректный JSON с фрагментом видео." }, 400);
  }

  const awemeId = typeof body.aweme_id === "string" ? body.aweme_id.trim() : "";
  const authorUid = typeof body.author_uid === "string" ? body.author_uid.trim().slice(0, 40) : "";
  const startMs = Math.round(Number(body.start_ms ?? 0));
  const endMs = Math.round(Number(body.end_ms ?? 0));
  const durationMs = Math.max(0, Math.round(Number(body.duration_ms ?? 0)));
  const videoBase64 = typeof body.video_base64 === "string" ? body.video_base64.trim() : "";
  const mimeType = typeof body.mime_type === "string" && body.mime_type.trim()
    ? body.mime_type.trim()
    : "video/mp4";

  if (!VALID_AWEME_ID_RE.test(awemeId)) {
    return jsonResponse({ error: "Некорректный aweme_id видео." }, 400);
  }
  if (!Number.isFinite(startMs) || !Number.isFinite(endMs) || startMs < 0 || endMs <= startMs) {
    return jsonResponse({ error: "Неверный интервал: end_ms должен быть больше start_ms." }, 400);
  }
  if (endMs - startMs > 90_000) {
    return jsonResponse({ error: "Фрагмент не должен превышать 90 секунд." }, 400);
  }

  let clipBytes = 0;
  let clipKey = "";
  let clipSaved = false;

  if (videoBase64.length > 0) {
    const buf = Buffer.from(videoBase64, "base64");
    clipBytes = buf.byteLength;
    if (clipBytes === 0 || clipBytes > MAX_CLIP_BYTES) {
      return jsonResponse({ error: "Размер вырезанного клипа должен быть до 16 МБ." }, 400);
    }
    if (deps.uploadClip) {
      const stamp = new Date().toISOString().replace(/[:.]/g, "-");
      const ext = mimeType.includes("png") ? "png" : mimeType.includes("jpeg") || mimeType.includes("jpg") ? "jpg" : "mp4";
      const candidateKey = `clips/${awemeId}/${stamp}_${startMs}_${endMs}.${ext}`;
      try {
        await deps.uploadClip(candidateKey, buf, mimeType);
        clipKey = candidateKey;
        clipSaved = true;
      } catch (err) {
        console.error("Object storage upload warning:", err);
      }
    }
  }

  const aiKey = typeof deps.env?.AI_API_KEY === "string" ? deps.env.AI_API_KEY.trim() : "";
  let aiResult: GeminiParsedResult = {
    model: "",
    is_ad: null,
    ad_type: "pending_dataset",
    brand: "",
    summary: videoBase64.length === 0
      ? "Сохранено в обучающий датасет сервера (видеофрагмент не передан)."
      : "Сохранено в обучающий датасет сервера (ключ ИИ не настроен на сервере).",
    confidence: null,
    raw: {},
  };
  let aiError = "";

  if (aiKey.length > 0 && videoBase64.length > 0) {
    const prompt = [
      "Ты анализируешь вырезанный фрагмент ролика TikTok для обучения классификатора встроенной рекламы.",
      `Выделенный пользователем интервал исходного ролика: от ${(startMs / 1000).toFixed(1)} с до ${(endMs / 1000).toFixed(1)} с.`,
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
      aiResult.summary = `Клип сохранён в базу датасета; ошибка вызова ИИ: ${aiError}`;
    }
  }

  const inserted = await deps.query<{ id: number }>(
    `INSERT INTO ad_samples
      (aweme_id, author_uid, start_ms, end_ms, duration_ms, clip_key, clip_bytes,
       ai_provider, ai_model, is_ad, ad_type, brand, summary, confidence, ai_raw)
     VALUES ($1, $2, $3, $4, $5, $6, $7, 'gemini', $8, $9, $10, $11, $12, $13, $14::jsonb)
     RETURNING id`,
    [
      awemeId,
      authorUid,
      startMs,
      endMs,
      durationMs,
      clipKey,
      clipBytes,
      aiResult.model,
      aiResult.is_ad,
      aiResult.ad_type,
      aiResult.brand,
      aiResult.summary,
      aiResult.confidence,
      JSON.stringify(aiResult.raw || {}),
    ],
  );

  const sampleId = inserted.rows[0]?.id ?? null;
  return jsonResponse(
    {
      ok: true,
      sample_id: sampleId,
      clip_saved: clipSaved,
      clip_bytes: clipBytes,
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
  const authorUid = typeof body.author_uid === "string" ? body.author_uid.trim().slice(0, 40) : "";
  const durationMs = Math.max(1000, Math.min(900_000, Math.round(Number(body.duration_ms ?? 0))));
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
    const tsMs = Math.max(0, Math.min(durationMs, Math.round(Number(obj.ts_ms ?? 0))));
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
      const startMs = Math.max(0, Math.min(durationMs - 500, Math.round(Number(seg.start_ms ?? 0))));
      const endMs = Math.max(startMs + 800, Math.min(durationMs, Math.round(Number(seg.end_ms ?? durationMs))));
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

  if (segments.length > 0) {
    for (const seg of segments.slice(0, 4)) {
      await deps.query(
        `INSERT INTO ad_samples
          (aweme_id, author_uid, start_ms, end_ms, duration_ms, clip_key, clip_bytes,
           ai_provider, ai_model, is_ad, ad_type, brand, summary, confidence, ai_raw)
         VALUES ($1, $2, $3, $4, $5, 'auto_frames', $6, 'gemini', $7, TRUE, $8, $9, $10, $11, $12::jsonb)`,
        [
          awemeId,
          authorUid,
          seg.start_ms,
          seg.end_ms,
          durationMs,
          frameBytesTotal,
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
       VALUES ($1, $2, 0, $3, $4, 'auto_frames', $5, 'gemini', $6, FALSE, 'auto_clean', '', 'Реклама не найдена', 0.9, '{}'::jsonb)`,
      [awemeId, authorUid, Math.min(1000, durationMs), durationMs, frameBytesTotal, aiModel],
    );
  }

  return jsonResponse({ ok: true, cached: false, aweme_id: awemeId, model: aiModel, segments });
}

export async function handleRequest(request: Request, deps: HandlerDeps): Promise<Response> {
  const url = new URL(request.url);
  const path = url.pathname.replace(/\/+$/, "") || "/";

  if (request.method === "GET" && (path === "/health" || path === "/")) {
    return jsonResponse({ ok: true, service: "driggy-api", schema: "sha256-uid-v1" });
  }
  if (request.method === "GET" && path === "/v1/badges/snapshot") {
    return handlePublicSnapshot(request, deps);
  }
  if (request.method === "GET" && path === "/v1/badges/prefix") {
    return handlePublicPrefix(request, url, deps);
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

  return jsonResponse({ error: "Маршрут не найден." }, 404);
}
