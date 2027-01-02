package meowmusic

import (
	"context"
	"database/sql"
	"errors"
	"path/filepath"
	"testing"
)

func openTest(t *testing.T, path string) *Catalog {
	t.Helper()
	c, err := Open(t.Context(), path)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { c.Close() })
	return c
}
func create(t *testing.T, c *Catalog, e Entry) string {
	t.Helper()
	id, err := c.Create(t.Context(), e)
	if err != nil {
		t.Fatal(err)
	}
	return id
}
func TestCatalog(t *testing.T) {
	ctx := t.Context()
	file := filepath.Join(t.TempDir(), "catalog.db")
	c := openTest(t, file)
	ref := Reference{Source: "test", ID: "42"}
	artist := Entry{Kind: "artist", Names: []Name{{Name: "東京"}, {Name: "ＴＯＫＹＯ", Category: "international"}}, References: []Reference{ref}}
	id := create(t, c, artist)
	artist.Names = []Name{{Name: "rollback"}}
	if _, err := c.Create(ctx, artist); !errors.Is(err, errConflict) {
		t.Fatal(err)
	}
	track := create(t, c, Entry{Kind: "track", Names: []Name{{Name: "Песня"}}, References: []Reference{ref}, Credits: []Credit{{Artist: id, Role: "guest"}}})
	for _, title := range []string{"First", "Second"} {
		create(t, c, Entry{Kind: "album", Names: []Name{{Name: title}}, Tracks: []Slot{{Track: track, Disc: 1, Position: 1}}})
	}
	if err := c.Close(); err != nil {
		t.Fatal(err)
	}
	c = openTest(t, file)
	if got, err := c.Resolve(ctx, "artist", ref); err != nil || got != id {
		t.Fatal(got, err)
	}
	for _, q := range []string{"京", "Tokyo", "rollback", "ПЕС"} {
		items, err := c.search(ctx, normalize(q), 10, 0)
		if err != nil {
			t.Fatal(err)
		}
		if q == "rollback" {
			if len(items) != 0 {
				t.Fatal(items)
			}
			continue
		}
		if len(items) != 1 || q != "ПЕС" && (items[0].ID != id || items[0].Title != "ＴＯＫＹＯ") {
			t.Fatal(items)
		}
	}
	p, err := c.page(ctx, "track", track)
	if err != nil || len(p.Related) != 3 || p.Related[0].Role != "guest" || p.Censorship != "unknown" {
		t.Fatal(p, err)
	}
	cancelCtx, cancel := context.WithCancel(ctx)
	cancel()
	if _, err = c.Create(cancelCtx, artist); !errors.Is(err, context.Canceled) {
		t.Fatal(err)
	}
}

func TestEnrichReplayAndConflict(t *testing.T) {
	c := openTest(t, filepath.Join(t.TempDir(), "catalog.db"))
	ctx := t.Context()
	first := Name{Name: "First", Preferred: true}
	second := Name{Name: "Second", Preferred: true}
	id := create(t, c, Entry{Kind: "artist", Names: []Name{first, {Name: "Second"}}})
	ref := Reference{Source: "local", Scope: "one", ID: "123"}
	for range 2 {
		if err := c.Enrich(ctx, id, []Name{second, second}, []Reference{ref, ref}); err != nil {
			t.Fatal(err)
		}
	}
	if err := c.Enrich(ctx, id, []Name{{Name: "Second"}}, nil); err != nil {
		t.Fatal(err)
	}
	other := Reference{Source: "local", Scope: "two", ID: "123"}
	owner := create(t, c, Entry{Kind: "artist", Names: []Name{first}, References: []Reference{other}})
	if err := c.Enrich(ctx, id, []Name{first, {Name: "Transient"}}, []Reference{other}); !errors.Is(err, errConflict) {
		t.Fatal(err)
	}
	if got, err := c.Resolve(ctx, "artist", other); err != nil || got != owner {
		t.Fatal(got, err)
	}
	if err := c.Enrich(ctx, id, []Name{first, second}, nil); !errors.Is(err, errInvalid) {
		t.Fatal(err)
	}
	p, err := c.page(ctx, "artist", id)
	if err != nil || p.Title != "Second" || len(p.Names) != 2 {
		t.Fatal(p, err)
	}
}

func TestUpgradeCatalogV1(t *testing.T) {
	path := filepath.Join(t.TempDir(), "catalog.db")
	db, err := sql.Open("sqlite3", path)
	if err != nil {
		t.Fatal(err)
	}
	defer db.Close()
	ctx := t.Context()
	if _, err = db.ExecContext(ctx, initial+`
 INSERT INTO entity VALUES('old','track','','','unknown');
 INSERT INTO name_variant VALUES('old','Existing','existing','','','manual','original',1,1);
 PRAGMA user_version=1;`); err != nil {
		t.Fatal(err)
	}
	if err = db.Close(); err != nil {
		t.Fatal(err)
	}
	c := openTest(t, path)
	got, err := c.search(ctx, "existing", 10, 0)
	if err != nil || len(got) != 1 || got[0].ID != "old" || got[0].DurationMs != 0 || got[0].Title != "Existing" {
		t.Fatal(got, err)
	}
	id := create(t, c, Entry{Kind: "track", DurationMs: 23456, Names: []Name{{Name: "New"}}})
	page, err := c.page(ctx, "track", id)
	if err != nil || page.DurationMs != 23456 {
		t.Fatal(page, err)
	}
}
