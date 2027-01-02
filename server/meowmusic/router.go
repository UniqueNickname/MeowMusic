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
	Lookup       func(context.Context, []string) (map[string]File, error)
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
			a.populate(r.Context(), &p.Item, p.Related)
			respond(w, 200, p)
		})
	}
	protect("GET /tracks/{id}/stream", a.media("track", false))
	protect("GET /tracks/{id}/cover", a.media("track", true))
	protect("GET /albums/{id}/cover", a.media("album", true))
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

// populate resolves all recordings on a page in the same user-scoped lookup.
// An unavailable index should not hide canonical metadata.
func (a API) populate(ctx context.Context, root *Item, items []Item) {
	seen := map[string]bool{}
	var ids []string
	collect := func(i *Item) {
		for _, id := range i.media {
			if !seen[id] {
				seen[id] = true
				ids = append(ids, id)
			}
		}
	}
	if root != nil {
		collect(root)
	}
	for i := range items {
		collect(&items[i])
	}
	if len(ids) == 0 {
		return
	}
	files, err := a.Lookup(ctx, ids)
	if err != nil {
		if ctx.Err() == nil {
			slog.Warn("catalog media lookup failed", "error", err)
		}
		return
	}
	if root != nil {
		root.apply(files)
	}
	for i := range items {
		items[i].apply(files)
	}
}

func (i *Item) apply(files map[string]File) (audio, cover http.Handler) {
	for _, id := range i.media {
		f := files[id]
		if cover == nil && f.Cover != nil {
			cover = f.Cover
			i.CoverURL = prefix + "/" + i.Kind + "s/" + i.ID + "/cover"
		}
		if i.Kind == "track" && audio == nil && f.Serve != nil {
			audio = f.Serve
			i.Playable = true
			if i.DurationMs == 0 {
				i.DurationMs = f.DurationMs
			}
			if i.Artist == "" {
				i.Artist = f.Artist
			}
			if i.Album == "" {
				i.Album = f.Album
			}
		}
	}
	return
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
	a.populate(r.Context(), nil, items)
	respond(w, 200, items)
}

func (a API) media(kind string, cover bool) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		rows, err := a.Catalog.items(r.Context(), "SELECT "+columns+",'',0,0 FROM display d WHERE id=? AND kind=?", r.PathValue("id"), kind)
		if err != nil {
			failure(w, err)
			return
		}
		if len(rows) == 0 || len(rows[0].media) == 0 {
			http.NotFound(w, r)
			return
		}
		files, err := a.Lookup(r.Context(), rows[0].media)
		if err != nil {
			failure(w, err)
			return
		}
		h, image := rows[0].apply(files)
		if cover {
			h = image
		}
		if h == nil {
			http.NotFound(w, r)
			return
		}
		w.Header().Set("X-Content-Type-Options", "nosniff")
		h.ServeHTTP(w, r)
	}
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
	files, err := a.Lookup(r.Context(), []string{b.MediaID})
	f := files[b.MediaID]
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
