package tgfast

import (
	"context"
	"os"
	"sync"
)

// jsonSessionStorage persists a gotd session as a raw JSON file at path.
// Implements telegram.SessionStorage.
type jsonSessionStorage struct {
	mu   sync.Mutex
	path string
}

func (s *jsonSessionStorage) LoadSession(_ context.Context) ([]byte, error) {
	s.mu.Lock()
	defer s.mu.Unlock()
	data, err := os.ReadFile(s.path)
	if os.IsNotExist(err) {
		return nil, nil
	}
	return data, err
}

func (s *jsonSessionStorage) StoreSession(_ context.Context, data []byte) error {
	s.mu.Lock()
	defer s.mu.Unlock()
	return os.WriteFile(s.path, data, 0o600)
}
