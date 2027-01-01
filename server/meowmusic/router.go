// Package meowmusic mounts the application's HTTP modules on Navidrome's server.
package meowmusic

import (
	"net/http"
	"path"
)

// Host is the part of Navidrome's server needed by the integration.
type Host interface {
	MountRouter(description, urlPath string, handler http.Handler)
}

const prefix = "/meowmusic/v1"

// Mount runs once before the shared listener starts. Navidrome includes the
// configured base path in its mount point and forwards the full request path.
func Mount(host Host, basePath string) {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /health", func(w http.ResponseWriter, _ *http.Request) {
		w.WriteHeader(http.StatusNoContent)
	})
	host.MountRouter("MeowMusic", prefix, http.StripPrefix(path.Join(basePath, prefix), mux))
}
