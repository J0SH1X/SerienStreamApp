// serienstream-sync keeps the watch state (seen, resume position, recently
// watched, favorites) of several devices in step.
//
// There is no login: a device just names a profile, and devices using the same
// profile share their state. Meant for a trusted LAN only.
package main

import (
	"encoding/json"
	"errors"
	"flag"
	"io/fs"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"slices"
	"strings"
	"sync"
	"time"
)

const (
	maxBodyBytes = 4 << 20 // 4 MiB is tens of thousands of episodes
	maxRecent    = 50
	maxClockSkew = 5 * time.Minute
	// Removals are kept this long so every device gets to see them, then dropped.
	// The app forgets them after the same time (Prefs.TOMBSTONE_MAX_AGE_MS).
	tombstoneMaxAge = 60 * 24 * time.Hour
)

// Item is one synced fact. What the fields mean depends on the category:
//
//	seen      key "slug|season|episode"  On = marked as seen
//	progress  key "slug|season|episode"  On = has a resume point, Pos/Dur in ms
//	recent    key "slug"                 Title
//	favorite  key "slug"                 On = is a favorite, Title
//
// T is when the device changed it (unix ms). The newest change wins; removals
// are stored as On=false so that they reach the other devices too.
type Item struct {
	T     int64  `json:"t"`
	On    bool   `json:"on"`
	Title string `json:"title,omitempty"`
	Pos   int64  `json:"pos,omitempty"`
	Dur   int64  `json:"dur,omitempty"`
}

// State is category -> key -> item.
type State map[string]map[string]Item

var categories = []string{"seen", "progress", "recent", "favorite"}

var profileName = regexp.MustCompile(`^[a-z0-9_-]{1,32}$`)

// merge copies every item of incoming into stored that is newer than what
// stored has. Timestamps from a device with a clock far ahead are capped, or
// they would win forever.
func merge(stored, incoming State, now time.Time) {
	latest := now.Add(maxClockSkew).UnixMilli()
	for _, category := range categories {
		if stored[category] == nil {
			stored[category] = map[string]Item{}
		}
		for key, item := range incoming[category] {
			if item.T > latest {
				item.T = now.UnixMilli()
			}
			old, exists := stored[category][key]
			if !exists || item.T > old.T {
				stored[category][key] = item
			}
		}
	}
	trimRecent(stored["recent"])
	pruneTombstones(stored, now)
}

// pruneTombstones drops removals older than tombstoneMaxAge, so a profile's
// file and every sync reply do not grow with each episode ever watched.
func pruneTombstones(stored State, now time.Time) {
	horizon := now.Add(-tombstoneMaxAge).UnixMilli()
	for _, items := range stored {
		for key, item := range items {
			if !item.On && item.T < horizon {
				delete(items, key)
			}
		}
	}
}

// trimRecent drops all but the newest maxRecent entries.
func trimRecent(recent map[string]Item) {
	if len(recent) <= maxRecent {
		return
	}
	keys := make([]string, 0, len(recent))
	for key := range recent {
		keys = append(keys, key)
	}
	slices.SortFunc(keys, func(a, b string) int { return int(recent[b].T - recent[a].T) })
	for _, key := range keys[maxRecent:] {
		delete(recent, key)
	}
}

// Store keeps one JSON file per profile.
type Store struct {
	dir  string
	lock sync.Mutex
}

func (s *Store) path(profile string) string {
	return filepath.Join(s.dir, profile+".json")
}

func (s *Store) load(profile string) (State, error) {
	state := State{}
	data, err := os.ReadFile(s.path(profile))
	if errors.Is(err, fs.ErrNotExist) {
		return state, nil
	}
	if err != nil {
		return nil, err
	}
	// A damaged file is reported instead of being silently overwritten.
	return state, json.Unmarshal(data, &state)
}

// save writes to a temporary file first, so a power cut cannot leave half a file.
func (s *Store) save(profile string, state State) error {
	data, err := json.MarshalIndent(state, "", "  ")
	if err != nil {
		return err
	}
	tmp, err := os.CreateTemp(s.dir, profile+".*.tmp")
	if err != nil {
		return err
	}
	defer os.Remove(tmp.Name()) // no-op after a successful rename
	_, err = tmp.Write(data)
	if err == nil {
		err = tmp.Sync()
	}
	if closeErr := tmp.Close(); err == nil {
		err = closeErr
	}
	if err != nil {
		return err
	}
	return os.Rename(tmp.Name(), s.path(profile))
}

