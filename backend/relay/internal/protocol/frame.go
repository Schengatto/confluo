package protocol

import (
	"bufio"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"sync"
)

const (
	UpgradeProtocol = "confluo-tunnel-v1"
	MaxFrameBytes   = 32 * 1024 * 1024 // 32 MiB per JSON frame
	MaxBodyBytes    = 20 * 1024 * 1024 // 20 MiB raw body (~26.7 MiB base64 in JSON)
)

type FrameType string

const (
	FrameRequest  FrameType = "req"
	FrameResponse FrameType = "resp"
	FramePing     FrameType = "ping"
	FramePong     FrameType = "pong"
)

type Frame struct {
	Type    FrameType           `json:"type"`
	ID      string              `json:"id,omitempty"`
	Target  string              `json:"target,omitempty"`
	Method  string              `json:"method,omitempty"`
	Path    string              `json:"path,omitempty"`
	Query   string              `json:"query,omitempty"`
	Status  int                 `json:"status,omitempty"`
	Headers map[string][]string `json:"headers,omitempty"`
	Body    []byte              `json:"body,omitempty"`
	Error   string              `json:"error,omitempty"`
}

// Conn wraps a hijacked net.Conn for thread-safe length-prefixed JSON frames.
type Conn struct {
	raw net.Conn
	r   *bufio.Reader
	wmu sync.Mutex
}

func NewConn(raw net.Conn, br *bufio.Reader) *Conn {
	if br == nil {
		br = bufio.NewReader(raw)
	}
	return &Conn{raw: raw, r: br}
}

func (c *Conn) Close() error {
	return c.raw.Close()
}

func (c *Conn) WriteFrame(f Frame) error {
	payload, err := json.Marshal(f)
	if err != nil {
		return err
	}
	if len(payload) > MaxFrameBytes {
		return fmt.Errorf("frame too large: %d > %d", len(payload), MaxFrameBytes)
	}
	var hdr [4]byte
	binary.BigEndian.PutUint32(hdr[:], uint32(len(payload)))

	c.wmu.Lock()
	defer c.wmu.Unlock()
	if _, err := c.raw.Write(hdr[:]); err != nil {
		return err
	}
	_, err = c.raw.Write(payload)
	return err
}

func (c *Conn) ReadFrame() (Frame, error) {
	var hdr [4]byte
	if _, err := io.ReadFull(c.r, hdr[:]); err != nil {
		return Frame{}, err
	}
	size := binary.BigEndian.Uint32(hdr[:])
	if size == 0 || size > MaxFrameBytes {
		return Frame{}, errors.New("invalid frame size")
	}
	buf := make([]byte, size)
	if _, err := io.ReadFull(c.r, buf); err != nil {
		return Frame{}, err
	}
	var f Frame
	if err := json.Unmarshal(buf, &f); err != nil {
		return Frame{}, err
	}
	return f, nil
}
