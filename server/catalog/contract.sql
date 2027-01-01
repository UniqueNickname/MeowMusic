-- Executable design contract for a separate catalog database, not a Navidrome migration.
PRAGMA foreign_keys = ON;

CREATE TABLE recording (
    id TEXT PRIMARY KEY NOT NULL,
    title TEXT NOT NULL
);

CREATE TABLE media_asset (
    id TEXT PRIMARY KEY NOT NULL,
    recording_id TEXT NOT NULL REFERENCES recording(id) ON DELETE RESTRICT,
    state TEXT NOT NULL CHECK (state IN ('pending', 'indexed', 'missing')),
    library_id INTEGER,
    media_file_id TEXT UNIQUE,
    CHECK (state <> 'indexed' OR (library_id IS NOT NULL AND media_file_id IS NOT NULL))
);

CREATE INDEX asset_by_recording ON media_asset(recording_id, state);
