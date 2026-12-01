-- Judge v2 (plan P3): weighted score for the case and similarity to reference answers.
ALTER TABLE runs ADD COLUMN score INTEGER CHECK (score IS NULL OR score BETWEEN 0 AND 100);
ALTER TABLE runs ADD COLUMN references_json TEXT;
