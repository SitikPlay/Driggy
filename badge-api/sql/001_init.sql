-- Driggy Badge API — Neon Postgres Schema & Initial Seed
-- Лицензия: GNU GPL-3.0-or-later (см. LICENSE и NOTICE.md)
-- Хранит только публичные ID значков, публичные числовые TikTok UID и дату выдачи.
-- Никаких имён пользователей, IP-адресов, идентификаторов устройств, истории просмотров и аналитики.

CREATE TABLE IF NOT EXISTS badges (
    id TEXT PRIMARY KEY CHECK (id ~ '^[a-z0-9_]{2,40}$'),
    name TEXT NOT NULL,
    description TEXT NOT NULL,
    icon TEXT NOT NULL CHECK (icon ~ '^[a-z0-9_]{2,40}$'),
    sort_order INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS user_badges (
    uid TEXT NOT NULL CHECK (uid ~ '^[0-9]{4,32}$'),
    badge_id TEXT NOT NULL REFERENCES badges(id) ON DELETE CASCADE,
    granted_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (uid, badge_id)
);

-- Детерминированный SHA-256 хеш числового ASCII UID для функционального индекса
CREATE OR REPLACE FUNCTION driggy_uid_sha256(u TEXT) RETURNS TEXT
LANGUAGE SQL IMMUTABLE STRICT PARALLEL SAFE AS $$
    SELECT encode(sha256(convert_to(u, 'UTF8')), 'hex');
$$;

-- Индекс по SHA-256 хешу UID (PostgreSQL 14+, без сторонних расширений)
-- Позволяет искать бакеты по 4-5 символьному hex-префиксу мгновенно и без раскрытия точного UID.
CREATE INDEX IF NOT EXISTS idx_user_badges_uid_sha256
    ON user_badges (driggy_uid_sha256(uid) text_pattern_ops);

CREATE INDEX IF NOT EXISTS idx_user_badges_badge_id
    ON user_badges (badge_id);

CREATE TABLE IF NOT EXISTS user_badge_prefs (
    uid TEXT PRIMARY KEY CHECK (uid ~ '^[0-9]{4,32}$'),
    badges_enabled BOOLEAN NOT NULL DEFAULT TRUE,
    primary_badge_id TEXT NOT NULL DEFAULT '' CHECK (primary_badge_id = '' OR primary_badge_id ~ '^[a-z0-9_]{2,40}$'),
    hidden_badge_ids JSONB NOT NULL DEFAULT '[]'::jsonb,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX IF NOT EXISTS idx_user_badge_prefs_uid_sha256
    ON user_badge_prefs (driggy_uid_sha256(uid) text_pattern_ops);

-- Каталог значков по умолчанию (названия файлов иконок строго совпадают с полем icon)
INSERT INTO badges (id, name, description, icon, sort_order) VALUES
    (
        'tester',
        'супер-мега-дупер-ультра-мупер купер-тестер',
        'Выдано за активное тестирование, поиск багов и отладку сборок Driggy.',
        'tester',
        1
    ),
    (
        'developer',
        'Разработчик',
        'Участник разработки исходного кода и патчей Driggy.',
        'developer',
        2
    ),
    (
        'supporter',
        'Поддержка',
        'За поддержку развития открытой модификации Driggy.',
        'supporter',
        3
    ),
    (
        'early_user',
        'Ранний пользователь',
        'Один из первых участников сообщества Driggy (выдаётся всем до 1 января).',
        'early_user',
        4
    )
ON CONFLICT (id) DO UPDATE SET
    name = EXCLUDED.name,
    description = EXCLUDED.description,
    icon = EXCLUDED.icon,
    sort_order = EXCLUDED.sort_order;
