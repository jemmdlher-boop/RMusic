package main

import (
	"bufio"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"

	engine "github.com/zarz/spotiflac_android/go_backend"
)

type command struct {
	ID      string          `json:"id"`
	Action  string          `json:"action"`
	Payload json.RawMessage `json:"payload"`
}

type response struct {
	ID     string `json:"id"`
	OK     bool   `json:"ok"`
	Result any    `json:"result,omitempty"`
	Error  string `json:"error,omitempty"`
}

var outputMu sync.Mutex

func emit(value response) {
	encoded, err := json.Marshal(value)
	if err != nil { return }
	outputMu.Lock()
	defer outputMu.Unlock()
	fmt.Printf("RMUSIC_RESPONSE:%s\n", encoded)
}

func stringArg(data map[string]json.RawMessage, name string) string {
	var value string
	_ = json.Unmarshal(data[name], &value)
	return value
}

func intArg(data map[string]json.RawMessage, name string) int {
	var value int
	_ = json.Unmarshal(data[name], &value)
	return value
}

func boolArg(data map[string]json.RawMessage, name string) bool {
	var value bool
	_ = json.Unmarshal(data[name], &value)
	return value
}

func rawArg(data map[string]json.RawMessage, name string) string {
	if len(data[name]) == 0 { return "{}" }
	return string(data[name])
}

func execute(cmd command) (any, error) {
	var args map[string]json.RawMessage
	if err := json.Unmarshal(cmd.Payload, &args); err != nil { args = map[string]json.RawMessage{} }
	var value string
	var err error
	switch cmd.Action {
	case "providers": value, err = engine.GetInstalledExtensions()
	case "install": value, err = engine.LoadExtensionFromPath(stringArg(args, "path"))
	case "remove": err = engine.RemoveExtensionByID(stringArg(args, "id"))
	case "enable": err = engine.SetExtensionEnabledByID(stringArg(args, "id"), boolArg(args, "enabled"))
	case "search": value, err = engine.CustomSearchWithExtensionJSONWithRequestID(stringArg(args, "provider"), stringArg(args, "query"), rawArg(args, "options"), cmd.ID)
	case "home": value, err = engine.GetExtensionHomeFeedJSONWithRequestID(stringArg(args, "provider"), cmd.ID)
	case "metadata": value, err = engine.GetProviderMetadataJSON(stringArg(args, "provider"), stringArg(args, "kind"), stringArg(args, "item"))
	case "stream": value, err = engine.ResolveExtensionStreamJSON(stringArg(args, "provider"), rawArg(args, "request"), cmd.ID)
	case "download": value, err = engine.DownloadWithExtensionsJSON(rawArg(args, "request"))
	case "progress": value = engine.GetAllDownloadProgress()
	case "cancel-download": engine.CancelDownload(stringArg(args, "id"))
	case "lyrics": value, err = engine.GetLyricsLRCWithSource(stringArg(args, "spotifyID"), stringArg(args, "title"), stringArg(args, "artist"), stringArg(args, "path"), int64(intArg(args, "durationMs")))
	case "settings": value, err = engine.GetExtensionSettingsJSON(stringArg(args, "id"))
	case "set-settings": err = engine.SetExtensionSettingsJSON(stringArg(args, "id"), rawArg(args, "settings"))
	case "auth-requests": value, err = engine.GetAllPendingAuthRequestsJSON()
	case "invoke-action": value, err = engine.InvokeExtensionActionJSON(stringArg(args, "id"), stringArg(args, "name"))
	case "ffmpeg-result": engine.SetFFmpegCommandResultByID(stringArg(args, "id"), boolArg(args, "success"), "", stringArg(args, "error"))
	case "ffmpeg-pending": value, err = engine.WaitForPendingFFmpegCommandsJSON(1000)
	case "cancel-request": engine.CancelExtensionRequestJSON(stringArg(args, "id"))
	default: err = errors.New("Acción desconocida")
	}
	if err != nil { return nil, err }
	if value == "" { return true, nil }
	var parsed any
	if json.Unmarshal([]byte(value), &parsed) == nil { return parsed, nil }
	return value, nil
}

func main() {
	root := os.Getenv("RMUSIC_DATA_DIR")
	key := os.Getenv("RMUSIC_MASTER_KEY")
	bundled := os.Getenv("RMUSIC_BUNDLED_EXTENSIONS")
	if root == "" || key == "" { fmt.Fprintln(os.Stderr, "missing RMusic data directory or key"); os.Exit(1) }
	if err := os.MkdirAll(root, 0700); err != nil { fmt.Fprintln(os.Stderr, err); os.Exit(1) }
	if err := engine.SetExtensionStorageMasterKey(key); err != nil { fmt.Fprintln(os.Stderr, err); os.Exit(1) }
	engine.SetAppVersion("4.9.6")
	extensions := filepath.Join(root, "extensions")
	data := filepath.Join(root, "extension-data")
	if err := engine.InitExtensionSystem(extensions, data); err != nil { fmt.Fprintln(os.Stderr, err); os.Exit(1) }
	firstRunMarker := filepath.Join(root, ".extensions-initialized")
	_, markerErr := os.Stat(firstRunMarker)
	firstRun := errors.Is(markerErr, os.ErrNotExist)
	if bundled != "" {
		entries, _ := os.ReadDir(bundled)
		for _, entry := range entries {
			if !strings.HasSuffix(strings.ToLower(entry.Name()), ".sflx") { continue }
			_, _ = engine.LoadExtensionFromPath(filepath.Join(bundled, entry.Name()))
		}
	}
	_, _ = engine.LoadExtensionsFromDir(extensions)
	if firstRun {
		_ = engine.SetExtensionEnabledByID("ytmusic-spotiflac", true)
		_ = engine.SetExtensionEnabledByID("spotify-web", true)
		_ = os.WriteFile(firstRunMarker, []byte("1"), 0600)
	}
	emit(response{ID:"ready", OK:true, Result:true})
	scanner := bufio.NewScanner(os.Stdin)
	scanner.Buffer(make([]byte, 64*1024), 32*1024*1024)
	var pending sync.WaitGroup
	for scanner.Scan() {
		var cmd command
		if json.Unmarshal(scanner.Bytes(), &cmd) != nil || cmd.ID == "" { continue }
		pending.Add(1)
		go func(c command) {
			defer pending.Done()
			result, err := execute(c)
			if err != nil { emit(response{ID:c.ID, OK:false, Error:err.Error()}); return }
			emit(response{ID:c.ID, OK:true, Result:result})
		}(cmd)
	}
	pending.Wait()
}
