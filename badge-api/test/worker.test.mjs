import assert from 'node:assert/strict';
import test from 'node:test';
import {
  EARLY_USER_PROMO_DEADLINE_MS,
  constantTimeEqual,
  handleRequest,
  sha256Hex,
} from '../src/worker.mjs';

function createFakeSql(initialBadges, initialOwners) {
  const badges = [...initialBadges];
  const owners = initialOwners.map((o) => ({ ...o }));
  const badgePrefs = new Map();

  return async function fakeSql(strings, ...values) {
    const query = strings.join(' ').replace(/\s+/g, ' ').trim();
    if (query.startsWith('SELECT id, name, description, icon, sort_order FROM badges')) {
      return [...badges].sort((a, b) => a.sort_order - b.sort_order || a.id.localeCompare(b.id));
    }
    if (query.includes('FROM user_badge_prefs')) {
      if (query.includes('WHERE uid =')) {
        const uid = String(values[0] || '').trim();
        const row = badgePrefs.get(uid);
        return row ? [row] : [];
      }
      if (query.includes('WHERE driggy_uid_sha256(')) {
        const prefix = String(values[0] || '').toLowerCase();
        const rows = [];
        for (const [uid, row] of badgePrefs.entries()) {
          const digest = await sha256Hex(uid);
          if (digest.startsWith(prefix)) rows.push({ uid_sha256: digest, ...row });
        }
        return rows;
      }
      return Array.from(badgePrefs.entries()).map(([uid, row]) => ({ uid, ...row }));
    }
    if (query.startsWith('INSERT INTO user_badge_prefs')) {
      const row = {
        badges_enabled: values[1] !== false,
        primary_badge_id: String(values[2] || ''),
        hidden_badge_ids: JSON.parse(String(values[3] || '[]')),
        updated_at_ms: 1797400000000,
      };
      badgePrefs.set(String(values[0] || '').trim(), row);
      return [row];
    }
    if (query.includes('FROM user_badges ub') && (query.includes('WHERE driggy_uid_sha256(') || query.includes('WHERE encode('))) {
      const prefix = String(values[0] || '').toLowerCase();
      const matched = [];
      for (const row of owners) {
        const digest = await sha256Hex(row.uid);
        if (digest.startsWith(prefix)) {
          matched.push({ uid_sha256: digest, badge_id: row.badge_id });
        }
      }
      return matched;
    }
    if (query.includes('FROM user_badges ub')) {
      return owners.map((o) => ({ uid: o.uid, badge_id: o.badge_id }));
    }
    if (query.startsWith('SELECT id FROM badges WHERE id =')) {
      const id = values[0];
      return badges.filter((b) => b.id === id).map((b) => ({ id: b.id }));
    }
    if (query.startsWith('INSERT INTO badges')) {
      if (!badges.some((b) => b.id === 'early_user')) {
        badges.push({
          id: 'early_user',
          name: 'Ранний пользователь',
          description: 'Один из первых участников сообщества Driggy (выдаётся всем до 1 января).',
          icon: 'early_user',
          sort_order: 4,
        });
      }
      return [];
    }
    if (query.startsWith('INSERT INTO user_badges')) {
      const uid = values[0];
      const badgeId = values.length > 1 ? values[1] : 'early_user';
      if (!owners.some((o) => o.uid === uid && o.badge_id === badgeId)) {
        owners.push({ uid, badge_id: badgeId });
      }
      return [];
    }
    if (query.startsWith('DELETE FROM user_badges')) {
      const [uid, badgeId] = values;
      for (let i = owners.length - 1; i >= 0; i--) {
        if (owners[i].uid === uid && owners[i].badge_id === badgeId) {
          owners.splice(i, 1);
        }
      }
      return [];
    }
    throw new Error(`Unexpected SQL in test: ${query}`);
  };
}

const seedBadges = [
  {
    id: 'tester',
    name: 'супер-мега-дупер-ультра-мупер купер-тестер',
    description: 'Выдано за активное тестирование, поиск багов и отладку сборок Driggy.',
    icon: 'tester',
    sort_order: 1,
  },
  {
    id: 'developer',
    name: 'Разработчик',
    description: 'Участник разработки Driggy.',
    icon: 'developer',
    sort_order: 2,
  },
];

test('snapshot returns sha256 hashes without raw UIDs and honors If-None-Match 304', async () => {
  const sql = createFakeSql(seedBadges, [{ uid: '7703223534797898774', badge_id: 'tester' }]);
  const expectedHash = await sha256Hex('7703223534797898774');

  const res1 = await handleRequest(new Request('https://worker.example/v1/badges/snapshot'), {}, sql);
  assert.equal(res1.status, 200);
  const etag = res1.headers.get('ETag');
  assert.ok(etag);
  const json = await res1.json();
  assert.equal(json.badges.length, 2);
  assert.deepEqual(json.owners[expectedHash], ['tester']);
  assert.equal(JSON.stringify(json).includes('7703223534797898774'), false);

  const res2 = await handleRequest(
    new Request('https://worker.example/v1/badges/snapshot', {
      headers: { 'If-None-Match': etag },
    }),
    {},
    sql,
  );
  assert.equal(res2.status, 304);
});

