// Package crocmobile is the gomobile-boundary API for the croc Android app.
//
// It wraps github.com/schollz/croc/v11/src/croc behind a small JSON-in /
// JSON-events-out surface that gomobile can bind to Java/Kotlin:
// string/bool/int64/error returns only, no Go funcs, channels or structs
// crossing the boundary.
//
// Build for Android with the relay-only tag so the Tailscale/Tailcat data
// plane (and its gvisor/magicsock stack) is excluded:
//
//	gomobile bind -tags croc_no_tailcat -target android/arm64 -o croc.aar ./mobile
//
// LAN-direct transfers still work in this mode: the sender's local relay and
// peer discovery are independent of Tailcat (see Options.DisableLocal).
package crocmobile

import (
	"compress/flate"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/schollz/croc/v11/src/codephrase"
	"github.com/schollz/croc/v11/src/croc"
	"github.com/schollz/croc/v11/src/models"
	"github.com/schollz/croc/v11/src/pakekey"
	"github.com/schollz/croc/v11/src/publicrelay"
	"github.com/schollz/croc/v11/src/tcp"
	buildversion "github.com/schollz/croc/v11/src/version"
)

// Listener receives transfer events as JSON strings. It is called from Go
// goroutines, so implementations must be thread-safe and non-blocking.
type Listener interface {
	OnEvent(eventJSON string)
}

// Config is the JSON input for StartSend / StartReceive. All fields are
// optional except Files (or Text) for send and Code + OutDir for receive.
type Config struct {
	// Code is the croc passphrase. Omit on send to generate one (returned
	// via a "code" event). Required on receive.
	Code string `json:"code,omitempty"`
	// Files are absolute filesystem paths to send. Android content:// URIs
	// must be copied to real files by the Kotlin layer first.
	Files []string `json:"files,omitempty"`
	// Text, when set and Files is empty, sends this string as a text file.
	// WorkDir must be an app-writable directory used for the temp file.
	Text    string `json:"text,omitempty"`
	WorkDir string `json:"workDir,omitempty"`
	// OutDir is where received files are written (receive only).
	OutDir string `json:"outDir,omitempty"`

	// Relay defaults to models.DEFAULT_RELAY (+ the v6 default). A custom
	// relay disables the v6 default, mirroring the CLI.
	Relay         string   `json:"relay,omitempty"`
	RelayPassword string   `json:"relayPassword,omitempty"`
	RelayPorts    []string `json:"relayPorts,omitempty"`

	DisableLocal bool `json:"disableLocal,omitempty"`
	OnlyLocal    bool `json:"onlyLocal,omitempty"`
	Ask          bool `json:"ask,omitempty"`
	Confirm      bool `json:"confirm,omitempty"`
	Overwrite    bool `json:"overwrite,omitempty"`
	Rename       bool `json:"rename,omitempty"`
	NoCompress   bool `json:"noCompress,omitempty"`
	// Compression selects the send-side flate level: "off" (no compression),
	// "fast" (HuffmanOnly, croc's historical default), "balanced" (flate
	// BestSpeed) or "best" (flate BestCompression). Empty means "fast".
	// Receivers ignore it: flate streams decode at any level, and the
	// per-file IsCompressed flag already negotiates compressed vs raw.
	Compression string `json:"compression,omitempty"`
	ZipFolder   bool   `json:"zipFolder,omitempty"`
	Debug       bool   `json:"debug,omitempty"`
}

type fileEvent struct {
	Name   string `json:"name"`
	Size   int64  `json:"size"`
	Folder string `json:"folder,omitempty"`
}

// Event is the JSON object delivered to Listener.OnEvent.
type Event struct {
	Type         string      `json:"type"` // code|progress|prompt|sas|done|error
	Message      string      `json:"message,omitempty"`
	Code         string      `json:"code,omitempty"`
	ID           int64       `json:"id,omitempty"`
	Kind         string      `json:"kind,omitempty"` // prompt: accept|send|overwrite
	Name         string      `json:"name,omitempty"`
	Files        []fileEvent `json:"files,omitempty"`
	EmptyFolders int         `json:"emptyFolders,omitempty"`
	Words        []string    `json:"words,omitempty"`
	Phase        string      `json:"phase,omitempty"`
	CurrentFile  string      `json:"currentFile,omitempty"`
	CurrentIndex int         `json:"currentIndex,omitempty"`
	TotalFiles   int         `json:"totalFiles,omitempty"`
	TotalBytes   int64       `json:"totalBytes,omitempty"`
	DoneBytes    int64       `json:"doneBytes,omitempty"`
}

