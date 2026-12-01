-- Problem content moves from the packaged JAR into the database (plan P1).
-- Legacy rows keep their primary keys and hashes; the startup import fills the new columns.
ALTER TABLE problem_versions ADD COLUMN problem_json TEXT;
ALTER TABLE problem_versions ADD COLUMN schema_json TEXT;

CREATE TABLE problem_version_texts (
    problem_id TEXT NOT NULL,
    version INTEGER NOT NULL,
    locale TEXT NOT NULL CHECK (locale IN ('zh-CN', 'en')),
    text_json TEXT NOT NULL,
    PRIMARY KEY (problem_id, version, locale),
    FOREIGN KEY (problem_id, version) REFERENCES problem_versions
);

ALTER TABLE problem_cases ADD COLUMN sort_order INTEGER;
ALTER TABLE problem_cases ADD COLUMN definition_json TEXT;
ALTER TABLE problem_cases ADD COLUMN fixtures_json TEXT;

CREATE TABLE problems (
    problem_id TEXT NOT NULL PRIMARY KEY,
    published_version INTEGER NOT NULL,
    category TEXT NOT NULL,
    difficulty TEXT NOT NULL,
    capability TEXT NOT NULL,
    updated_at INTEGER NOT NULL,
    FOREIGN KEY (problem_id, published_version) REFERENCES problem_versions
);

-- Published content is immutable: once filled, a version or case cannot change.
CREATE TRIGGER problem_versions_immutable
BEFORE UPDATE ON problem_versions
WHEN OLD.problem_json IS NOT NULL
BEGIN
    SELECT RAISE(ABORT, 'published problem version is immutable');
END;

CREATE TRIGGER problem_versions_no_delete
BEFORE DELETE ON problem_versions
BEGIN
    SELECT RAISE(ABORT, 'published problem version cannot be deleted');
END;

CREATE TRIGGER problem_cases_immutable
BEFORE UPDATE ON problem_cases
WHEN OLD.definition_json IS NOT NULL
BEGIN
    SELECT RAISE(ABORT, 'published problem case is immutable');
END;

CREATE TRIGGER problem_version_texts_immutable
BEFORE UPDATE ON problem_version_texts
BEGIN
    SELECT RAISE(ABORT, 'published problem text is immutable');
END;
