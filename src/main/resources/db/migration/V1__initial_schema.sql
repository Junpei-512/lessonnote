PRAGMA foreign_keys = ON;

CREATE TABLE account (
    id INTEGER PRIMARY KEY,
    email TEXT NOT NULL COLLATE NOCASE UNIQUE,
    password_hash TEXT NOT NULL,
    role TEXT NOT NULL CHECK (role IN ('ADMIN', 'TEACHER', 'STUDENT', 'GUARDIAN')),
    active INTEGER NOT NULL DEFAULT 1,
    failed_count INTEGER NOT NULL DEFAULT 0,
    locked_until TEXT
);

CREATE TABLE teacher (
    id INTEGER PRIMARY KEY,
    account_id INTEGER NOT NULL UNIQUE REFERENCES account(id),
    name TEXT NOT NULL
);

CREATE TABLE student (
    id INTEGER PRIMARY KEY,
    account_id INTEGER UNIQUE REFERENCES account(id),
    name TEXT NOT NULL,
    name_kana TEXT NOT NULL DEFAULT '',
    note TEXT NOT NULL DEFAULT '',
    active INTEGER NOT NULL DEFAULT 1
);

CREATE TABLE guardian (
    id INTEGER PRIMARY KEY,
    account_id INTEGER NOT NULL UNIQUE REFERENCES account(id),
    name TEXT NOT NULL
);

CREATE TABLE guardian_student (
    id INTEGER PRIMARY KEY,
    guardian_id INTEGER NOT NULL REFERENCES guardian(id),
    student_id INTEGER NOT NULL REFERENCES student(id),
    UNIQUE (guardian_id, student_id)
);

CREATE TABLE instrument (
    id INTEGER PRIMARY KEY,
    name TEXT NOT NULL UNIQUE,
    active INTEGER NOT NULL DEFAULT 1
);

CREATE TABLE enrollment (
    id INTEGER PRIMARY KEY,
    student_id INTEGER NOT NULL REFERENCES student(id),
    instrument_id INTEGER NOT NULL REFERENCES instrument(id),
    teacher_id INTEGER NOT NULL REFERENCES teacher(id),
    level INTEGER NOT NULL DEFAULT 1 CHECK (level BETWEEN 1 AND 5),
    active INTEGER NOT NULL DEFAULT 1,
    UNIQUE (student_id, instrument_id)
);

CREATE TABLE piece (
    id INTEGER PRIMARY KEY,
    title TEXT NOT NULL,
    composer TEXT NOT NULL DEFAULT '',
    UNIQUE (title, composer)
);

CREATE TABLE skill_item (
    id INTEGER PRIMARY KEY,
    instrument_id INTEGER NOT NULL REFERENCES instrument(id),
    name TEXT NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    sort_order INTEGER NOT NULL DEFAULT 0,
    active INTEGER NOT NULL DEFAULT 1,
    UNIQUE (instrument_id, name)
);

CREATE TABLE lesson (
    id INTEGER PRIMARY KEY,
    enrollment_id INTEGER NOT NULL REFERENCES enrollment(id),
    teacher_id INTEGER NOT NULL REFERENCES teacher(id),
    schedule_id INTEGER REFERENCES lesson_schedule(id),
    lesson_at TEXT NOT NULL,
    lesson_type TEXT NOT NULL DEFAULT 'REGULAR',
    level INTEGER NOT NULL CHECK (level BETWEEN 1 AND 5),
    instruction TEXT NOT NULL CHECK (length(instruction) <= 2000),
    homework TEXT NOT NULL CHECK (length(homework) <= 2000),
    homework_result INTEGER CHECK (homework_result BETWEEN 1 AND 3),
    overall_rating INTEGER NOT NULL CHECK (overall_rating BETWEEN 1 AND 5),
    overall_comment TEXT NOT NULL DEFAULT '',
    change_note TEXT NOT NULL DEFAULT '',
    private_note TEXT NOT NULL DEFAULT '',
    status TEXT NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'PUBLISHED')),
    version INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX lesson_enrollment_date_idx ON lesson(enrollment_id, lesson_at DESC);
CREATE UNIQUE INDEX lesson_one_at_per_enrollment_idx ON lesson(enrollment_id, lesson_at);

CREATE TABLE lesson_piece (
    id INTEGER PRIMARY KEY,
    lesson_id INTEGER NOT NULL REFERENCES lesson(id) ON DELETE CASCADE,
    piece_id INTEGER NOT NULL REFERENCES piece(id),
    rating INTEGER NOT NULL CHECK (rating BETWEEN 1 AND 5),
    progress INTEGER NOT NULL CHECK (progress BETWEEN 0 AND 100),
    comment TEXT NOT NULL DEFAULT '',
    UNIQUE (lesson_id, piece_id)
);