var errTransferActive = errors.New("a transfer is already in progress")

type session struct {
	cfg      Config
	listener Listener
	cancel   context.CancelFunc

	mu       sync.Mutex
	client   *croc.Client
	finished bool

	nextID  atomic.Int64
	pending map[int64]chan bool
}

var (
	currentMu sync.Mutex
	current   *session
)

// Version returns the croc version compiled into the mobile library.
func Version() string { return buildversion.Value }

// GenerateCode returns a random three-word croc code.
func GenerateCode() (string, error) { return codephrase.Generate() }

// IsActive reports whether a transfer is currently running.
func IsActive() bool {
	currentMu.Lock()
	defer currentMu.Unlock()
	return current != nil
}

// CancelTransfer cancels the in-flight transfer, if any. It reports whether
// a transfer was actually running.
func CancelTransfer() bool {
	currentMu.Lock()
	s := current
	currentMu.Unlock()
	if s == nil {
		return false
	}
	s.cancel()
	return true
}

// StartSend begins sending cfg.Files (or cfg.Text) in the background and
// returns immediately. Progress, prompts and the result arrive as events.
func StartSend(configJSON string, listener Listener) error {
	cfg, err := parseConfig(configJSON)
	if err != nil {
		return err
	}
	if len(cfg.Files) == 0 && strings.TrimSpace(cfg.Text) == "" {
		return errors.New("send requires at least one file or text")
	}
	return start(cfg, listener, true)
}

// StartReceive begins receiving with cfg.Code into cfg.OutDir in the
// background and returns immediately.
func StartReceive(configJSON string, listener Listener) error {
	cfg, err := parseConfig(configJSON)
	if err != nil {
		return err
	}
	if strings.TrimSpace(cfg.Code) == "" {
		return errors.New("receive requires a code")
	}
	if strings.TrimSpace(cfg.OutDir) == "" {
		return errors.New("receive requires an output directory")
	}
	return start(cfg, listener, false)
}

// AnswerPrompt resolves a pending prompt event (matched by Event.ID).
func AnswerPrompt(id int64, approved bool) { answer(id, approved) }

// AnswerSAS resolves a pending SAS verification event (matched by Event.ID).
func AnswerSAS(id int64, approved bool) { answer(id, approved) }

func answer(id int64, approved bool) {
	currentMu.Lock()
	s := current
	currentMu.Unlock()
	if s == nil {
		return
	}
	s.mu.Lock()
	ch, ok := s.pending[id]
	if ok {
		delete(s.pending, id)
	}
	s.mu.Unlock()
	if ok {
		select {
		case ch <- approved:
		default:
		}
	}
}

func parseConfig(configJSON string) (Config, error) {
	var cfg Config
	if err := json.Unmarshal([]byte(configJSON), &cfg); err != nil {
		return cfg, fmt.Errorf("invalid config JSON: %w", err)
	}
	// Mirror the CLI defaults (src/cli send/receive flags).
	if cfg.RelayPassword == "" {
		cfg.RelayPassword = models.DEFAULT_PASSPHRASE
	}
	if len(cfg.RelayPorts) == 0 {
		cfg.RelayPorts = []string{"9009", "9010", "9011", "9012", "9013"}
	}
	return cfg, nil
}

func start(cfg Config, listener Listener, sender bool) error {
	currentMu.Lock()
	if current != nil {
		currentMu.Unlock()
		return errTransferActive
	}
	ctx, cancel := context.WithCancel(context.Background())
	s := &session{
		cfg: cfg, listener: listener, cancel: cancel,
		pending: make(map[int64]chan bool),
	}
	current = s
	currentMu.Unlock()

	go s.run(ctx, sender)
	return nil
}

func (s *session) emit(ev Event) {
	if s.listener == nil {
		return
	}
	b, err := json.Marshal(ev)
	if err != nil {
		return
	}
	// A misbehaving listener must never crash the Go runtime across the
	// gomobile boundary.
	defer func() { _ = recover() }()
	s.listener.OnEvent(string(b))
}

