package meowmusic

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"path/filepath"
	"strings"
	"testing"
	"time"
)

func TestMediaLifecycle(t *testing.T) {
	c := openTest(t, filepath.Join(t.TempDir(), "catalog.db"))
	var host testHost
	admin, visible := false, true
	Mount(&host, "/music", API{Catalog: c, Authenticate: func(h http.Handler) http.Handler {
		return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			if r.Header.Get("Authorization") == "" {
				w.WriteHeader(401)
				return
			}
			h.ServeHTTP(w, r)
		})
	}, Admin: func(context.Context) bool { return admin }, Lookup: func(ctx context.Context, id string) (File, error) {
		if !visible || id == "pending" {
			return File{}, nil
		}
		return File{Serve: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			http.ServeContent(w, r, "file.wav", time.Time{}, strings.NewReader(id))
		})}, nil
	}})
	call := func(method, path, body string, status int) string {
		t.Helper()
		r := httptest.NewRequest(method, "/music"+prefix+path, strings.NewReader(body))
		if status != 401 {
			r.Header.Set("Authorization", "test")
		}
		if status == 206 {
			r.Header.Set("Range", "bytes=1-2")
		}
		w := httptest.NewRecorder()
		host.ServeHTTP(w, r)
		if w.Code != status {
			t.Fatalf("%s: %d %s", path, w.Code, w.Body.String())
		}
		return w.Body.String()
	}
	call("GET", "/search?q=x", "", 401)
	call("GET", "/search?q=x&limit=0", "", 400)
	call("POST", "/entries", "{}", 403)
	admin = true
	var created struct{ ID string }
	body := call("POST", "/entries", `{"kind":"track","names":[{"name":"Song"}]}`, 201)
	if err := json.Unmarshal([]byte(body), &created); err != nil {
		t.Fatal(err)
	}
	path := "/tracks/" + created.ID
	call("PATCH", "/entries/"+created.ID, `{"names":[{"name":"Manual","preferred":true},{"name":"A song","category":"international"}]}`, 204)
	if found := call("GET", "/search?q=song", "", 200); strings.Count(found, created.ID) != 1 || !strings.Contains(found, "Manual") {
		t.Fatal(found)
	}
	call("GET", "/albums/"+created.ID, "", 404)
	call("GET", path+"/stream", "", 404)
	call("PUT", path+"/files", `{"mediaId":"pending"}`, 404)
	for _, media := range []string{"abc", "abc", "xyz"} {
		call("PUT", path+"/files", `{"mediaId":"`+media+`"}`, 204)
	}
	if body = call("GET", "/search?q=song", "", 200); !strings.Contains(body, `"playable":true`) || !strings.Contains(body, created.ID) {
		t.Fatal(body)
	}
	if body = call("GET", path+"/stream", "", 206); body != "bc" {
		t.Fatal(body)
	}
	call("PUT", path+"/files", `{"mediaId":"xyz","replace":"abc"}`, 204)
	if body = call("GET", path+"/stream", "", 200); body != "xyz" {
		t.Fatal(body)
	}
	visible = false
	call("GET", path+"/stream", "", 404)
	if body = call("GET", path, "", 200); !strings.Contains(body, `"playable":false`) {
		t.Fatal(body)
	}
}
