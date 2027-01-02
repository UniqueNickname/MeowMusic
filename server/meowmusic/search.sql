CREATE VIRTUAL TABLE name_search USING fts5(entity_id UNINDEXED, normalized, tokenize='trigram case_sensitive 1');
INSERT INTO name_search(entity_id,normalized)
 SELECT entity_id,normalized FROM name_variant WHERE confirmed;
CREATE TRIGGER index_name AFTER INSERT ON name_variant WHEN new.confirmed BEGIN
 INSERT INTO name_search(entity_id,normalized) VALUES(new.entity_id,new.normalized);
END;
CREATE TRIGGER remove_name AFTER DELETE ON name_variant BEGIN
 DELETE FROM name_search WHERE entity_id=old.entity_id;
 INSERT INTO name_search SELECT entity_id,normalized FROM name_variant WHERE entity_id=old.entity_id AND confirmed;
END;
CREATE TRIGGER update_name AFTER UPDATE ON name_variant BEGIN
 DELETE FROM name_search WHERE entity_id IN (old.entity_id,new.entity_id);
 INSERT INTO name_search SELECT entity_id,normalized FROM name_variant WHERE entity_id IN (old.entity_id,new.entity_id) AND confirmed;
END;
