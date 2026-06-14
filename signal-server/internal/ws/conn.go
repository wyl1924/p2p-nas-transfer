package ws

import (
	"bufio"
	"crypto/sha1"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"strings"
)

const websocketGUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

type Conn struct {
	conn net.Conn
	rw   *bufio.ReadWriter
}

func Accept(w http.ResponseWriter, r *http.Request) (*Conn, error) {
	if !headerContainsToken(r.Header, "Connection", "upgrade") {
		return nil, fmt.Errorf("connection header must include upgrade")
	}

	if !headerContainsToken(r.Header, "Upgrade", "websocket") {
		return nil, fmt.Errorf("upgrade header must be websocket")
	}

	if strings.TrimSpace(r.Header.Get("Sec-WebSocket-Version")) != "13" {
		return nil, fmt.Errorf("unsupported websocket version")
	}

	key := strings.TrimSpace(r.Header.Get("Sec-WebSocket-Key"))
	if key == "" {
		return nil, fmt.Errorf("missing websocket key")
	}

	hijacker, ok := w.(http.Hijacker)
	if !ok {
		return nil, fmt.Errorf("response writer does not support hijacking")
	}

	netConn, readWriter, err := hijacker.Hijack()
	if err != nil {
		return nil, err
	}

	acceptKey := computeAcceptKey(key)
	response := strings.Join([]string{
		"HTTP/1.1 101 Switching Protocols",
		"Upgrade: websocket",
		"Connection: Upgrade",
		"Sec-WebSocket-Accept: " + acceptKey,
		"",
		"",
	}, "\r\n")

	if _, err := readWriter.WriteString(response); err != nil {
		_ = netConn.Close()
		return nil, err
	}

	if err := readWriter.Flush(); err != nil {
		_ = netConn.Close()
		return nil, err
	}

	return &Conn{
		conn: netConn,
		rw:   readWriter,
	}, nil
}

func (c *Conn) ReadJSON(dest any) error {
	for {
		opcode, payload, err := c.readFrame()
		if err != nil {
			return err
		}

		switch opcode {
		case 0x1:
			return json.Unmarshal(payload, dest)
		case 0x8:
			return io.EOF
		case 0x9:
			if err := c.writeFrame(0xA, payload); err != nil {
				return err
			}
		case 0xA:
			continue
		default:
			return fmt.Errorf("unsupported websocket opcode: %d", opcode)
		}
	}
}

func (c *Conn) WriteJSON(value any) error {
	payload, err := json.Marshal(value)
	if err != nil {
		return err
	}

	return c.writeFrame(0x1, payload)
}

func (c *Conn) Close() error {
	return c.conn.Close()
}

func (c *Conn) readFrame() (byte, []byte, error) {
	header := make([]byte, 2)
	if _, err := io.ReadFull(c.rw, header); err != nil {
		return 0, nil, err
	}

	fin := header[0]&0x80 != 0
	opcode := header[0] & 0x0F
	masked := header[1]&0x80 != 0
	if !fin {
		return 0, nil, fmt.Errorf("fragmented websocket frames are not supported")
	}
	if !masked {
		return 0, nil, fmt.Errorf("client websocket frame must be masked")
	}

	payloadLength, err := readPayloadLength(c.rw, header[1]&0x7F)
	if err != nil {
		return 0, nil, err
	}

	mask := make([]byte, 4)
	if _, err := io.ReadFull(c.rw, mask); err != nil {
		return 0, nil, err
	}

	payload := make([]byte, payloadLength)
	if _, err := io.ReadFull(c.rw, payload); err != nil {
		return 0, nil, err
	}

	for index := range payload {
		payload[index] ^= mask[index%4]
	}

	return opcode, payload, nil
}

func (c *Conn) writeFrame(opcode byte, payload []byte) error {
	header := []byte{0x80 | opcode}
	payloadLength := len(payload)

	switch {
	case payloadLength < 126:
		header = append(header, byte(payloadLength))
	case payloadLength <= 65535:
		header = append(header, 126, byte(payloadLength>>8), byte(payloadLength))
	default:
		header = append(header, 127)
		extended := make([]byte, 8)
		binary.BigEndian.PutUint64(extended, uint64(payloadLength))
		header = append(header, extended...)
	}

	if _, err := c.rw.Write(header); err != nil {
		return err
	}

	if _, err := c.rw.Write(payload); err != nil {
		return err
	}

	return c.rw.Flush()
}

func computeAcceptKey(key string) string {
	sum := sha1.Sum([]byte(key + websocketGUID))
	return base64.StdEncoding.EncodeToString(sum[:])
}

func headerContainsToken(header http.Header, key string, token string) bool {
	for _, entry := range header.Values(key) {
		for _, candidate := range strings.Split(entry, ",") {
			if strings.EqualFold(strings.TrimSpace(candidate), token) {
				return true
			}
		}
	}

	return false
}

func readPayloadLength(reader io.Reader, encoded byte) (int, error) {
	switch encoded {
	case 126:
		extended := make([]byte, 2)
		if _, err := io.ReadFull(reader, extended); err != nil {
			return 0, err
		}
		return int(binary.BigEndian.Uint16(extended)), nil
	case 127:
		extended := make([]byte, 8)
		if _, err := io.ReadFull(reader, extended); err != nil {
			return 0, err
		}
		return int(binary.BigEndian.Uint64(extended)), nil
	default:
		return int(encoded), nil
	}
}
