package tgfast

import (
	"context"
	"errors"
	"fmt"
	"path/filepath"
	"strconv"
	"sync"
	"time"

	"github.com/gotd/contrib/middleware/floodwait"
	"github.com/gotd/contrib/middleware/ratelimit"
	"github.com/gotd/td/telegram"
	"github.com/gotd/td/tg"
	"go.uber.org/zap"
	"golang.org/x/time/rate"
)

// locKey uniquely identifies a Telegram document within the cache channel.
type locKey struct{ channelID, messageID int64 }

// worker wraps a single bot's MTProto client and exposes blocking file-fetch primitives.
// All exported methods are goroutine-safe.
type worker struct {
	id    int
	token string

	mu       sync.Mutex
	api      *tg.Client
	runCtx   context.Context
	username string
	locCache map[locKey]*tg.InputDocumentFileLocation

	// ready is closed once the bot is authorized and ready to serve requests.
	ready chan struct{}
}

func newWorker(id int, token string) *worker {
	return &worker{
		id:       id,
		token:    token,
		locCache: make(map[locKey]*tg.InputDocumentFileLocation),
		ready:    make(chan struct{}),
	}
}

// start launches the bot's MTProto connection in a background goroutine.
// It blocks until the bot is authorized and ready, or ctx is cancelled.
func (w *worker) start(ctx context.Context, apiID int, apiHash, sessionDir string) error {
	sessionPath := filepath.Join(sessionDir, fmt.Sprintf("worker-%d.json", w.id))
	storage := &jsonSessionStorage{path: sessionPath}

	client := telegram.NewClient(apiID, apiHash, telegram.Options{
		SessionStorage: storage,
		Logger:         zap.NewNop(),
		Middlewares: []telegram.Middleware{
			floodwait.NewSimpleWaiter().WithMaxRetries(10),
			ratelimit.New(rate.Every(100*time.Millisecond), 5),
		},
	})

	startErr := make(chan error, 1)

	go func() {
		err := client.Run(ctx, func(ctx context.Context) error {
			status, err := client.Auth().Status(ctx)
			if err != nil {
				return fmt.Errorf("auth status: %w", err)
			}
			if !status.Authorized {
				if _, err := client.Auth().Bot(ctx, w.token); err != nil {
					return fmt.Errorf("bot auth: %w", err)
				}
			}
			self, err := client.Self(ctx)
			if err != nil {
				return fmt.Errorf("get self: %w", err)
			}

			w.mu.Lock()
			w.api = client.API()
			w.runCtx = ctx
			w.username = self.Username
			w.mu.Unlock()
			close(w.ready)

			// Keep the connection alive with periodic pings.
			// gotd reconnects automatically; we just need this goroutine to survive.
			ticker := time.NewTicker(4 * time.Minute)
			defer ticker.Stop()
			for {
				select {
				case <-ctx.Done():
					return ctx.Err()
				case <-ticker.C:
					//nolint:errcheck
					client.API().UpdatesGetState(ctx)
				}
			}
		})
		if err != nil && !errors.Is(err, context.Canceled) {
			startErr <- err
		}
	}()

	select {
	case <-w.ready:
		return nil
	case err := <-startErr:
		return err
	case <-ctx.Done():
		return ctx.Err()
	case <-time.After(30 * time.Second):
		return fmt.Errorf("worker %d: timed out waiting for bot auth", w.id)
	}
}

// resolveDoc fetches the document location for the given (channelID, messageID), caching it
// per worker session. On FILE_REFERENCE_EXPIRED the cache entry is evicted and re-fetched once.
func (w *worker) resolveDoc(channelID, messageID int64, forceRefresh bool) (*tg.InputDocumentFileLocation, error) {
	key := locKey{channelID, messageID}

	w.mu.Lock()
	cached, ok := w.locCache[key]
	w.mu.Unlock()

	if ok && !forceRefresh {
		return cached, nil
	}

	w.mu.Lock()
	api := w.api
	ctx := w.runCtx
	w.mu.Unlock()

	result, err := api.ChannelsGetMessages(ctx, &tg.ChannelsGetMessagesRequest{
		// AccessHash: 0 is accepted by Telegram for channels the bot administers.
		Channel: &tg.InputChannel{ChannelID: channelID, AccessHash: 0},
		ID:      []tg.InputMessageClass{&tg.InputMessageID{ID: int(messageID)}},
	})
	if err != nil {
		return nil, fmt.Errorf("get messages: %w", err)
	}

	msgs, ok := result.(*tg.MessagesChannelMessages)
	if !ok {
		return nil, fmt.Errorf("unexpected messages type %T", result)
	}

	for _, msg := range msgs.Messages {
		m, ok := msg.(*tg.Message)
		if !ok {
			continue
		}
		media, ok := m.Media.(*tg.MessageMediaDocument)
		if !ok {
			continue
		}
		doc, ok := media.Document.(*tg.Document)
		if !ok {
			continue
		}
		loc := doc.AsInputDocumentFileLocation()

		w.mu.Lock()
		w.locCache[key] = loc
		w.mu.Unlock()

		return loc, nil
	}

	return nil, fmt.Errorf("no document in message %d", messageID)
}

