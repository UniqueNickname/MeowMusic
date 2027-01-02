CREATE TABLE entity (
 id TEXT PRIMARY KEY NOT NULL,
 kind TEXT NOT NULL CHECK(kind IN ('artist','album','track','group')),
 release_date TEXT NOT NULL,
 release_type TEXT NOT NULL,
 censorship TEXT NOT NULL CHECK(censorship IN ('unknown','clean','explicit')),
 UNIQUE(id,kind)
);
CREATE TABLE name_variant (
 entity_id TEXT NOT NULL REFERENCES entity,
 name TEXT NOT NULL CHECK(length(trim(name))>0),
 normalized TEXT NOT NULL,
 language TEXT NOT NULL, script TEXT NOT NULL, source TEXT NOT NULL,
 category TEXT NOT NULL, confirmed INTEGER NOT NULL,
 preferred INTEGER NOT NULL,
 PRIMARY KEY(entity_id,name,language,script,source,category),
 CHECK(preferred=0 OR confirmed=1)
);
CREATE UNIQUE INDEX one_preference ON name_variant(entity_id) WHERE preferred;
CREATE INDEX search_name ON name_variant(normalized,entity_id) WHERE confirmed;
CREATE VIEW display AS
 SELECT e.*, (SELECT name FROM name_variant WHERE entity_id=e.id AND confirmed
 ORDER BY preferred DESC, CASE category WHEN 'international' THEN 0
 WHEN 'romanization' THEN 1 WHEN 'transliteration' THEN 2 WHEN 'original' THEN 3 ELSE 4 END,rowid LIMIT 1) AS title
 FROM entity e;

CREATE TABLE external_reference (
 source TEXT NOT NULL CHECK(length(source)>0), scope TEXT NOT NULL,
 kind TEXT NOT NULL, external_id TEXT NOT NULL CHECK(length(external_id)>0),
 entity_id TEXT NOT NULL,
 PRIMARY KEY(source,scope,kind,external_id),
 FOREIGN KEY(entity_id,kind) REFERENCES entity(id,kind)
);
CREATE TABLE credit (
 work TEXT NOT NULL REFERENCES entity, artist TEXT NOT NULL REFERENCES entity,
 role TEXT NOT NULL, PRIMARY KEY(work,artist,role)
);
CREATE INDEX artist_works ON credit(artist);
CREATE TABLE release_track (
 album TEXT NOT NULL REFERENCES entity, track TEXT NOT NULL REFERENCES entity,
 disc INTEGER NOT NULL CHECK(disc>0), position INTEGER NOT NULL CHECK(position>0),
 PRIMARY KEY(album,disc,position)
);
CREATE INDEX appearances ON release_track(track);
CREATE TABLE edition (
 album TEXT PRIMARY KEY REFERENCES entity, group_id TEXT NOT NULL REFERENCES entity
);
CREATE TABLE media_asset (
 media_file_id TEXT PRIMARY KEY NOT NULL CHECK(length(media_file_id)>0),
 recording_id TEXT NOT NULL REFERENCES entity,
 format TEXT NOT NULL, size INTEGER NOT NULL, bitrate INTEGER NOT NULL
);
CREATE INDEX asset_by_recording ON media_asset(recording_id);
CREATE VIEW relation AS
 SELECT work AS src,artist AS dst,role,0 AS disc,0 AS position FROM credit
 UNION ALL SELECT artist,work,role,0,0 FROM credit
 UNION ALL SELECT album,track,'',disc,position FROM release_track
 UNION ALL SELECT track,album,'',disc,position FROM release_track
 UNION ALL SELECT album,group_id,'',0,0 FROM edition
 UNION ALL SELECT group_id,album,'',0,0 FROM edition;
