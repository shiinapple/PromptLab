ALTER TABLE runs ADD COLUMN judged_by TEXT NOT NULL DEFAULT 'server' CHECK (judged_by IN ('server', 'client'));
ALTER TABLE runs ADD COLUMN rules_hash TEXT;
