/*
 * Driggy — тонкий API значков поверх Neon Postgres (Cloudflare Worker).
 * Copyright (C) 2026 Driggy Contributors
 * Лицензия: GNU General Public License v3.0 or later (см. ../LICENSE и ../NOTICE.md).
 *
 * Архитектура приватности:
 * - Публичные маршруты строго read-only; клиент никогда не пишет в базу и не отправляет точный UID.
 * - Маршрут GET /v1/badges/snapshot отдаёт весь каталог + SHA-256 хеши владельцев с ETag-кэшированием.
 * - Маршрут GET /v1/badges/prefix?p=xxxx отдаёт только бакет по 4-5-символьному префиксу SHA-256
 *   для больших баз без раскрытия конкретного просматриваемого профиля.
 * - Вся база содержит только публичный числовой UID TikTok, id значка и дату выдачи.
 * - Секреты (DATABASE_URL, ADMIN_SECRET) задаются исключительно через переменные окружения/Secrets.
 */

const VALID_PREFIX_RE = /^[0-9a-f]{4,5}$/;
const VALID_UID_RE = /^[0-9]{4,32}$/;
const VALID_BADGE_ID_RE = /^[a-z0-9_]{2,40}$/;
// 2027-01-01T00:00:00+03:00 (2026-12-31T21:00:00.000Z)
export const EARLY_USER_PROMO_DEADLINE_MS = Date.UTC(2026, 11, 31, 21, 0, 0);

export async function sha256Hex(text) {
  const bytes = new TextEncoder().encode(text);
  const digest = await crypto.subtle.digest('SHA-256', bytes);
  return [...new Uint8Array(digest)]
    .map((b) => b.toString(16).padStart(2, '0'))
    .join('');
}

export function constantTimeEqual(a, b) {
  if (typeof a !== 'string' || typeof b !== 'string') return false;
  const maxLen = Math.max(a.length, b.length);
  let diff = a.length ^ b.length;
  for (let i = 0; i < maxLen; i++) {
    const ca = i < a.length ? a.charCodeAt(i) : 0;
    const cb = i < b.length ? b.charCodeAt(i) : 0;
    diff |= ca ^ cb;
  }
  return diff === 0;
}

function jsonResponse(body, status = 200, extraHeaders = {}) {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      'Content-Type': 'application/json; charset=utf-8',
      'X-Content-Type-Options': 'nosniff',
      ...extraHeaders,
    },
  });
}

function normalizeBadges(rows) {
  return (rows || []).map((r) => ({
    id: String(r.id),
    name: String(r.name),
    description: String(r.description),
    icon: String(r.icon),
    sort_order: Number(r.sort_order ?? 0),
  }));
}

async function groupOwnersBySha256(rows) {
  const byHash = Object.create(null);
  for (const row of rows || []) {
    const uid = String(row.uid ?? '').trim();
    const precomputed = String(row.uid_sha256 ?? '').trim().toLowerCase();
    const badgeId = String(row.badge_id ?? '').trim();
    if ((!uid && !precomputed) || !badgeId) continue;
    const hash = precomputed || (await sha256Hex(uid));
    if (!byHash[hash]) {
      byHash[hash] = [];
    }
    if (!byHash[hash].includes(badgeId)) {
      byHash[hash].push(badgeId);
    }
  }
  const sortedHashes = Object.keys(byHash).sort();
  const ordered = {};
  for (const h of sortedHashes) {
    ordered[h] = byHash[h];
  }
  return ordered;
}

