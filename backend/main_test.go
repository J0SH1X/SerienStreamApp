package main

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func post(t *testing.T, h http.Handler, profile, body string) (int, State) {
	t.Helper()
	w := httptest.NewRecorder()
	h.ServeHTTP(w, httptest.NewRequest("POST", "/api/sync/"+profile, strings.NewReader(body)))
	var state State
	if w.Code == http.StatusOK {
		if err := json.Unmarshal(w.Body.Bytes(), &state); err != nil {
			t.Fatal(err)
		}
	}
	return w.Code, state
}

func TestNewestChangeWinsAcrossDevices(t *testing.T) {
	h := routes(&Store{dir: t.TempDir()}, nil)

	post(t, h, "anna", `{"seen":{"flash|1|1":{"t":100,"on":true}}}`)
	// an older "not seen" from a second device must not undo it
	_, state := post(t, h, "anna", `{"seen":{"flash|1|1":{"t":50,"on":false}}}`)
	if !state["seen"]["flash|1|1"].On {
		t.Fatal("older change overwrote newer one")
	}
	// a newer removal must stick
	_, state = post(t, h, "anna", `{"seen":{"flash|1|1":{"t":200,"on":false}}}`)
	if state["seen"]["flash|1|1"].On {
		t.Fatal("newer removal was ignored")
	}
}

func TestProfilesAreSeparate(t *testing.T) {
	h := routes(&Store{dir: t.TempDir()}, nil)
	post(t, h, "anna", `{"favorite":{"flash":{"t":1,"on":true,"title":"The Flash"}}}`)
	_, state := post(t, h, "ben", `{}`)
	if len(state["favorite"]) != 0 {
		t.Fatal("ben sees anna's favorites")
	}
}

func TestRejectsBadInput(t *testing.T) {
	h := routes(&Store{dir: t.TempDir()}, nil)
	for _, c := range []struct{ profile, body string }{
		{"..%2Fetc", `{}`}, {"UPPER", `{}`}, {"ok", `not json`},
	} {
		if code, _ := post(t, h, c.profile, c.body); code != http.StatusBadRequest {
			t.Errorf("%q %q: got %d", c.profile, c.body, code)
		}
	}
}

func TestFutureClockIsCapped(t *testing.T) {
	now := time.UnixMilli(1_000_000_000)
	stored := State{}
	merge(stored, State{"seen": {"a|1|1": {T: now.Add(time.Hour).UnixMilli(), On: true}}}, now)
	if got := stored["seen"]["a|1|1"].T; got != now.UnixMilli() {
		t.Fatalf("timestamp not capped: %d", got)
	}
}

func TestOldRemovalsAreDropped(t *testing.T) {
	now := time.UnixMilli(100 * 24 * 3600 * 1000)
	old := now.Add(-tombstoneMaxAge - time.Hour).UnixMilli()
	fresh := now.Add(-time.Hour).UnixMilli()
	stored := State{}
	merge(stored, State{
		"progress": {"a|1|1": {T: old}, "a|1|2": {T: fresh}},
		"seen":     {"a|1|1": {T: old, On: true}},
	}, now)
	if _, ok := stored["progress"]["a|1|1"]; ok {
		t.Fatal("old removal kept")
	}
	if _, ok := stored["progress"]["a|1|2"]; !ok {
		t.Fatal("recent removal dropped")
	}
	if !stored["seen"]["a|1|1"].On {
		t.Fatal("old but present item dropped")
	}
}