func (s *session) finish(err error) {
	s.mu.Lock()
	s.finished = true
	pending := s.pending
	s.pending = make(map[int64]chan bool)
	s.mu.Unlock()
	for _, ch := range pending {
		select {
		case ch <- false:
		default:
		}
	}

	currentMu.Lock()
	if current == s {
		current = nil
	}
	currentMu.Unlock()

	switch {
	case err == nil:
		s.emit(Event{Type: "done", Message: "transfer complete"})
	case errors.Is(err, context.Canceled):
		s.emit(Event{Type: "error", Message: "transfer cancelled"})
	default:
		s.emit(Event{Type: "error", Message: err.Error()})
	}
}

func (s *session) ask(ctx context.Context, id int64, ch chan bool) (bool, error) {
	select {
	case approved := <-ch:
		return approved, nil
	case <-ctx.Done():
		return false, ctx.Err()
	}
}

func (s *session) prompt(ctx context.Context, q croc.Question) (bool, error) {
	id := s.nextID.Add(1)
	ch := make(chan bool, 1)
	s.mu.Lock()
	s.pending[id] = ch
	s.mu.Unlock()
	defer func() {
		s.mu.Lock()
		delete(s.pending, id)
		s.mu.Unlock()
	}()

	ev := Event{
		Type: "prompt", ID: id, Name: q.Name,
		Kind:         promptKindName(q.Kind),
		EmptyFolders: q.EmptyFolders,
	}
	for _, f := range q.Files {
		ev.Files = append(ev.Files, fileEvent{Name: f.Name, Size: f.Size, Folder: f.FolderRemote})
	}
	s.emit(ev)
	return s.ask(ctx, id, ch)
}

func (s *session) verifySAS(ctx context.Context, challenge croc.SASChallenge) (bool, error) {
	id := s.nextID.Add(1)
	ch := make(chan bool, 1)
	s.mu.Lock()
	s.pending[id] = ch
	s.mu.Unlock()
	defer func() {
		s.mu.Lock()
		delete(s.pending, id)
		s.mu.Unlock()
	}()

	s.emit(Event{
		Type: "sas", ID: id,
		Message: challenge.Format,
		Words:   []string{challenge.Words[0], challenge.Words[1]},
	})
	return s.ask(ctx, id, ch)
}

func promptKindName(kind croc.QuestionKind) string {
	switch kind {
	case croc.QuestionAccept:
		return "accept"
	case croc.QuestionSend:
		return "send"
	case croc.QuestionOverwrite:
		return "overwrite"
	default:
		return "unknown"
	}
}

// compressLevelFor maps the UI's compression names to flate levels.
func compressLevelFor(compression string) int {
	switch strings.ToLower(strings.TrimSpace(compression)) {
	case "balanced":
		return flate.BestSpeed
	case "best":
		return flate.BestCompression
	default: // "fast", "off" (unused: NoCompress wins) and unset
		return flate.HuffmanOnly
	}
}

func (s *session) baseOptions(sender bool) croc.Options {
	relay, relay6 := models.DEFAULT_RELAY, models.DEFAULT_RELAY6
	if s.cfg.Relay != "" {
		relay, relay6 = s.cfg.Relay, ""
	}
	opts := croc.Options{
		IsSender:         sender,
		SharedSecret:     strings.TrimSpace(s.cfg.Code),
		Debug:            s.cfg.Debug,
		RelayAddress:     relay,
		RelayAddress6:    relay6,
		RelayPorts:       s.cfg.RelayPorts,
		RelayPassword:    s.cfg.RelayPassword,
		DisableLocal:     s.cfg.DisableLocal,
		OnlyLocal:        s.cfg.OnlyLocal,
		IgnoreStdin:      true,
		NoPrompt:         false, // Prompt callback always answers; never stdin.
		Ask:              s.cfg.Ask,
		Confirm:          s.cfg.Confirm,
		VerifySAS:        s.verifySAS,
		Prompt:           s.prompt,
		Overwrite:        s.cfg.Overwrite,
		Rename:           s.cfg.Rename,
		NoCompress:       s.cfg.NoCompress || s.cfg.Compression == "off",
		CompressLevel:    compressLevelFor(s.cfg.Compression),
		ZipFolder:        s.cfg.ZipFolder,
		PAKE:             pakekey.ModeAuto,
		Curve:            pakekey.DefaultCurve,
		HashAlgorithm:    "xxhash",
		DisableClipboard: true,
		NoUpdateCheck:    true,
		// Quiet redirects Go's os.Stderr to DevNull process-wide in
		// croc.New; that only affects Go terminal output (progress bars,
		// instructions), which the mobile UI replaces with events.
		Quiet: true,
	}
	if sender {
		// Relay-only build: never select the (unavailable) Tailcat/DERP
		// data path. Local-relay (LAN-direct) routing still applies
		// because it is selected by control route, not by transport.
		opts.Transport = croc.TransportRelay
		if s.cfg.OnlyLocal {
			opts.Transport = croc.TransportAuto
		}
	} else {
		// Receivers must follow the sender's selection (croc.New rejects
		// a non-auto receiver transport).
		opts.Transport = croc.TransportAuto
		opts.OutDir = s.cfg.OutDir
	}
	return opts
}