async function handlePublicSnapshot(request, sql) {
  const badgeRows = await sql`
    SELECT id, name, description, icon, sort_order
    FROM badges
    ORDER BY sort_order ASC, id ASC
  `;
  const ownerRows = await sql`
    SELECT ub.uid, ub.badge_id
    FROM user_badges ub
    JOIN badges b ON b.id = ub.badge_id
    ORDER BY b.sort_order ASC, ub.badge_id ASC, ub.granted_at ASC
  `;

  const badges = normalizeBadges(badgeRows);
  const owners = await groupOwnersBySha256(ownerRows);
  const canonicalPayload = JSON.stringify({ badges, owners });
  const versionHash = await sha256Hex(canonicalPayload);
  const etag = `"${versionHash.slice(0, 24)}"`;

  const ifNoneMatch = request.headers.get('If-None-Match');
  if (ifNoneMatch && ifNoneMatch.replace(/^W\//, '').trim() === etag) {
    return new Response(null, {
      status: 304,
      headers: {
        ETag: etag,
        'Cache-Control': 'public, max-age=300',
      },
    });
  }

  return jsonResponse(
    {
      version: versionHash.slice(0, 24),
      hash_scheme: 'sha256-uid-v1',
      badges,
      owners,
    },
    200,
    {
      ETag: etag,
      'Cache-Control': 'public, max-age=300',
    },
  );
}

async function handlePublicPrefix(request, url, sql) {
  const prefix = (url.searchParams.get('p') || '').trim().toLowerCase();
  if (!VALID_PREFIX_RE.test(prefix)) {
    return jsonResponse(
      { error: 'Параметр p должен содержать 4 или 5 hex-символов префикса SHA-256.' },
      400,
    );
  }

  const badgeRows = await sql`
    SELECT id, name, description, icon, sort_order
    FROM badges
    ORDER BY sort_order ASC, id ASC
  `;
  const ownerRows = await sql`
    SELECT
      driggy_uid_sha256(ub.uid) AS uid_sha256,
      ub.badge_id
    FROM user_badges ub
    JOIN badges b ON b.id = ub.badge_id
    WHERE driggy_uid_sha256(ub.uid) LIKE (${prefix} || '%')
    ORDER BY b.sort_order ASC, ub.badge_id ASC
  `;

  const badges = normalizeBadges(badgeRows);
  const owners = await groupOwnersBySha256(ownerRows);
  const etag = `"${(await sha256Hex(JSON.stringify({ prefix, badges, owners }))).slice(0, 24)}"`;

  const ifNoneMatch = request.headers.get('If-None-Match');
  if (ifNoneMatch && ifNoneMatch.replace(/^W\//, '').trim() === etag) {
    return new Response(null, {
      status: 304,
      headers: {
        ETag: etag,
        'Cache-Control': 'public, max-age=180',
      },
    });
  }

  return jsonResponse(
    {
      prefix,
      hash_scheme: 'sha256-uid-v1',
      badges,
      owners,
    },
    200,
    {
      ETag: etag,
      'Cache-Control': 'public, max-age=180',
    },
  );
}

function authorizeAdmin(request, env) {
  const expected = env && typeof env.ADMIN_SECRET === 'string' ? env.ADMIN_SECRET.trim() : '';
  if (expected.length < 16) {
    return jsonResponse({ error: 'ADMIN_SECRET не настроен на сервере.' }, 503);
  }
  const header = request.headers.get('Authorization') || '';
  const match = header.match(/^Bearer\s+(.+)$/i);
  const presented = match ? match[1].trim() : '';
  if (!presented || !constantTimeEqual(presented, expected)) {
    return jsonResponse({ error: 'Unauthorized' }, 401);
  }
  return null;
}

async function handleAdminGrant(request, env, sql) {
  const authErr = authorizeAdmin(request, env);
  if (authErr) return authErr;

  let payload;
  try {
    payload = await request.json();
  } catch {
    return jsonResponse({ error: 'Некорректный JSON' }, 400);
  }

  const uid = String(payload?.uid ?? '').trim();
  const badgeId = String(payload?.badge_id ?? '').trim();
  if (!VALID_UID_RE.test(uid)) {
    return jsonResponse({ error: 'Некорректный числовой TikTok UID (ожидается 4..32 цифры).' }, 400);
  }
  if (!VALID_BADGE_ID_RE.test(badgeId)) {
    return jsonResponse({ error: 'Некорректный badge_id (slug).' }, 400);
  }

  const found = await sql`SELECT id FROM badges WHERE id = ${badgeId} LIMIT 1`;
  if (!found || found.length === 0) {
    return jsonResponse({ error: `Значок '${badgeId}' не найден в каталоге.` }, 404);
  }

  await sql`
    INSERT INTO user_badges (uid, badge_id)
    VALUES (${uid}, ${badgeId})
    ON CONFLICT (uid, badge_id) DO NOTHING
  `;
  return jsonResponse({ ok: true, action: 'granted', badge_id: badgeId }, 200);
}

async function handleAdminRevoke(request, env, sql) {
  const authErr = authorizeAdmin(request, env);
  if (authErr) return authErr;

  let payload;
  try {
    payload = await request.json();
  } catch {
    return jsonResponse({ error: 'Некорректный JSON' }, 400);
  }

  const uid = String(payload?.uid ?? '').trim();
  const badgeId = String(payload?.badge_id ?? '').trim();
  if (!VALID_UID_RE.test(uid) || !VALID_BADGE_ID_RE.test(badgeId)) {
    return jsonResponse({ error: 'Укажите корректные числовой uid и badge_id.' }, 400);
  }

  await sql`
    DELETE FROM user_badges
    WHERE uid = ${uid} AND badge_id = ${badgeId}
  `;
  return jsonResponse({ ok: true, action: 'revoked', badge_id: badgeId }, 200);
}

async function handleClaimEarlyUser(request, env, sql) {
  let payload;
  try {
    payload = await request.json();
  } catch {
    return jsonResponse({ error: 'Некорректный JSON' }, 400);
  }

  const uid = String(payload?.uid ?? '').trim();
  if (!VALID_UID_RE.test(uid)) {
    return jsonResponse({ error: 'Некорректный числовой TikTok UID (ожидается 4..32 цифры).' }, 400);
  }

  const nowMs = typeof env?.__NOW_MS === 'number' ? env.__NOW_MS : Date.now();
  if (nowMs >= EARLY_USER_PROMO_DEADLINE_MS) {
    return jsonResponse(
      {
        ok: true,
        active: false,
        granted: false,
        badge_id: 'early_user',
        deadline_iso: '2027-01-01T00:00:00+03:00',
        message: 'Раздача значка «Ранний пользователь» завершилась 1 января.',
      },
      200,
    );
  }

  await sql`
    INSERT INTO badges (id, name, description, icon, sort_order)
    VALUES ('early_user', 'Ранний пользователь', 'Один из первых участников сообщества Driggy (выдаётся всем до 1 января).', 'early_user', 4)
    ON CONFLICT (id) DO NOTHING
  `;
  await sql`
    INSERT INTO user_badges (uid, badge_id)
    VALUES (${uid}, 'early_user')
    ON CONFLICT (uid, badge_id) DO NOTHING
  `;
  return jsonResponse(
    {
      ok: true,
      active: true,
      granted: true,
      badge_id: 'early_user',
      deadline_iso: '2027-01-01T00:00:00+03:00',
    },
    200,
  );
}

async function createNeonSql(env) {
  const dbUrl = env && typeof env.DATABASE_URL === 'string' ? env.DATABASE_URL.trim() : '';
  if (!dbUrl) {
    throw new Error('DATABASE_URL environment secret is not configured');
  }
  const { neon } = await import('@neondatabase/serverless');
  return neon(dbUrl);
}

export async function handleRequest(request, env, customSql = null) {
  const url = new URL(request.url);

  if (request.method === 'GET' && url.pathname === '/health') {
    return jsonResponse({ ok: true, mode: 'read-only-public' }, 200, {
      'Cache-Control': 'no-store',
    });
  }

  const sql = customSql || (await createNeonSql(env));

  if (request.method === 'GET' && url.pathname === '/v1/badges/snapshot') {
    return await handlePublicSnapshot(request, sql);
  }

  if (request.method === 'GET' && url.pathname === '/v1/badges/prefix') {
    return await handlePublicPrefix(request, url, sql);
  }

  if (request.method === 'POST' && url.pathname === '/v1/badges/early-user') {
    return await handleClaimEarlyUser(request, env, sql);
  }

  if (request.method === 'POST' && url.pathname === '/v1/admin/badges/grant') {
    return await handleAdminGrant(request, env, sql);
  }

  if (
    (request.method === 'POST' && url.pathname === '/v1/admin/badges/revoke') ||
    (request.method === 'DELETE' && url.pathname === '/v1/admin/badges')
  ) {
    return await handleAdminRevoke(request, env, sql);
  }

  return jsonResponse({ error: 'Not Found' }, 404);
}

export default {
  async fetch(request, env) {
    try {
      return await handleRequest(request, env);
    } catch {
      // Без дампа внутренних ошибок, UID и IP в ответах клиентам
      return jsonResponse({ error: 'Service temporarily unavailable' }, 503);
    }
  },
};
