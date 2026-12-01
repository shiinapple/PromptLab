-- Admin problem editing (plan P7). One working draft per problem; publishing turns it into
-- the next immutable version and keeps the exact file bytes so they can be exported to Git.
CREATE TABLE problem_drafts (
    problem_id TEXT NOT NULL PRIMARY KEY CHECK (length(problem_id) = 3),
    version INTEGER NOT NULL CHECK (version >= 1),
    files_json TEXT NOT NULL,
    revision INTEGER NOT NULL CHECK (revision >= 1),
    updated_at INTEGER NOT NULL
);

CREATE TABLE problem_version_files (
    problem_id TEXT NOT NULL,
    version INTEGER NOT NULL,
    files_json TEXT NOT NULL,
    PRIMARY KEY (problem_id, version),
    FOREIGN KEY (problem_id, version) REFERENCES problem_versions
);

CREATE TRIGGER problem_version_files_immutable
BEFORE UPDATE ON problem_version_files
BEGIN
    SELECT RAISE(ABORT, 'published problem files are immutable');
END;
