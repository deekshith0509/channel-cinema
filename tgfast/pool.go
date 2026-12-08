package tgfast

import (
	"context"
	"fmt"
	"sync"
	"sync/atomic"
	"time"
)

const (
	maxRetries    = 3
	retryBackoff  = time.Second
	maxBackoff    = 30 * time.Second
)

// pool holds the round-robin bot pool. Workers are added dynamically via AddBot.
type pool struct {
	apiID      int
	apiHash    string
	sessionDir string
	engineCtx  context.Context

	mu      sync.RWMutex
	workers []*worker
	idx     atomic.Int32
}

func newPool(apiID int, apiHash, sessionDir string, ctx context.Context) *pool {
	return &pool{
		apiID:      apiID,
		apiHash:    apiHash,
		sessionDir: sessionDir,
		engineCtx:  ctx,
	}
}

// add starts a new worker bot and appends it to the pool. Blocks until ready or error.
func (p *pool) add(token string) (string, error) {
	p.mu.Lock()
	id := len(p.workers)
	w := newWorker(id, token)
	p.workers = append(p.workers, w)
	p.mu.Unlock()

	if err := w.start(p.engineCtx, p.apiID, p.apiHash, p.sessionDir); err != nil {
		// Remove on failure to keep the pool consistent.
		p.mu.Lock()
		p.workers = p.workers[:len(p.workers)-1]
		p.mu.Unlock()
		return "", fmt.Errorf("worker %d start: %w", id, err)
	}
	return w.username, nil
}

// count returns the number of active bots in the pool.
func (p *pool) count() int {
	p.mu.RLock()
	defer p.mu.RUnlock()
	return len(p.workers)
}

// next returns the next worker in round-robin order.
func (p *pool) next() (*worker, error) {
	p.mu.RLock()
	defer p.mu.RUnlock()
	if len(p.workers) == 0 {
		return nil, fmt.Errorf("no bots in pool")
	}
	n := int(p.idx.Add(1))
	return p.workers[n%len(p.workers)], nil
}

// resolveFile returns size/mime/name for the document in the cache channel message.
func (p *pool) resolveFile(channelID, messageID int64) (*FileInfo, error) {
	w, err := p.next()
	if err != nil {
		return nil, err
	}
	return w.resolveFileInfo(channelID, messageID)
}

// readChunk fetches bytes with per-attempt bot rotation and exponential backoff.
func (p *pool) readChunk(channelID, messageID, offset int64, limit int32) ([]byte, error) {
	var lastErr error
	backoff := retryBackoff

	for attempt := 0; attempt < maxRetries; attempt++ {
		if attempt > 0 {
			time.Sleep(backoff)
			if backoff < maxBackoff {
				backoff *= 2
			}
		}

		w, err := p.next()
		if err != nil {
			return nil, err
		}

		data, err := w.readChunk(channelID, messageID, offset, limit)
		if err == nil {
			return data, nil
		}
		lastErr = err
	}

	return nil, fmt.Errorf("readChunk after %d retries: %w", maxRetries, lastErr)
}
