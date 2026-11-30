package main

import (
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

func fakeGitHub(t *testing.T, calls *int, status *int) *httptest.Server {
	t.Helper()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		*calls++
		if r.URL.Path != "/releases/latest" {
			http.NotFound(w, r)
			return
		}
		if *status != http.StatusOK {
			w.WriteHeader(*status)
			return
		}
		w.Write([]byte(`{"tag_name":"v1.3.0","body":"notes","html_url":"https://example/rel",
			"assets":[{"name":"serienstream_1.3.0_all.ipk","browser_download_url":"https://example/a.ipk","size":5},
			          {"name":"SerienStream-1.3.0.apk","browser_download_url":"https://example/a.apk","size":7}]}`))
	}))
	t.Cleanup(srv.Close)
	return srv
}

func getUpdate(t *testing.T, h http.Handler, platform string) (int, Update) {
	t.Helper()
	w := httptest.NewRecorder()
	h.ServeHTTP(w, httptest.NewRequest("GET", "/api/update/"+platform, nil))
	var u Update
	if w.Code == http.StatusOK {
		if err := json.Unmarshal(w.Body.Bytes(), &u); err != nil {
			t.Fatal(err)
		}
	}
	return w.Code, u
}

func TestUpdatePicksTheFileForThePlatform(t *testing.T) {
	calls, status := 0, http.StatusOK
	gh := fakeGitHub(t, &calls, &status)
	h := routes(&Store{dir: t.TempDir()}, &Releases{API: gh.URL, Client: gh.Client(), MaxAge: time.Hour})

	code, u := getUpdate(t, h, "android")
	if code != 200 || u.Version != "1.3.0" || u.URL != "https://example/a.apk" || u.Size != 7 {
		t.Fatalf("android: %d %+v", code, u)
	}
	if _, u = getUpdate(t, h, "webos"); u.URL != "https://example/a.ipk" {
		t.Fatalf("webos: %+v", u)
	}
	if code, _ = getUpdate(t, h, "ios"); code != http.StatusBadRequest {
		t.Fatalf("unknown platform: %d", code)
	}
	if calls != 1 {
		t.Fatalf("GitHub asked %d times, want 1 (cached)", calls)
	}
}

func TestUpdateKeepsLastAnswerWhenGitHubFails(t *testing.T) {
	calls, status := 0, http.StatusOK
	gh := fakeGitHub(t, &calls, &status)
	rel := &Releases{API: gh.URL, Client: gh.Client(), MaxAge: 0}
	h := routes(&Store{dir: t.TempDir()}, rel)
	getUpdate(t, h, "android")
	status = http.StatusForbidden // rate limited
	if code, u := getUpdate(t, h, "android"); code != 200 || u.Version != "1.3.0" {
		t.Fatalf("after failure: %d %+v", code, u)
	}
}

func TestUpdateWithoutAnyAnswer(t *testing.T) {
	calls, status := 0, http.StatusNotFound // no release yet
	gh := fakeGitHub(t, &calls, &status)
	h := routes(&Store{dir: t.TempDir()}, &Releases{API: gh.URL, Client: gh.Client(), MaxAge: time.Hour})
	if code, _ := getUpdate(t, h, "android"); code != http.StatusBadGateway {
		t.Fatalf("got %d", code)
	}
	if code, _ := getUpdate(t, routes(&Store{dir: t.TempDir()}, nil), "android"); code != http.StatusNotFound {
		t.Fatalf("off: got %d", code)
	}
}
