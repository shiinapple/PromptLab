CREATE TABLE problem_presentation_audit (
    presentation_version INTEGER PRIMARY KEY AUTOINCREMENT,
    problem_id TEXT NOT NULL,
    version INTEGER NOT NULL,
    locale TEXT NOT NULL CHECK (locale IN ('zh-CN', 'en')),
    fields_json TEXT NOT NULL,
    updated_at INTEGER NOT NULL,
    operator TEXT NOT NULL,
    source TEXT NOT NULL CHECK (source IN ('api', 'cli')),
    FOREIGN KEY (problem_id, version) REFERENCES problem_versions
);

CREATE TABLE problem_presentation (
    problem_id TEXT NOT NULL,
    version INTEGER NOT NULL,
    locale TEXT NOT NULL CHECK (locale IN ('zh-CN', 'en')),
    title TEXT,
    description TEXT,
    i18n_json TEXT,
    default_slots_json TEXT,
    presentation_version INTEGER NOT NULL REFERENCES problem_presentation_audit,
    updated_at INTEGER NOT NULL,
    operator TEXT NOT NULL,
    PRIMARY KEY (problem_id, version, locale),
    FOREIGN KEY (problem_id, version) REFERENCES problem_versions
);
