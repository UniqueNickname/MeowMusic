"""Exercise the proposed catalog boundary without touching Navidrome tables."""
import sqlite3
import unittest
from pathlib import Path


class CatalogContract(unittest.TestCase):
    def test_recording_survives_reindex_and_asset_removal(self):
        db = sqlite3.connect(":memory:")
        self.addCleanup(db.close)
        db.executescript(Path(__file__).with_name("catalog").joinpath("contract.sql").read_text())
        db.execute("INSERT INTO recording VALUES ('r', 'Example')")
        query = """SELECT r.id, a.media_file_id FROM recording r
                   LEFT JOIN media_asset a ON a.recording_id = r.id AND a.state = 'indexed'
                   ORDER BY a.media_file_id"""
        self.assertEqual(db.execute(query).fetchall(), [("r", None)])
        db.execute("INSERT INTO media_asset VALUES ('a','r','pending',NULL,NULL)")
        with self.assertRaises(sqlite3.IntegrityError):
            db.execute("UPDATE media_asset SET state='indexed'")
        db.execute("UPDATE media_asset SET state='indexed',library_id=1,media_file_id='m1'")
        with self.assertRaises(sqlite3.IntegrityError):
            db.execute("INSERT INTO media_asset VALUES ('b','r','indexed',1,'m1')")
        db.execute("INSERT INTO media_asset VALUES ('b','r','indexed',1,'m2')")
        self.assertEqual(db.execute(query).fetchall(), [("r", "m1"), ("r", "m2")])
        db.execute("UPDATE media_asset SET state='missing' WHERE id='a'")
        db.execute("UPDATE media_asset SET media_file_id='m3' WHERE id='b'")
        self.assertEqual(db.execute(query).fetchall(), [("r", "m3")])
        db.execute("DELETE FROM media_asset")
        self.assertEqual(db.execute(query).fetchall(), [("r", None)])


if __name__ == "__main__":
    unittest.main()
