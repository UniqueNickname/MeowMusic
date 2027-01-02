// Package meowmusic mounts the application's HTTP modules on Navidrome's server.
package meowmusic

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"io"
	"log/slog"
	"net/http"
	"path"
	"strconv"
	"strings"
)

type Host interface {
	MountRouter(description, urlPath string, handler http.Handler)
}

const prefix = "/meowmusic/v1"

type API struct {
	Catalog      *Catalog
	Authenticate func(http.Handler) http.Handler
	Admin        func(context.Context) bool
	Lookup       func(context.Context, string) (File, error)
}

func Mount(host Host, basePath string, a API) {
	mux := http.NewServeMux()
	mux.HandleFunc("GET /health", func(w http.ResponseWriter, _ *http.Request) { w.WriteHeader(204) })
	protect := func(pattern string, h http.HandlerFunc) {
		mux.Handle(pattern, a.Authenticate(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			w.Header().Set("Cache-Control", "private, no-store")
			h(w, r)
		})))
	}
	protect("GET /search", a.search)
	for _, kind := range []string{"artist", "album", "track", "group"} {
		protect("GET /"+kind+"s/{id}", func(w http.ResponseWriter, r *http.Request) {
			p, err := a.Catalog.page(r.Context(), kind, r.PathValue("id"))
			if err != nil {
				failure(w, err)
				return
			}
			a.available(r.Context(), &p.Item)
			for i := range p.Related {
				a.available(r.Context(), &p.Related[i])
			}
			respond(w, 200, p)
		})
	}
	protect("GET /tracks/{id}/stream", a.stream)
	protect("POST /entries", a.create)
	protect("PATCH /entries/{id}", a.enrich)
	protect("PUT /tracks/{id}/files", a.bind)
	host.MountRouter("MeowMusic", prefix, http.StripPrefix(path.Join(basePath, prefix), mux))
}

func respond(w http.ResponseWriter, status int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(status)
	if err := json.NewEncoder(w).Encode(v); err != nil {
		slog.Warn("write catalog response", "error", err)
	}
}
func failure(w http.ResponseWriter, err error) {
	status := 500
	switch {
	case errors.Is(err, sql.ErrNoRows):
		status = 404
	case errors.Is(err, errInvalid):
		status = 400
	case errors.Is(err, errConflict):
		status = 409
	default:
		slog.Error("catalog request failed", "error", err)
	}
	http.Error(w, http.StatusText(status), status)
}
func (a API) available(ctx context.Context, i *Item) http.Handler {
	for _, id := range i.media {
		if ctx.Err() != nil {
			break
		}
		f, err := a.Lookup(ctx, id)
		if err != nil {
			continue
		}
		if f.Serve != nil {
			i.Playable = true
			return f.Serve
		}
	}
	return nil
}
func (a API) search(w http.ResponseWriter, r *http.Request) {
	params := r.URL.Query()
	q := normalize(params.Get("q"))
	limit, offset := 50, 0
	var err error
	if params.Has("limit") {
		limit, err = strconv.Atoi(params.Get("limit"))
	}
	if err == nil && params.Has("offset") {
		offset, err = strconv.Atoi(params.Get("offset"))
	}
	if err != nil || strings.ContainsRune(q, 0) || q == "" || len([]rune(q)) > 256 || limit < 1 || limit > 100 || offset < 0 {
		failure(w, errInvalid)
		return
	}
	items, err := a.Catalog.search(r.Context(), q, limit, offset)
	if err != nil {
		failure(w, err)
		return
	}
	for i := range items {
		a.available(r.Context(), &items[i])
	}
	respond(w, 200, items)
}
func (a API) stream(w http.ResponseWriter, r *http.Request) {
	p, err := a.Catalog.page(r.Context(), "track", r.PathValue("id"))
	if err != nil {
		failure(w, err)
		return
	}
	h := a.available(r.Context(), &p.Item)
	if h == nil {
		http.NotFound(w, r)
		return
	}
	w.Header().Set("X-Content-Type-Options", "nosniff")
	h.ServeHTTP(w, r)
}
func (a API) input(w http.ResponseWriter, r *http.Request, dst any) bool {
	if !a.Admin(r.Context()) {
		http.Error(w, "Forbidden", 403)
		return false
	}
	dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, 1<<20))
	dec.DisallowUnknownFields()
	if dec.Decode(dst) != nil || dec.Decode(new(any)) != io.EOF {
		failure(w, errInvalid)
		return false
	}
	return true
}
func (a API) create(w http.ResponseWriter, r *http.Request) {
	var e Entry
	if !a.input(w, r, &e) {
		return
	}
	id, err := a.Catalog.Create(r.Context(), e)
	if err != nil {
		failure(w, err)
		return
	}
	respond(w, 201, map[string]string{"id": id})
}
func (a API) bind(w http.ResponseWriter, r *http.Request) {
	var b struct {
		MediaID string `json:"mediaId"`
		Replace string `json:"replace,omitempty"`
	}
	if !a.input(w, r, &b) {
		return
	}
	if strings.TrimSpace(b.MediaID) == "" {
		failure(w, errInvalid)
		return
	}
	f, err := a.Lookup(r.Context(), b.MediaID)
	if err != nil {
		failure(w, err)
		return
	}
	if f.Serve == nil {
		http.NotFound(w, r)
		return
	}
	if err = a.Catalog.bind(r.Context(), r.PathValue("id"), b.MediaID, b.Replace, f); err != nil {
		failure(w, err)
		return
	}
	w.WriteHeader(204)
}

func (a API) enrich(w http.ResponseWriter, r *http.Request) {
	var data struct {
		Names      []Name      `json:"names"`
		References []Reference `json:"references"`
	}
	if !a.input(w, r, &data) {
		return
	}
	if err := a.Catalog.Enrich(r.Context(), r.PathValue("id"), data.Names, data.References); err != nil {
		failure(w, err)
		return
	}
	w.WriteHeader(204)
}
