package crocmobile

import (
	"compress/flate"
	"context"
	"encoding/json"
	"os"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"github.com/schollz/croc/v11/src/codephrase"
	"github.com/schollz/croc/v11/src/croc"
	"github.com/schollz/croc/v11/src/pakekey"
	"github.com/schollz/croc/v11/src/tcp"
)

type collectingListener struct{ events chan Event }

func (l *collectingListener) OnEvent(eventJSON string) {
	var ev Event
	if err := json.Unmarshal([]byte(eventJSON), &ev); err == nil {
		l.events <- ev
	}
}

func TestParseConfigDefaults(t *testing.T) {
	cfg, err := parseConfig(`{"code":"x-y-z"}`)
	if err != nil {
		t.Fatal(err)
	}
	if cfg.RelayPassword != "pass123" {
		t.Fatalf("relay password = %q, want pass123", cfg.RelayPassword)
	}
	if len(cfg.RelayPorts) != 5 || cfg.RelayPorts[0] != "9009" {
		t.Fatalf("relay ports = %v, want 9009..9013", cfg.RelayPorts)
	}
}

func TestGenerateCode(t *testing.T) {
	code, err := GenerateCode()
	if err != nil {
		t.Fatal(err)
	}
	if parts := strings.Split(code, "-"); len(parts) != 3 {
		t.Fatalf("code %q: want three hyphenated words", code)
	}
}

func TestAssignPublicRelay(t *testing.T) {
	addresses := []string{"1.getcroc.com:9009", "2.getcroc.com:9009", "3.getcroc.com:9009", "4.getcroc.com:9009"}

	// A generated-for-relay code must map back to that same relay.
	code, err := codephrase.GenerateForRelay(2, len(addresses))
	if err != nil {
		t.Fatal(err)
	}
	senderOpts := croc.Options{IsSender: true, SharedSecret: code, RelayAddress: "default:9009", RelayAddress6: "default6:9009"}
	assignPublicRelay(&senderOpts, addresses, nil)
	if senderOpts.RelayAddress != addresses[2] || senderOpts.RelayAddress6 != "" || !senderOpts.PublicRelay {
		t.Fatalf("sender relay = %q/%q public=%v, want %q", senderOpts.RelayAddress, senderOpts.RelayAddress6, senderOpts.PublicRelay, addresses[2])
	}

	// A receiver gets the same relay plus the candidate list to probe.
	receiverOpts := croc.Options{IsSender: false, SharedSecret: code}
	candidates := []string{addresses[2], addresses[0]}
	assignPublicRelay(&receiverOpts, addresses, candidates)
	if receiverOpts.RelayAddress != addresses[2] || len(receiverOpts.RelayCandidates) != 2 {
		t.Fatalf("receiver relay=%q candidates=%v", receiverOpts.RelayAddress, receiverOpts.RelayCandidates)
	}

	// Custom-relay configs never use the public pool.
	s := &session{cfg: Config{Relay: "127.0.0.1:9009"}}
	if s.usesPublicRelay(croc.Options{}) {
		t.Fatal("custom relay: usesPublicRelay = true, want false")
	}
	s.cfg.Relay = ""
	if !s.usesPublicRelay(croc.Options{}) {
		t.Fatal("default relay: usesPublicRelay = false, want true")
	}
	if s.usesPublicRelay(croc.Options{OnlyLocal: true}) {
		t.Fatal("local-only: usesPublicRelay = true, want false")
	}
}

func TestCompressionConfigMapping(t *testing.T) {
	cases := []struct {
		compression string
		noCompress  bool
		level       int
	}{
		{"", false, flate.HuffmanOnly},
		{"fast", false, flate.HuffmanOnly},
		{"balanced", false, flate.BestSpeed},
		{"best", false, flate.BestCompression},
		{"off", true, flate.HuffmanOnly},
		{"unknown", false, flate.HuffmanOnly},
	}
	for _, tc := range cases {
		opts := (&session{cfg: Config{Compression: tc.compression}}).baseOptions(true)
		if opts.NoCompress != tc.noCompress || opts.CompressLevel != tc.level {
			t.Fatalf("compression=%q: NoCompress=%v level=%d, want %v/%d",
				tc.compression, opts.NoCompress, opts.CompressLevel, tc.noCompress, tc.level)
		}
	}
	// Legacy boolean still wins.
	opts := (&session{cfg: Config{NoCompress: true}}).baseOptions(true)
	if !opts.NoCompress {
		t.Fatal("NoCompress config: want true")
	}
}

