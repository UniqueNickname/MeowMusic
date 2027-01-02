-- Zero means unknown. A recording can have a duration before any file exists.
ALTER TABLE entity ADD COLUMN duration_ms INTEGER NOT NULL DEFAULT 0
 CHECK(duration_ms >= 0 AND (kind='track' OR duration_ms=0));
