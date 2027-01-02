package meowmusic

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"slices"
	"testing"
)

func TestPageAndSearchBatch(t *testing.T) {
	c := openTest(t, filepath.Join(t.TempDir(), "catalog.db"))
	artist := create(t, c, Entry{Kind: "artist", Names: []Name{{Name: "Singer"}}})
	credits := []Credit{{Artist: artist, Role: "main"}}
	track := func(title string, ms int64) string {
		return create(t, c, Entry{Kind: "track", Names: []Name{{Name: title}}, Credits: credits, DurationMs: ms})
	}
	a, b, offline := track("Song one", 0), track("Song two", 42000), track("Song three", 30000)
	album := create(t, c, Entry{Kind: "album", Names: []Name{{Name: "Collection"}}, Credits: credits,
		Tracks: []Slot{{a, 1, 1}, {b, 1, 2}, {a, 2, 1}, {offline, 2, 2}}})
	for id, media := range map[string]string{a: "f1", b: "f2"} {
		if err := c.bind(t.Context(), id, media, "", File{}); err != nil {
			t.Fatal(err)
		}
	}
	var calls [][]string
	visible := true
	var h testHost
	Mount(&h, "", API{Catalog: c, Authenticate: func(h http.Handler) http.Handler { return h },
		Lookup: func(ctx context.Context, ids []string) (map[string]File, error) {
			calls = append(calls, ids)
			files := map[string]File{}
			if visible {
				for _, id := range ids {
					files[id] = File{DurationMs: 12345, Artist: "File artist", Album: "File album", Serve: http.NotFoundHandler(),
						Cover: http.HandlerFunc(func(w http.ResponseWriter, _ *http.Request) { w.Write([]byte("image")) })}
				}
			}
			return files, nil
		}})
	get := func(path string, want int) []byte {
		t.Helper()
		calls = nil
		w := httptest.NewRecorder()
		h.ServeHTTP(w, httptest.NewRequest("GET", prefix+path, nil))
		if w.Code != want {
			t.Fatal(path, w.Code, w.Body.String())
		}
		if len(calls) != 1 {
			t.Fatalf("%s: lookups %v", path, calls)
		}
		slices.Sort(calls[0])
		if !slices.Equal(calls[0], []string{"f1", "f2"}) {
			t.Fatal(path, calls)
		}
		return w.Body.Bytes()
	}
	check := func(items []Item) {
		t.Helper()
		seen := map[string]bool{}
		for _, i := range items {
			if i.Kind != "track" {
				continue
			}
			seen[i.ID] = true
			if i.Album != "Collection" || i.Artist != "Singer" || i.Playable != (i.ID != offline) {
				t.Fatal(i)
			}
			if i.DurationMs != map[string]int64{a: 12345, b: 42000, offline: 30000}[i.ID] {
				t.Fatal(i)
			}
			if (i.CoverURL != "") != i.Playable {
				t.Fatal(i)
			}
		}
		if len(seen) != 3 {
			t.Fatal(items)
		}
	}
	var results []Item
	if err := json.Unmarshal(get("/search?q=song", 200), &results); err != nil {
		t.Fatal(err)
	}
	check(results)
	for _, path := range []string{"/artists/" + artist, "/albums/" + album} {
		var page Page
		if err := json.Unmarshal(get(path, 200), &page); err != nil {
			t.Fatal(err)
		}
		check(page.Related)
		if page.Kind == "album" && (page.Playable || page.CoverURL != prefix+path+"/cover" || page.Artist != "Singer") {
			t.Fatal(page)
		}
	}
	if got := string(get("/albums/"+album+"/cover", 200)); got != "image" {
		t.Fatal(got)
	}
	visible = false
	get("/albums/"+album+"/cover", 404)
}