func TestStartValidation(t *testing.T) {
	if err := StartSend(`{}`, nil); err == nil {
		t.Fatal("send without files: want error")
	}
	if err := StartSend(`not json`, nil); err == nil {
		t.Fatal("send with bad JSON: want error")
	}
	if err := StartReceive(`{"code":"a-b-c"}`, nil); err == nil {
		t.Fatal("receive without outDir: want error")
	}
	if err := StartReceive(`{"outDir":"/tmp/x"}`, nil); err == nil {
		t.Fatal("receive without code: want error")
	}
}

// TestMobileSendToCoreReceiver runs a real transfer: crocmobile sender ->
// local croc relay -> core croc receiver, and checks the received bytes.
func TestMobileSendToCoreReceiver(t *testing.T) {
	// Local relay on 29009 (control) + 29010 (data), password pass123.
	relayCtx, relayCancel := context.WithCancel(context.Background())
	defer relayCancel()
	go func() {
		_ = tcp.RunCtx(relayCtx, "warn", "127.0.0.1", "29009", "pass123", "29010")
	}()
	go func() {
		_ = tcp.RunCtx(relayCtx, "warn", "127.0.0.1", "29010", "pass123", "29009")
	}()
	time.Sleep(300 * time.Millisecond)

	dir := t.TempDir()
	srcPath := filepath.Join(dir, "hello.txt")
	want := []byte("hello from crocmobile\n")
	if err := os.WriteFile(srcPath, want, 0o644); err != nil {
		t.Fatal(err)
	}
	outDir := filepath.Join(dir, "out")
	if err := os.MkdirAll(outDir, 0o755); err != nil {
		t.Fatal(err)
	}

	listener := &collectingListener{events: make(chan Event, 64)}
	cfgJSON, _ := json.Marshal(map[string]any{
		"files":         []string{srcPath},
		"relay":         "127.0.0.1:29009",
		"relayPorts":    []string{"29009", "29010"},
		"disableLocal":  true,
		"overwrite":     true,
		"noCompress":    true,
		"relayPassword": "pass123",
	})
	if err := StartSend(string(cfgJSON), listener); err != nil {
		t.Fatal(err)
	}

	// Wait for the generated code, then receive with the core client.
	var code string
	timeout := time.After(30 * time.Second)
	for code == "" {
		select {
		case ev := <-listener.events:
			if ev.Type == "code" {
				code = ev.Code
			}
			if ev.Type == "error" {
				t.Fatalf("sender error before code: %s", ev.Message)
			}
		case <-timeout:
			t.Fatal("timed out waiting for generated code")
		}
	}

	recvErr := make(chan error, 1)
	go func() {
		client, err := croc.NewCtx(context.Background(), croc.Options{
			SharedSecret:     code,
			IsSender:         false,
			RelayAddress:     "127.0.0.1:29009",
			RelayPorts:       []string{"29009", "29010"},
			RelayPassword:    "pass123",
			NoPrompt:         true,
			DisableLocal:     true,
			DisableClipboard: true,
			Overwrite:        true,
			NoCompress:       true,
			PAKE:             pakekey.ModeAuto,
			Curve:            pakekey.DefaultCurve,
			HashAlgorithm:    "xxhash",
			Transport:        croc.TransportAuto,
			OutDir:           outDir,
		})
		if err != nil {
			recvErr <- err
			return
		}
		recvErr <- client.Receive()
	}()

	// Drain sender events until done/error while the receiver runs.
	senderDone := false
	for !senderDone {
		select {
		case ev := <-listener.events:
			switch ev.Type {
			case "done":
				senderDone = true
			case "error":
				t.Fatalf("sender error: %s", ev.Message)
			}
		case err := <-recvErr:
			if err != nil {
				t.Fatalf("receiver error: %v", err)
			}
		case <-timeout:
			t.Fatal("timed out waiting for transfer")
		}
	}
	select {
	case err := <-recvErr:
		if err != nil {
			t.Fatalf("receiver error: %v", err)
		}
	case <-time.After(10 * time.Second):
		t.Fatal("receiver did not finish")
	}
	got, err := os.ReadFile(filepath.Join(outDir, "hello.txt"))
	if err != nil {
		t.Fatal(err)
	}
	if string(got) != string(want) {
		t.Fatalf("received %q, want %q", got, want)
	}
}
