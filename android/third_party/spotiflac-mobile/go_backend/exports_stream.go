package gobackend

import (
	"encoding/json"
	"fmt"
	"github.com/dop251/goja"
	"net/url"
	"strings"
	"time"
)

// ResolveExtensionStreamJSON resolves a direct stream without transferring an
// audio file. Filesystem/FFmpeg APIs are unavailable in this isolated runtime.
// Providers requiring file conversion or decryption remain download-only.
func ResolveExtensionStreamJSON(providerID, requestJSON, requestID string) (string, error) {
	var req DownloadRequest
	if err := json.Unmarshal([]byte(requestJSON), &req); err != nil {
		return "", err
	}
	var playback struct {
		SkipCandidates int `json:"stream_skip_candidates"`
	}
	if err := json.Unmarshal([]byte(requestJSON), &playback); err != nil {
		return "", err
	}
	if playback.SkipCandidates < 0 || playback.SkipCandidates > 2 {
		return "", fmt.Errorf("stream retry limit")
	}
	ext, err := getExtensionManager().GetExtension(providerID)
	if err != nil {
		return "", err
	}
	if !ext.Enabled || !ext.Manifest.IsDownloadProvider() {
		return "", fmt.Errorf("provider unavailable")
	}
	verification, err := preflightExtensionDownloadSession(providerID)
	if err != nil {
		return "", err
	}
	if verification {
		return "", fmt.Errorf("verification_required")
	}
	ctx := initExtensionRequestCancel(requestID)
	defer clearExtensionRequestCancel(requestID)
	trackID := req.ProviderTrackID
	var prepared map[string]any
	if req.Source != providerID {
		availability, err := newExtensionProviderWrapper(ext).CheckAvailabilityForItemID(req.ISRC, req.TrackName, req.ArtistName, req.SpotifyID, req.DeezerID, req.TidalID, req.QobuzID, req.DurationMS, "", extensionAvailabilityTrackContext(req))
		if err != nil {
			return "", err
		}
		if availability == nil || !availability.Available {
			return "", fmt.Errorf("track unavailable")
		}
		trackID = availability.TrackID
		prepared = availability.PreparedContext
	}
	if strings.TrimSpace(trackID) == "" {
		return "", fmt.Errorf("missing track id")
	}
	vm, runtime, err := acquireIsolatedExtensionRuntime(ext)
	if err != nil {
		return "", err
	}
	// Always discard: this runtime's file bindings have been replaced.
	cleanupSafe := true
	var unsafeDone <-chan struct{}
	defer func() { releaseIsolatedExtensionRuntime(ext, vm, runtime, false, cleanupSafe, unsafeDone) }()
	if err = vm.Set("__rmusicSkip", playback.SkipCandidates); err != nil {
		return "", err
	}
	_, err = vm.RunString(`
 var __rmusicStream = null;
 file = {
   exists: function() { return false; },
   download: function(url, path, options) {
     if (__rmusicSkip > 0) {
       __rmusicSkip--;
       return {success:false, error:"Audio source rejected playback (HTTP 403); try next source"};
     }
     if (__rmusicStream) throw new Error("Multiple streams require preparation");
     __rmusicStream = {url: String(url), headers: options && options.headers || {}, chunk_size: options && options.chunked ? (options.chunkSize || 1048576) : 0};
     return {success:true, path:path};
   }
 };
 ffmpeg = {};
 gobackend = {};`)
	if err != nil {
		return "", err
	}
	result, err := runGojaCallWithTimeoutContextAndRecover(ctx, vm, func() (goja.Value, error) {
		return invokeExtensionMethod(vm, "download", trackID, "best", "stream.m4a", func(goja.FunctionCall) goja.Value { return goja.Undefined() }, map[string]any{"preparedContext": prepared})
	}, 60*time.Second)
	cleanupSafe = !IsRuntimeUnsafeError(err)
	unsafeDone = runtimeCompletion(err)
	if err != nil {
		return "", err
	}
	if result == nil || goja.IsNull(result) || goja.IsUndefined(result) {
		return "", fmt.Errorf("No stream result")
	}
	parsed := parseExtensionDownloadResultValue(vm, result)
	if !parsed.Success {
		return "", fmt.Errorf("stream unavailable: %s", parsed.ErrorMessage)
	}
	if parsed.Decryption != nil || parsed.DecryptionKey != "" {
		return "", fmt.Errorf("This provider requires downloading and preparing the audio")
	}
	captured := vm.Get("__rmusicStream")
	if captured == nil || goja.IsNull(captured) || goja.IsUndefined(captured) {
		return "", fmt.Errorf("No direct stream")
	}
	var stream struct {
		URL       string            `json:"url"`
		Headers   map[string]string `json:"headers"`
		ChunkSize int64             `json:"chunk_size"`
	}
	encoded, err := json.Marshal(captured.Export())
	if err != nil {
		return "", err
	}
	if err = json.Unmarshal(encoded, &stream); err != nil {
		return "", err
	}
	address, err := url.Parse(stream.URL)
	if err != nil || address.Scheme != "https" || address.Hostname() == "" {
		return "", fmt.Errorf("unsupported stream URL")
	}
	if !IsPrivateNetworkAllowed() && isPrivateIP(address.Hostname()) {
		return "", fmt.Errorf("private network disabled")
	}
	return marshalJSONString(stream)
}