// usesPublicRelay mirrors the CLI: default relay settings (no custom relay,
// not local-only) mean the sender/receiver rendezvous via the public pool.
func (s *session) usesPublicRelay(opts croc.Options) bool {
	return s.cfg.Relay == "" && !opts.OnlyLocal && opts.IP == ""
}

func (s *session) resolvePublicDirectory(ctx context.Context) (publicrelay.Directory, error) {
	resolver := publicrelay.DefaultResolver()
	if s.cfg.WorkDir != "" {
		// Android has no HOME-based config dir; persist the directory
		// cache in the app cache dir supplied by the Kotlin layer.
		resolver.CacheFile = filepath.Join(s.cfg.WorkDir, "relay-directory.json")
	} else {
		resolver.CacheFile = ""
	}
	return resolver.Resolve(ctx)
}

// assignPublicRelay binds opts to the pool relay that RelayIndex derives
// from the shared secret (the same mapping the CLI and web client use).
func assignPublicRelay(opts *croc.Options, addresses, candidates []string) {
	idx, err := codephrase.RelayIndex(opts.SharedSecret, len(addresses))
	if err != nil || idx < 0 || idx >= len(addresses) {
		return
	}
	opts.RelayAddress = addresses[idx]
	opts.RelayAddress6 = ""
	opts.PublicRelay = true
	if !opts.IsSender {
		opts.RelayCandidates = candidates
	}
}

// applyPublicRelay mirrors src/cli's public-relay selection: a sender with
// no code probes the pool, generates a code bound to the fastest relay and
// emits it; a receiver (or a sender with a user-supplied code) is assigned
// the relay its code maps to. On any failure the default-relay options from
// baseOptions remain in effect.
func (s *session) applyPublicRelay(ctx context.Context, opts *croc.Options) {
	if !s.usesPublicRelay(*opts) {
		return
	}
	directory, err := s.resolvePublicDirectory(ctx)
	if err != nil || len(directory.Addresses) == 0 {
		return
	}
	addresses := directory.Addresses
	if opts.IsSender && opts.SharedSecret == "" {
		if idx, _, err := publicrelay.SelectFirst(ctx, addresses, publicrelay.ProbeTimeout, tcp.MeasureServerLatencyContext); err == nil {
			if code, err := codephrase.GenerateForRelay(idx, len(addresses)); err == nil {
				opts.SharedSecret = code
				s.emit(Event{Type: "code", Code: code, Message: "share this code with the recipient"})
			}
		}
	}
	if opts.SharedSecret == "" {
		return
	}
	assignPublicRelay(opts, addresses, directory.Candidates(opts.SharedSecret))
}

func (s *session) run(ctx context.Context, sender bool) {
	var err error
	if sender {
		err = s.runSend(ctx)
	} else {
		err = s.runReceive(ctx)
	}
	s.finish(err)
}