test('prefix endpoint rejects short/invalid prefix and matches 4-hex bucket', async () => {
  const sql = createFakeSql(seedBadges, [{ uid: '7703223534797898774', badge_id: 'tester' }]);
  const fullHash = await sha256Hex('7703223534797898774');

  const badRes = await handleRequest(new Request('https://worker.example/v1/badges/prefix?p=ab'), {}, sql);
  assert.equal(badRes.status, 400);

  const goodRes = await handleRequest(
    new Request(`https://worker.example/v1/badges/prefix?p=${fullHash.slice(0, 4)}`),
    {},
    sql,
  );
  assert.equal(goodRes.status, 200);
  const body = await goodRes.json();
  assert.deepEqual(body.owners[fullHash], ['tester']);
});

test('admin grant/revoke require strong bearer secret and mutate catalog', async () => {
  const sql = createFakeSql(seedBadges, []);
  const env = { ADMIN_SECRET: 'super-secret-admin-token-value' };

  const unauth = await handleRequest(
    new Request('https://worker.example/v1/admin/badges/grant', {
      method: 'POST',
      body: JSON.stringify({ uid: '12345678', badge_id: 'tester' }),
    }),
    env,
    sql,
  );
  assert.equal(unauth.status, 401);

  const grantRes = await handleRequest(
    new Request('https://worker.example/v1/admin/badges/grant', {
      method: 'POST',
      headers: {
        Authorization: `Bearer ${env.ADMIN_SECRET}`,
        'Content-Type': 'application/json',
      },
      body: JSON.stringify({ uid: '12345678', badge_id: 'tester' }),
    }),
    env,
    sql,
  );
  assert.equal(grantRes.status, 200);

  const revokeRes = await handleRequest(
    new Request('https://worker.example/v1/admin/badges/revoke', {
      method: 'POST',
      headers: {
        Authorization: `Bearer ${env.ADMIN_SECRET}`,
        'Content-Type': 'application/json',
      },
      body: JSON.stringify({ uid: '12345678', badge_id: 'tester' }),
    }),
    env,
    sql,
  );
  assert.equal(revokeRes.status, 200);
  assert.equal(constantTimeEqual('abc', 'abc'), true);
  assert.equal(constantTimeEqual('abc', 'abd'), false);
});

test('early-user endpoint grants before Jan 1 and stops on Jan 1', async () => {
  const sql = createFakeSql(seedBadges, []);
  const before = await handleRequest(
    new Request('https://worker.example/v1/badges/early-user', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ uid: '1234567890' }),
    }),
    { __NOW_MS: EARLY_USER_PROMO_DEADLINE_MS - 10_000 },
    sql,
  );
  assert.equal(before.status, 200);
  const beforeJson = await before.json();
  assert.equal(beforeJson.granted, true);
  assert.equal(beforeJson.active, true);

  const after = await handleRequest(
    new Request('https://worker.example/v1/badges/early-user', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ uid: '2234567890' }),
    }),
    { __NOW_MS: EARLY_USER_PROMO_DEADLINE_MS },
    sql,
  );
  assert.equal(after.status, 200);
  const afterJson = await after.json();
  assert.equal(afterJson.granted, false);
  assert.equal(afterJson.active, false);
});

test('badge display prefs save per UID and surface hashed in snapshot and prefix', async () => {
  const sql = createFakeSql(seedBadges, [{ uid: '7703223534797898774', badge_id: 'tester' }]);
  const saveRes = await handleRequest(
    new Request('https://worker.example/v1/badges/prefs', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({
        uid: '7703223534797898774',
        badges_enabled: true,
        primary_badge_id: 'developer',
        hidden_badge_ids: ['tester', 'developer'],
      }),
    }),
    {},
    sql,
  );
  assert.equal(saveRes.status, 200);
  const saveJson = await saveRes.json();
  assert.equal(saveJson.prefs.primary_badge_id, 'developer');
  assert.deepEqual(saveJson.prefs.hidden_badge_ids, ['tester']);

  const expectedHash = await sha256Hex('7703223534797898774');
  const snapRes = await handleRequest(new Request('https://worker.example/v1/badges/snapshot'), {}, sql);
  const snapJson = await snapRes.json();
  assert.equal(snapJson.prefs[expectedHash].primary_badge_id, 'developer');
  assert.deepEqual(snapJson.prefs[expectedHash].hidden_badge_ids, ['tester']);

  const getRes = await handleRequest(
    new Request('https://worker.example/v1/badges/prefs?uid=7703223534797898774'),
    {},
    sql,
  );
  const getJson = await getRes.json();
  assert.equal(getJson.found, true);
  assert.equal(getJson.prefs.primary_badge_id, 'developer');
});