// resolveFileInfo fetches size/mime/name for the given message, using any worker instance.
func (w *worker) resolveFileInfo(channelID, messageID int64) (*FileInfo, error) {
	w.mu.Lock()
	api := w.api
	ctx := w.runCtx
	w.mu.Unlock()

	result, err := api.ChannelsGetMessages(ctx, &tg.ChannelsGetMessagesRequest{
		Channel: &tg.InputChannel{ChannelID: channelID, AccessHash: 0},
		ID:      []tg.InputMessageClass{&tg.InputMessageID{ID: int(messageID)}},
	})
	if err != nil {
		return nil, fmt.Errorf("get messages: %w", err)
	}

	msgs, ok := result.(*tg.MessagesChannelMessages)
	if !ok {
		return nil, fmt.Errorf("unexpected messages type %T", result)
	}

	for _, msg := range msgs.Messages {
		m, ok := msg.(*tg.Message)
		if !ok {
			continue
		}
		media, ok := m.Media.(*tg.MessageMediaDocument)
		if !ok {
			continue
		}
		doc, ok := media.Document.(*tg.Document)
		if !ok {
			continue
		}

		info := &FileInfo{
			Size: doc.Size,
			Mime: doc.MimeType,
		}
		for _, attr := range doc.Attributes {
			if fn, ok := attr.(*tg.DocumentAttributeFilename); ok {
				info.Name = fn.FileName
			}
		}
		if info.Name == "" {
			info.Name = strconv.FormatInt(messageID, 10) + ".bin"
		}
		return info, nil
	}

	return nil, fmt.Errorf("no document in message %d", messageID)
}

// readChunk fetches [offset, offset+limit) bytes of the document via upload.getFile.
// On FILE_REFERENCE_EXPIRED the location is refreshed and retried once.
func (w *worker) readChunk(channelID, messageID, offset int64, limit int32) ([]byte, error) {
	for attempt := 0; attempt < 2; attempt++ {
		loc, err := w.resolveDoc(channelID, messageID, attempt > 0)
		if err != nil {
			return nil, err
		}

		w.mu.Lock()
		api := w.api
		ctx := w.runCtx
		w.mu.Unlock()

		res, err := api.UploadGetFile(ctx, &tg.UploadGetFileRequest{
			Location: loc,
			Offset:   offset,
			Limit:    int(limit),
		})
		if err != nil {
			if isFileReferenceExpired(err) && attempt == 0 {
				continue // retry with fresh location
			}
			return nil, fmt.Errorf("upload.getFile: %w", err)
		}

		switch r := res.(type) {
		case *tg.UploadFile:
			return r.Bytes, nil
		case *tg.UploadFileCDNRedirect:
			return nil, fmt.Errorf("CDN redirect to DC %d not supported", r.DCID)
		default:
			return nil, fmt.Errorf("unexpected getFile response type %T", res)
		}
	}
	return nil, fmt.Errorf("readChunk: failed after retry")
}

func isFileReferenceExpired(err error) bool {
	if err == nil {
		return false
	}
	msg := err.Error()
	for _, s := range []string{"FILE_REFERENCE_EXPIRED", "FILE_REFERENCE_INVALID", "file reference"} {
		if containsCI(msg, s) {
			return true
		}
	}
	return false
}

func containsCI(s, sub string) bool {
	if len(sub) > len(s) {
		return false
	}
	for i := 0; i <= len(s)-len(sub); i++ {
		if equalFold(s[i:i+len(sub)], sub) {
			return true
		}
	}
	return false
}

func equalFold(a, b string) bool {
	if len(a) != len(b) {
		return false
	}
	for i := 0; i < len(a); i++ {
		ca, cb := a[i], b[i]
		if ca >= 'A' && ca <= 'Z' {
			ca += 32
		}
		if cb >= 'A' && cb <= 'Z' {
			cb += 32
		}
		if ca != cb {
			return false
		}
	}
	return true
}