func (s *session) runSend(ctx context.Context) error {
	cfg := s.cfg
	files := cfg.Files
	cleanup := func() {}
	if len(files) == 0 && cfg.Text != "" {
		dir := cfg.WorkDir
		if dir == "" {
			dir = os.TempDir()
		}
		if err := os.MkdirAll(dir, 0o755); err != nil {
			return err
		}
		f, err := os.CreateTemp(dir, "croc-text-*.txt")
		if err != nil {
			return err
		}
		if _, err := f.WriteString(cfg.Text); err != nil {
			f.Close()
			os.Remove(f.Name())
			return err
		}
		f.Close()
		files = []string{f.Name()}
		cleanup = func() { os.Remove(f.Name()) }
	}
	defer cleanup()

	opts := s.baseOptions(true)
	opts.SendingText = cfg.Text != "" && len(cfg.Files) == 0
	// Bind a generated code to the fastest public relay (mirrors the CLI);
	// a CLI receiver probes relay candidates derived from the code, so a
	// sender on only the single default relay would not be found off-LAN.
	s.applyPublicRelay(ctx, &opts)
	if opts.SharedSecret == "" {
		code, err := codephrase.Generate()
		if err != nil {
			return fmt.Errorf("could not generate code phrase: %w", err)
		}
		opts.SharedSecret = code
		s.emit(Event{Type: "code", Code: code, Message: "share this code with the recipient"})
	}

	filesInfo, emptyFolders, totalFolders, err := croc.GetFilesInfoWithExactExclusionsContext(
		ctx, files, opts.ZipFolder, false, nil, nil)
	if err != nil {
		return err
	}

	client, err := croc.NewCtx(ctx, opts)
	if err != nil {
		return err
	}
	s.setClient(client)
	stopPolling := s.startPolling(ctx, client)
	defer stopPolling()

	return client.Send(filesInfo, emptyFolders, totalFolders)
}

func (s *session) runReceive(ctx context.Context) error {
	if err := os.MkdirAll(s.cfg.OutDir, 0o755); err != nil {
		return fmt.Errorf("could not create output directory: %w", err)
	}
	opts := s.baseOptions(false)
	s.applyPublicRelay(ctx, &opts)
	client, err := croc.NewCtx(ctx, opts)
	if err != nil {
		return err
	}
	s.setClient(client)
	stopPolling := s.startPolling(ctx, client)
	defer stopPolling()
	return client.Receive()
}

func (s *session) setClient(client *croc.Client) {
	s.mu.Lock()
	s.client = client
	s.mu.Unlock()
}

func (s *session) startPolling(ctx context.Context, client *croc.Client) func() {
	done := make(chan struct{})
	go func() {
		ticker := time.NewTicker(300 * time.Millisecond)
		defer ticker.Stop()
		var lastKey string
		emit := func() {
			ev, key := snapshot(client)
			if key == lastKey {
				return
			}
			lastKey = key
			s.emit(ev)
		}
		emit()
		for {
			select {
			case <-done:
				return
			case <-ctx.Done():
				return
			case <-ticker.C:
				emit()
			}
		}
	}()
	return func() { close(done) }
}

// snapshot derives a progress event from the client's exported state.
// TotalSent counts bytes of the current file on both sides (reset per file),
// so completed bytes = finished files + clamped current-file progress.
func snapshot(client *croc.Client) (Event, string) {
	files := client.FilesToTransfer
	var total int64
	for _, f := range files {
		total += f.Size
	}
	var done int64
	for idx := range client.FilesHasFinished {
		if idx >= 0 && idx < len(files) {
			done += files[idx].Size
		}
	}
	cur := client.FilesToTransferCurrentNum
	curName := ""
	if cur >= 0 && cur < len(files) {
		curName = filepath.Base(files[cur].Name)
		if sent := client.TotalSent; sent > 0 {
			done += min(sent, files[cur].Size)
		}
	}

	phase := "waiting"
	switch {
	case client.Step4FileTransferred:
		phase = "finishing"
	case client.Step3RecipientRequestFile:
		phase = "transferring"
	case client.Step2FileInfoTransferred:
		phase = "negotiating"
	case client.Step1ChannelSecured:
		phase = "connected"
	}

	ev := Event{
		Type: "progress", Phase: phase,
		CurrentFile: curName, CurrentIndex: cur,
		TotalFiles: len(files), TotalBytes: total, DoneBytes: done,
	}
	key := fmt.Sprintf("%s|%s|%d|%d/%d", phase, curName, cur, done, total)
	return ev, key
}
