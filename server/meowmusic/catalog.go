package meowmusic

import (
	"context"
	"database/sql"
	_ "embed"
	"errors"
	"fmt"
	"net/url"
	"path/filepath"
	"strings"

	"github.com/google/uuid"
	"github.com/mattn/go-sqlite3"
	"golang.org/x/text/cases"
	"golang.org/x/text/unicode/norm"
)

//go:embed 001.sql
var initial string

//go:embed search.sql
var searchIndex string

//go:embed 002.sql
var durationMigration string

type Catalog struct {
	db  *sql.DB
	fts bool
}

func Open(ctx context.Context, filename string) (*Catalog, error) {
	filename, err := filepath.Abs(filename)
	if err != nil {
		return nil, err
	}
	u := url.URL{Scheme: "file", Path: filepath.ToSlash(filename), RawQuery: "_foreign_keys=on&_busy_timeout=5000&_journal_mode=WAL&_txlock=immediate"}
	if filepath.VolumeName(filename) != "" {
		u.Path = "/" + u.Path
	}
	db, err := sql.Open("sqlite3", u.String())
	if err != nil {
		return nil, err
	}
	db.SetMaxOpenConns(4)
	c := &Catalog{db: db}
	if err = c.migrate(ctx); err != nil {
		db.Close()
		return nil, fmt.Errorf("migrate catalog: %w", err)
	}
	return c, nil
}

func (c *Catalog) migrate(ctx context.Context) error {
	tx, err := c.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	var version int
	if err = tx.QueryRowContext(ctx, "PRAGMA user_version").Scan(&version); err != nil {
		return err
	}
	migrations := []string{initial, durationMigration}
	if version < 0 || version > len(migrations) {
		return fmt.Errorf("unsupported catalog version %d", version)
	}
	for i := version; i < len(migrations); i++ {
		if _, err = tx.ExecContext(ctx, migrations[i]); err != nil {
			return err
		}
		if _, err = tx.ExecContext(ctx, fmt.Sprintf("PRAGMA user_version=%d", i+1)); err != nil {
			return err
		}
	}
	// Native Navidrome builds include FTS5. Standalone Go tests can run
	// without the build tag and use the exact same substring semantics.
	var indexed bool
	if err = tx.QueryRowContext(ctx, "SELECT sqlite_compileoption_used('ENABLE_FTS5'), EXISTS(SELECT 1 FROM sqlite_schema WHERE name='name_search')").Scan(&c.fts, &indexed); err != nil {
		return err
	}
	if indexed && !c.fts {
		return errors.New("catalog requires sqlite_fts5 build tag")
	}
	if c.fts && !indexed {
		if _, err = tx.ExecContext(ctx, searchIndex); err != nil {
			return err
		}
	}
	return tx.Commit()
}
func (c *Catalog) Close() error { return c.db.Close() }
func normalize(s string) string {
	return norm.NFKC.String(cases.Fold().String(norm.NFKC.String(strings.TrimSpace(s))))
}

type Name struct {
	Name      string `json:"name"`
	Language  string `json:"language"`
	Script    string `json:"script"`
	Category  string `json:"category"`
	Source    string `json:"source"`
	Preferred bool   `json:"preferred"`
}
type Reference struct {
	Source string `json:"source"`
	Scope  string `json:"scope"`
	ID     string `json:"id"`
}
type Credit struct {
	Artist string `json:"artist"`
	Role   string `json:"role"`
}
type Slot struct {
	Track    string `json:"track"`
	Disc     int    `json:"disc"`
	Position int    `json:"position"`
}
type Entry struct {
	DurationMs int64       `json:"durationMs,omitempty"`
	Kind       string      `json:"kind"`
	Names      []Name      `json:"names"`
	References []Reference `json:"references"`
	Credits    []Credit    `json:"credits"`
	Tracks     []Slot      `json:"tracks"`
	Group      string      `json:"group"`
	Date       string      `json:"date"`
	Type       string      `json:"type"`
	Censorship string      `json:"censorship"`
}

var errInvalid = errors.New("invalid catalog entry")
var errConflict = errors.New("conflicting catalog data")

func constraint(err error) error {
	var e sqlite3.Error
	if errors.As(err, &e) && e.Code == sqlite3.ErrConstraint {
		return errConflict
	}
	return err
}
func (c *Catalog) Resolve(ctx context.Context, kind string, ref Reference) (string, error) {
	var id string
	err := c.db.QueryRowContext(ctx, "SELECT entity_id FROM external_reference WHERE source=? AND scope=? AND kind=? AND external_id=?", ref.Source, ref.Scope, kind, ref.ID).Scan(&id)
	return id, err
}

