package main

import (
	"encoding/json"
	"errors"
	"fmt"
	"net/http"
	"strings"
	"sync"
	"time"
)

// Releases answers "is there a newer app?" from the GitHub releases of the
// repo. Every pushed v* tag becomes a release with the APK and IPK attached
// (.github/workflows/release.yml), so the newest release is the newest app.
// The answer is cached: unauthenticated GitHub API calls are limited to 60 an hour.
type Releases struct {
	API    string // e.g. https://api.github.com/repos/J0SH1X/SerienStreamApp
	Client *http.Client
	MaxAge time.Duration

	lock    sync.Mutex
	latest  *ghRelease
	fetched time.Time
}

type ghRelease struct {
	TagName     string    `json:"tag_name"`
	Body        string    `json:"body"`
	HTMLURL     string    `json:"html_url"`
	PublishedAt time.Time `json:"published_at"`
	Assets      []struct {
		Name string `json:"name"`
		URL  string `json:"browser_download_url"`
		Size int64  `json:"size"`
	} `json:"assets"`
}

// Update is what the apps get.
type Update struct {
	Version   string    `json:"version"` // "1.3.0", without the v
	URL       string    `json:"url"`     // the file to install
	Size      int64     `json:"size"`
	Notes     string    `json:"notes"`
	Page      string    `json:"page"`
	Published time.Time `json:"published"`
}

// the file type each platform installs
var platformAsset = map[string]string{"android": ".apk", "webos": ".ipk"}

var errNoAsset = errors.New("the newest release has no file for this platform")

func (r *Releases) release() (*ghRelease, error) {
	r.lock.Lock()
	defer r.lock.Unlock()
	if r.latest != nil && time.Since(r.fetched) < r.MaxAge {
		return r.latest, nil
	}
	rel, err := r.fetch()
	if err != nil {
		if r.latest != nil { // GitHub away or rate limited: the last answer is still good
			return r.latest, nil
		}
		return nil, err
	}
	r.latest, r.fetched = rel, time.Now()
	return rel, nil
}

func (r *Releases) fetch() (*ghRelease, error) {
	req, err := http.NewRequest("GET", r.API+"/releases/latest", nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Accept", "application/vnd.github+json")
	req.Header.Set("User-Agent", "serienstream-sync")
	resp, err := r.Client.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		return nil, fmt.Errorf("github: %s", resp.Status)
	}
	var rel ghRelease
	if err := json.NewDecoder(http.MaxBytesReader(nil, resp.Body, 1<<20)).Decode(&rel); err != nil {
		return nil, err
	}
	return &rel, nil
}

// Latest is the newest release's file for the platform.
func (r *Releases) Latest(platform string) (*Update, error) {
	ext, ok := platformAsset[platform]
	if !ok {
		return nil, fmt.Errorf("unknown platform %q", platform)
	}
	rel, err := r.release()
	if err != nil {
		return nil, err
	}
	for _, a := range rel.Assets {
		if strings.HasSuffix(strings.ToLower(a.Name), ext) {
			notes := rel.Body
			if len(notes) > 2000 {
				notes = notes[:2000] + "…"
			}
			return &Update{
				Version:   strings.TrimPrefix(rel.TagName, "v"),
				URL:       a.URL,
				Size:      a.Size,
				Notes:     notes,
				Page:      rel.HTMLURL,
				Published: rel.PublishedAt,
			}, nil
		}
	}
	return nil, errNoAsset
}
