package meowmusic

import (
	"net/http"
	"net/http/httptest"
	"testing"
)

type testHost struct {
	path string
	http.Handler
}

func (h *testHost) MountRouter(_ string, path string, handler http.Handler) {
	h.path, h.Handler = path, handler
}

func TestMount(t *testing.T) {
	for _, base := range []string{"", "/music"} {
		var host testHost
		Mount(&host, base, API{Authenticate: func(h http.Handler) http.Handler { return h }})
		if host.path != "/meowmusic/v1" {
			t.Fatalf("unexpected mount point %q", host.path)
		}
		for _, tc := range []struct {
			method, endpoint string
			want             int
		}{
			{"GET", "/meowmusic/v1/health", http.StatusNoContent},
			{"POST", "/meowmusic/v1/health", http.StatusMethodNotAllowed},
			{"GET", "/meowmusic/v1/unknown", http.StatusNotFound},
			{"GET", "/rest/ping.view", http.StatusNotFound},
		} {
			r := httptest.NewRequest(tc.method, base+tc.endpoint, nil)
			w := httptest.NewRecorder()
			host.ServeHTTP(w, r)
			if w.Code != tc.want {
				t.Errorf("%s %s: got %d, want %d", tc.method, r.URL, w.Code, tc.want)
			}
		}
	}
}