// Create publishes a confirmed entry atomically. Names never infer identity.
func (c *Catalog) Create(ctx context.Context, e Entry) (string, error) {
	switch e.Kind {
	case "artist", "group", "track", "album":
	default:
		return "", errInvalid
	}
	for _, credit := range e.Credits {
		if strings.TrimSpace(credit.Role) == "" {
			return "", errInvalid
		}
	}
	if e.DurationMs < 0 || (e.DurationMs != 0 && e.Kind != "track") {
		return "", errInvalid
	}
	if len(e.Names) == 0 || e.Kind != "album" && (len(e.Tracks) > 0 || e.Group != "" || e.Date != "" || e.Type != "") ||
		e.Kind != "album" && e.Kind != "track" && len(e.Credits) > 0 || e.Kind != "track" && e.Censorship != "" {
		return "", errInvalid
	}
	if e.Censorship == "" {
		e.Censorship = "unknown"
	}
	uid, err := uuid.NewV7()
	if err != nil {
		return "", err
	}
	id := uid.String()
	tx, err := c.db.BeginTx(ctx, nil)
	if err != nil {
		return "", err
	}
	defer tx.Rollback()
	exec := func(q string, args ...any) error { _, err := tx.ExecContext(ctx, q, args...); return constraint(err) }
	if err = exec("INSERT INTO entity(id,kind,release_date,release_type,censorship,duration_ms) VALUES(?,?,?,?,?,?)", id, e.Kind, e.Date, e.Type, e.Censorship, e.DurationMs); err != nil {
		return "", err
	}
	if err = addMetadata(ctx, tx, id, e.Kind, e.Names, e.References); err != nil {
		return "", err
	}
	for _, cr := range e.Credits {
		if err = exec("INSERT INTO credit VALUES(?,(SELECT id FROM entity WHERE id=? AND kind='artist'),?)", id, cr.Artist, cr.Role); err != nil {
			return "", err
		}
	}
	for _, s := range e.Tracks {
		if err = exec("INSERT INTO release_track VALUES(?,(SELECT id FROM entity WHERE id=? AND kind='track'),?,?)", id, s.Track, s.Disc, s.Position); err != nil {
			return "", err
		}
	}
	if e.Group != "" {
		if err = exec("INSERT INTO edition VALUES(?,(SELECT id FROM entity WHERE id=? AND kind='group'))", id, e.Group); err != nil {
			return "", err
		}
	}
	if err = tx.Commit(); err != nil {
		return "", err
	}
	return id, nil
}

// Enrich appends confirmed names and references without replacing earlier evidence.
func (c *Catalog) Enrich(ctx context.Context, id string, names []Name, refs []Reference) error {
	if len(names)+len(refs) == 0 {
		return errInvalid
	}
	tx, err := c.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	var kind string
	if err = tx.QueryRowContext(ctx, "SELECT kind FROM entity WHERE id=?", id).Scan(&kind); err != nil {
		return err
	}
	if err = addMetadata(ctx, tx, id, kind, names, refs); err != nil {
		return err
	}
	return tx.Commit()
}

func addMetadata(ctx context.Context, tx *sql.Tx, id, kind string, names []Name, refs []Reference) error {
	// A false or omitted flag must not erase a previous manual choice.
	var preferred *Name
	for _, value := range names {
		n := &value
		if normalize(n.Name) == "" || strings.ContainsRune(n.Name, 0) {
			return errInvalid
		}
		if n.Category == "" {
			n.Category = "original"
		}
		if n.Source == "" {
			n.Source = "manual"
		}
		if n.Preferred {
			if preferred != nil && *preferred != *n {
				return errInvalid
			}
			preferred = n
		}
		_, err := tx.ExecContext(ctx, `INSERT INTO name_variant VALUES(?,?,?,?,?,?,?,1,0)
 ON CONFLICT(entity_id,name,language,script,source,category) DO UPDATE SET confirmed=1 WHERE confirmed=0`,
			id, n.Name, normalize(n.Name), n.Language, n.Script, n.Source, n.Category)
		if err != nil {
			return constraint(err)
		}
	}
	if n := preferred; n != nil {
		// Clear the previous row first to respect the partial unique index.
		const match = "(name,language,script,source,category)=(?,?,?,?,?)"
		args := []any{id, n.Name, n.Language, n.Script, n.Source, n.Category}
		if _, err := tx.ExecContext(ctx, "UPDATE name_variant SET preferred=0 WHERE entity_id=? AND preferred AND NOT "+match, args...); err != nil {
			return err
		}
		if _, err := tx.ExecContext(ctx, "UPDATE name_variant SET preferred=1 WHERE entity_id=? AND NOT preferred AND "+match, args...); err != nil {
			return constraint(err)
		}
	}
	for _, ref := range refs {
		if strings.TrimSpace(ref.Source) == "" || strings.TrimSpace(ref.ID) == "" {
			return errInvalid
		}
		_, err := tx.ExecContext(ctx, `INSERT INTO external_reference VALUES(?,?,?,?,?)
 ON CONFLICT(source,scope,kind,external_id) DO NOTHING`, ref.Source, ref.Scope, kind, ref.ID, id)
		if err != nil {
			return constraint(err)
		}
		var owner string
		if err = tx.QueryRowContext(ctx, "SELECT entity_id FROM external_reference WHERE source=? AND scope=? AND kind=? AND external_id=?", ref.Source, ref.Scope, kind, ref.ID).Scan(&owner); err != nil {
			return err
		}
		if owner != id {
			return errConflict
		}
	}
	return nil
}
