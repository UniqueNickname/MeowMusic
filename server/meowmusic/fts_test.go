//go:build sqlite_fts5

package meowmusic

import (
	"path/filepath"
	"testing"
)

func TestTrigramIndex(t *testing.T) {
	file := filepath.Join(t.TempDir(), "catalog.db")
	c := openTest(t, file)
	ctx := t.Context()
	id := create(t, c, Entry{Kind: "track", Names: []Name{{Name: "東京物語"}}})
	for range 2 {
		if err := c.Enrich(ctx, id, []Name{{Name: `Ａ"BÉ`, Preferred: true}}, nil); err != nil {
			t.Fatal(err)
		}
	}
	if err := c.Close(); err != nil {
		t.Fatal(err)
	}
	c = openTest(t, file)
	if !c.fts {
		t.Fatal("FTS5 was not enabled")
	}
	var count int
	if err := c.db.QueryRowContext(ctx, "SELECT count(*) FROM name_search").Scan(&count); err != nil || count != 2 {
		t.Fatal(count, err)
	}
	for _, q := range []string{"東京物", "京", "a\"be\u0301"} {
		got, err := c.search(ctx, normalize(q), 10, 0)
		if err != nil || len(got) != 1 || got[0].ID != id || got[0].Title != `Ａ"BÉ` {
			t.Fatal(q, got, err)
		}
	}
}
