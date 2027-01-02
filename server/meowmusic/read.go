package meowmusic

import (
	"context"
	"encoding/json"
	"net/http"
	"strings"
	"unicode/utf8"
)

type Item struct {
	DurationMs int64  `json:"durationMs,omitempty"`
	Artist     string `json:"artist,omitempty"`
	Album      string `json:"album,omitempty"`
	CoverURL   string `json:"coverUrl,omitempty"`
	ID         string `json:"id"`
	Kind       string `json:"kind"`
	Title      string `json:"title"`
	Playable   bool   `json:"playable"`
	Role       string `json:"role,omitempty"`
	Disc       int    `json:"disc,omitempty"`
	Position   int    `json:"position,omitempty"`
	media      []string
}
type Page struct {
	Item
	Date       string `json:"date,omitempty"`
	Type       string `json:"type,omitempty"`
	Censorship string `json:"censorship,omitempty"`
	Names      []Name `json:"names"`
	Related    []Item `json:"related"`
}

const columns = `d.id,d.kind,d.title,d.duration_ms,
 COALESCE((SELECT group_concat(a.title, ', ' ORDER BY c.rowid)
           FROM credit c JOIN display a ON a.id=c.artist WHERE c.work=d.id),''),
 COALESCE((SELECT a.title FROM release_track rt JOIN display a ON a.id=rt.album
           WHERE rt.track=d.id ORDER BY rt.album LIMIT 1),''),
 CASE WHEN d.kind='album' THEN
   (SELECT json_group_array(DISTINCT m.media_file_id ORDER BY rt.disc,rt.position,m.media_file_id)
    FROM release_track rt JOIN media_asset m ON m.recording_id=rt.track WHERE rt.album=d.id)
 ELSE (SELECT json_group_array(media_file_id ORDER BY media_file_id) FROM media_asset WHERE recording_id=d.id) END`

func (c *Catalog) items(ctx context.Context, q string, args ...any) ([]Item, error) {
	rows, err := c.db.QueryContext(ctx, q, args...)
	if err != nil {
		return nil, err
	}
	defer rows.Close()
	result := []Item{}
	for rows.Next() {
		var i Item
		var files string
		if err = rows.Scan(&i.ID, &i.Kind, &i.Title, &i.DurationMs, &i.Artist, &i.Album, &files, &i.Role, &i.Disc, &i.Position); err != nil {
			return nil, err
		}
		if err = json.Unmarshal([]byte(files), &i.media); err != nil {
			return nil, err
		}
		result = append(result, i)
	}
	return result, rows.Err()
}

func (c *Catalog) search(ctx context.Context, q string, limit, offset int) ([]Item, error) {
	// Trigrams cannot represent shorter queries. Keep single CJK characters searchable.
	source := "name_variant WHERE confirmed AND instr(normalized,?)>0"
	term := q
	if c.fts && utf8.RuneCountInString(q) >= 3 {
		source = "name_search WHERE name_search MATCH ?"
		term = `"` + strings.ReplaceAll(q, `"`, `""`) + `"`
	}
	return c.items(ctx, `SELECT `+columns+`,'',0,0 FROM display d
 JOIN (SELECT entity_id,min(instr(normalized,?)) AS rank FROM `+source+`
 GROUP BY entity_id) n ON n.entity_id=d.id
 ORDER BY n.rank,d.title,d.id LIMIT ? OFFSET ?`, q, term, limit, offset)
}

func (c *Catalog) page(ctx context.Context, kind, id string) (Page, error) {
	var p Page
	var files, names string
	err := c.db.QueryRowContext(ctx, `SELECT `+columns+`,release_date,release_type,censorship,
 (SELECT json_group_array(json_object('name',name,'language',language,'script',script,
 'source',source,'category',category,'preferred',json(CASE preferred WHEN 1 THEN 'true' ELSE 'false' END)))
 FROM name_variant WHERE entity_id=d.id AND confirmed)
 FROM display d WHERE id=? AND kind=?`, id, kind).Scan(&p.ID, &p.Kind, &p.Title, &p.DurationMs, &p.Artist, &p.Album, &files, &p.Date, &p.Type, &p.Censorship, &names)
	if err != nil {
		return p, err
	}
	if kind != "track" {
		p.Censorship = ""
	}
	if err = json.Unmarshal([]byte(files), &p.media); err != nil {
		return p, err
	}
	if err = json.Unmarshal([]byte(names), &p.Names); err != nil {
		return p, err
	}
	p.Related, err = c.items(ctx, `SELECT `+columns+`,r.role,r.disc,r.position
 FROM relation r JOIN display d ON d.id=r.dst WHERE r.src=?
 ORDER BY r.disc,r.position,d.title,d.id,r.role`, id)
	if kind == "album" {
		for i := range p.Related {
			if p.Related[i].Kind == "track" {
				p.Related[i].Album = p.Title
			}
		}
	}
	return p, err
}

// Bind only confirmed index entries. Replacing a file never changes the recording ID.
func (c *Catalog) bind(ctx context.Context, id, media, replace string, f File) error {
	tx, err := c.db.BeginTx(ctx, nil)
	if err != nil {
		return err
	}
	defer tx.Rollback()
	var exists int
	if err = tx.QueryRowContext(ctx, "SELECT 1 FROM entity WHERE id=? AND kind='track'", id).Scan(&exists); err != nil {
		return err
	}
	if replace != "" && replace != media {
		res, err := tx.ExecContext(ctx, "DELETE FROM media_asset WHERE recording_id=? AND media_file_id=?", id, replace)
		if err != nil {
			return err
		}
		count, err := res.RowsAffected()
		if err != nil {
			return err
		}
		if count == 0 {
			err = tx.QueryRowContext(ctx, "SELECT 1 FROM media_asset WHERE recording_id=? AND media_file_id=?", id, media).Scan(&exists)
			if err != nil {
				return err
			}
		}
	}
	res, err := tx.ExecContext(ctx, `INSERT INTO media_asset VALUES(?,?,?,?,?)
 ON CONFLICT(media_file_id) DO UPDATE SET format=excluded.format,size=excluded.size,bitrate=excluded.bitrate
 WHERE recording_id=excluded.recording_id`, media, id, f.Format, f.Size, f.Bitrate)
	if err != nil {
		return err
	}
	count, err := res.RowsAffected()
	if err != nil {
		return err
	}
	if count == 0 {
		return errConflict
	}
	return tx.Commit()
}

type File struct {
	DurationMs    int64
	Artist, Album string
	Cover         http.Handler
	Format        string
	Size          int64
	Bitrate       int
	Serve         http.Handler
}
