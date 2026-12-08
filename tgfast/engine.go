// Package tgfast is the gomobile-exported API for the embedded Telegram bot engine.
// Build as an Android AAR with:
//
//	gomobile bind -target=android -o tgfast.aar dev.channelcinema/tgfast
//
// gomobile type rules: only primitives, string, []byte, error, and exported struct
// pointer types are allowed in exported signatures.
package tgfast

import (
	"context"
	"fmt"
	"os"
)

// FileInfo carries metadata for a Telegram document.
// Field types are gomobile-compatible (int64, string).
type FileInfo struct {
	Size int64
	Mime string
	Name string
}

// Engine is the in-process bot pool. Create exactly one instance per app process
// via NewEngine; all methods are goroutine-safe.
type Engine struct {
	pool   *pool
	cancel context.CancelFunc
}

// NewEngine creates the engine with the given API credentials and a directory for per-bot
// session files. The directory must exist and be writable (use the app's filesDir).
// Returned error is non-nil if the directory cannot be created.
func NewEngine(apiID int64, apiHash, sessionDir string) (*Engine, error) {
	if err := os.MkdirAll(sessionDir, 0o700); err != nil {
		return nil, fmt.Errorf("create sessionDir: %w", err)
	}
	ctx, cancel := context.WithCancel(context.Background())
	e := &Engine{
		pool:   newPool(int(apiID), apiHash, sessionDir, ctx),
		cancel: cancel,
	}
	return e, nil
}

// AddBot authenticates a bot by token and adds it to the pool.
// Blocks until the bot is connected and ready (usually < 5 s on first run, < 1 s on resume).
// Returns the bot's @username on success.
func (e *Engine) AddBot(token string) (string, error) {
	return e.pool.add(token)
}

// BotCount returns the number of live bots in the pool.
func (e *Engine) BotCount() int64 {
	return int64(e.pool.count())
}

// ResolveFile returns size/mime/name of the document at (channelID, messageID) in the cache
// channel. channelID must be the raw MTProto channel ID (positive; not the TDLib negative form).
func (e *Engine) ResolveFile(channelID, messageID int64) (*FileInfo, error) {
	return e.pool.resolveFile(channelID, messageID)
}

// ReadChunk fetches [offset, offset+limit) bytes of the document. offset and limit must be
// 4096-aligned; limit must be ≤ 1 MiB. These constraints are Telegram's upload.getFile rules
// and are enforced by the caller (BotFileUpstream).
func (e *Engine) ReadChunk(channelID, messageID, offset int64, limit int32) ([]byte, error) {
	return e.pool.readChunk(channelID, messageID, offset, limit)
}

// Close gracefully shuts down all bot connections. Call on app destroy.
func (e *Engine) Close() {
	e.cancel()
}