// Sync merges a device's state into the profile and returns the result.
func (s *Store) Sync(profile string, incoming State) (State, error) {
	s.lock.Lock()
	defer s.lock.Unlock()
	state, err := s.load(profile)
	if err != nil {
		return nil, err
	}
	merge(state, incoming, time.Now())
	return state, s.save(profile, state)
}

// Profiles lists the profiles that have synced at least once.
func (s *Store) Profiles() ([]string, error) {
	files, err := filepath.Glob(filepath.Join(s.dir, "*.json"))
	names := []string{}
	for _, file := range files {
		names = append(names, strings.TrimSuffix(filepath.Base(file), ".json"))
	}
	return names, err
}

func routes(store *Store, releases *Releases) http.Handler {
	mux := http.NewServeMux()

	// The newest app version for "android" or "webos", from the GitHub releases.
	mux.HandleFunc("GET /api/update/{platform}", func(w http.ResponseWriter, r *http.Request) {
		if releases == nil {
			http.Error(w, "updates are off", http.StatusNotFound)
			return
		}
		platform := r.PathValue("platform")
		if _, ok := platformAsset[platform]; !ok {
			http.Error(w, "platform must be android or webos", http.StatusBadRequest)
			return
		}
		update, err := releases.Latest(platform)
		if errors.Is(err, errNoAsset) {
			http.Error(w, err.Error(), http.StatusNotFound)
			return
		}
		if err != nil {
			log.Printf("update check: %v", err)
			http.Error(w, "release list not available", http.StatusBadGateway)
			return
		}
		reply(w, update)
	})

	mux.HandleFunc("GET /health", func(w http.ResponseWriter, r *http.Request) {
		reply(w, map[string]bool{"ok": true})
	})

	mux.HandleFunc("GET /api/profiles", func(w http.ResponseWriter, r *http.Request) {
		names, err := store.Profiles()
		if err != nil {
			fail(w, err)
			return
		}
		reply(w, names)
	})

	mux.HandleFunc("POST /api/sync/{profile}", func(w http.ResponseWriter, r *http.Request) {
		profile := r.PathValue("profile")
		if !profileName.MatchString(profile) {
			http.Error(w, "profile must be 1-32 of a-z 0-9 _ -", http.StatusBadRequest)
			return
		}
		var incoming State
		body := http.MaxBytesReader(w, r.Body, maxBodyBytes)
		if err := json.NewDecoder(body).Decode(&incoming); err != nil {
			http.Error(w, "bad JSON: "+err.Error(), http.StatusBadRequest)
			return
		}
		state, err := store.Sync(profile, incoming)
		if err != nil {
			fail(w, err)
			return
		}
		reply(w, state)
	})

	return mux
}

func reply(w http.ResponseWriter, value any) {
	w.Header().Set("Content-Type", "application/json")
	if err := json.NewEncoder(w).Encode(value); err != nil {
		log.Printf("reply: %v", err)
	}
}

func fail(w http.ResponseWriter, err error) {
	log.Printf("error: %v", err)
	http.Error(w, "internal error", http.StatusInternalServerError)
}

func main() {
	addr := flag.String("addr", ":8080", "listen address")
	dir := flag.String("data", "data", "directory for the profile files")
	repo := flag.String("repo", "J0SH1X/SerienStreamApp", "GitHub repo whose releases are the app updates (empty: off)")
	flag.Parse()

	var releases *Releases
	if *repo != "" {
		releases = &Releases{
			API:    "https://api.github.com/repos/" + *repo,
			Client: &http.Client{Timeout: 10 * time.Second},
			MaxAge: 10 * time.Minute,
		}
	}

	if err := os.MkdirAll(*dir, 0o750); err != nil {
		log.Fatal(err)
	}
	server := &http.Server{
		Addr:         *addr,
		Handler:      routes(&Store{dir: *dir}, releases),
		ReadTimeout:  15 * time.Second,
		WriteTimeout: 15 * time.Second,
	}
	log.Printf("listening on %s, data in %s", *addr, *dir)
	log.Fatal(server.ListenAndServe())
}