CREATE TABLE lesson_skill (
    id INTEGER PRIMARY KEY,
    lesson_id INTEGER NOT NULL REFERENCES lesson(id) ON DELETE CASCADE,
    skill_item_id INTEGER NOT NULL REFERENCES skill_item(id),
    score INTEGER NOT NULL CHECK (score BETWEEN 1 AND 5),
    UNIQUE (lesson_id, skill_item_id)
);

CREATE TABLE lesson_schedule (
    id INTEGER PRIMARY KEY,
    enrollment_id INTEGER NOT NULL REFERENCES enrollment(id),
    teacher_id INTEGER NOT NULL REFERENCES teacher(id),
    start_at TEXT NOT NULL,
    duration_min INTEGER NOT NULL DEFAULT 45 CHECK (duration_min > 0),
    status TEXT NOT NULL DEFAULT 'SCHEDULED' CHECK (status IN ('SCHEDULED', 'ABSENT', 'CANCELLED', 'DONE')),
    confirmed_at TEXT,
    cancel_reason TEXT NOT NULL DEFAULT '',
    reported_by INTEGER REFERENCES account(id),
    reported_at TEXT,
    version INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX schedule_teacher_date_idx ON lesson_schedule(teacher_id, start_at);

CREATE TABLE change_request (
    id INTEGER PRIMARY KEY,
    schedule_id INTEGER NOT NULL REFERENCES lesson_schedule(id),
    requested_by INTEGER NOT NULL REFERENCES account(id),
    reason TEXT NOT NULL CHECK (length(reason) <= 500),
    old_start_at TEXT NOT NULL,
    new_start_at TEXT NOT NULL,
    status TEXT NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'WITHDRAWN')),
    reply_comment TEXT NOT NULL DEFAULT '',
    decided_by INTEGER REFERENCES account(id),
    decided_at TEXT
);
CREATE UNIQUE INDEX one_pending_change_per_schedule
    ON change_request(schedule_id) WHERE status = 'PENDING';

CREATE TABLE notification (
    id INTEGER PRIMARY KEY,
    account_id INTEGER NOT NULL REFERENCES account(id),
    type TEXT NOT NULL,
    message TEXT NOT NULL,
    link TEXT NOT NULL DEFAULT '/',
    read_at TEXT,
    created_at TEXT NOT NULL
);
CREATE INDEX notification_account_unread_idx ON notification(account_id, read_at, created_at DESC);

CREATE TABLE password_token (
    id INTEGER PRIMARY KEY,
    account_id INTEGER NOT NULL REFERENCES account(id),
    token_hash TEXT NOT NULL UNIQUE,
    expires_at TEXT NOT NULL,
    used_at TEXT
);

INSERT INTO instrument(name) VALUES ('ピアノ'), ('バイオリン'), ('フルート'), ('ギター'), ('ドラム'), ('声楽');

INSERT INTO skill_item(instrument_id, name, sort_order)
SELECT i.id, s.name, s.sort_order
FROM instrument i
JOIN (
    SELECT 'ピアノ' AS instrument, '読譜' AS name, 1 AS sort_order UNION ALL
    SELECT 'ピアノ', 'リズム', 2 UNION ALL SELECT 'ピアノ', '指づかい', 3 UNION ALL
    SELECT 'ピアノ', 'ペダル', 4 UNION ALL SELECT 'ピアノ', '強弱表現', 5 UNION ALL
    SELECT 'バイオリン', '音程', 1 UNION ALL SELECT 'バイオリン', 'ボウイング', 2 UNION ALL
    SELECT 'バイオリン', '音色', 3 UNION ALL SELECT 'バイオリン', 'リズム', 4 UNION ALL
    SELECT 'バイオリン', '姿勢', 5 UNION ALL
    SELECT 'フルート', '呼吸', 1 UNION ALL SELECT 'フルート', 'アンブシュア', 2 UNION ALL
    SELECT 'フルート', 'タンギング', 3 UNION ALL SELECT 'フルート', '音程', 4 UNION ALL
    SELECT 'フルート', '指づかい', 5 UNION ALL
    SELECT 'ギター', 'コードチェンジ', 1 UNION ALL SELECT 'ギター', 'ピッキング', 2 UNION ALL
    SELECT 'ギター', '運指', 3 UNION ALL SELECT 'ギター', 'リズム', 4 UNION ALL
    SELECT 'ギター', '音色', 5 UNION ALL
    SELECT 'ドラム', 'テンポ維持', 1 UNION ALL SELECT 'ドラム', 'スティック操作', 2 UNION ALL
    SELECT 'ドラム', '手足の独立', 3 UNION ALL SELECT 'ドラム', '強弱', 4 UNION ALL
    SELECT 'ドラム', '読譜', 5 UNION ALL
    SELECT '声楽', '呼吸', 1 UNION ALL SELECT '声楽', '発声', 2 UNION ALL
    SELECT '声楽', '音程', 3 UNION ALL SELECT '声楽', 'リズム', 4 UNION ALL
    SELECT '声楽', '表現', 5
) s ON s.instrument = i.name;
