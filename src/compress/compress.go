package compress

import (
	"bytes"
	"compress/flate"
	"errors"
	"fmt"
	"io"
	"sync"

	log "github.com/schollz/croc/v11/src/logger"
)

// ErrDecompressedSizeExceeded indicates that decompressed data exceeded the
// caller-provided output limit.
var ErrDecompressedSizeExceeded = errors.New("decompressed data exceeds maximum size")

type resettableReadCloser interface {
	io.ReadCloser
	flate.Resetter
}

// Flate levels, re-exported so callers do not need to import compress/flate
// just to name a level.
const (
	LevelHuffmanOnly        = flate.HuffmanOnly
	LevelNoCompression      = flate.NoCompression
	LevelBestSpeed          = flate.BestSpeed
	LevelBestCompression    = flate.BestCompression
	LevelDefaultCompression = flate.DefaultCompression
)

// NormalizeLevel maps the unset value (0) and out-of-range levels to
// HuffmanOnly, croc's historical default. The flate NoCompression level (0)
// therefore cannot be selected through a level option; callers that want no
// compression should skip compression entirely instead.
func NormalizeLevel(level int) int {
	if level == 0 || level < flate.HuffmanOnly || level > flate.BestCompression {
		return flate.HuffmanOnly
	}
	return level
}

var levelWriterPools = func() []*sync.Pool {
	pools := make([]*sync.Pool, 0, 12)
	for level := flate.HuffmanOnly; level <= flate.BestCompression; level++ {
		level := level
		pools = append(pools, &sync.Pool{
			New: func() any {
				writer, err := flate.NewWriter(io.Discard, level)
				if err != nil {
					panic(err)
				}
				return writer
			},
		})
	}
	return pools
}()

func levelWriterPool(level int) *sync.Pool {
	return levelWriterPools[NormalizeLevel(level)-flate.HuffmanOnly]
}

var readerPool = sync.Pool{
	New: func() any {
		return flate.NewReader(bytes.NewReader(nil)).(resettableReadCloser)
	},
}

// CompressWithOption returns compressed data using the specified level
func CompressWithOption(src []byte, level int) []byte {
	compressedData := new(bytes.Buffer)
	compress(src, compressedData, level)
	return compressedData.Bytes()
}

// Compress returns a compressed byte slice.
func Compress(src []byte) []byte {
	return CompressTo(nil, src)
}

// CompressTo compresses src while reusing dst's backing array when possible.
// It uses the historical croc default level (HuffmanOnly).
func CompressTo(dst, src []byte) []byte {
	return CompressToLevel(dst, src, flate.HuffmanOnly)
}

// CompressToLevel compresses src at the given flate level (see
// NormalizeLevel for unset/invalid values) while reusing dst's backing
// array when possible. The output is a standard flate stream: any receiver
// can decompress it regardless of the level chosen by the sender.
func CompressToLevel(dst, src []byte, level int) []byte {
	pool := levelWriterPool(level)
	compressedData := bytes.NewBuffer(dst[:0])
	if cap(dst) < len(src) {
		compressedData.Grow(len(src) - cap(dst))
	}
	compressor := pool.Get().(*flate.Writer)
	compressor.Reset(compressedData)
	if _, err := compressor.Write(src); err != nil {
		log.Debugf("error writing data: %v", err)
	}
	if err := compressor.Close(); err != nil {
		log.Debugf("error closing compressor: %v", err)
	}
	compressor.Reset(io.Discard)
	pool.Put(compressor)
	return compressedData.Bytes()
}

// Decompress returns a decompressed byte slice no larger than maxOutputSize.
func Decompress(src []byte, maxOutputSize int64) ([]byte, error) {
	return DecompressTo(nil, src, maxOutputSize)
}

// DecompressTo decompresses src while reusing dst's backing array when
// possible. The returned data is always bounded by maxOutputSize.
func DecompressTo(dst, src []byte, maxOutputSize int64) ([]byte, error) {
	if maxOutputSize < 0 {
		return nil, fmt.Errorf("maximum decompressed size must be non-negative: %d", maxOutputSize)
	}

	decompressedData := bytes.NewBuffer(dst[:0])
	if err := decompress(bytes.NewReader(src), decompressedData, maxOutputSize); err != nil {
		return nil, err
	}
	return decompressedData.Bytes(), nil
}

// compress uses flate to compress a byte slice to a corresponding level
func compress(src []byte, dest io.Writer, level int) {
	compressor, err := flate.NewWriter(dest, level)
	if err != nil {
		log.Debugf("error level data: %v", err)
		return
	}
	if _, err := compressor.Write(src); err != nil {
		log.Debugf("error writing data: %v", err)
	}
	compressor.Close()
}

// decompress uses flate to decompress an io.Reader while bounding the number
// of bytes written to dest.
func decompress(src io.Reader, dest io.Writer, maxOutputSize int64) (err error) {
	decompressor := readerPool.Get().(resettableReadCloser)
	if err := decompressor.Reset(src, nil); err != nil {
		readerPool.Put(decompressor)
		return fmt.Errorf("reset decompressor: %w", err)
	}
	defer func() {
		if closeErr := decompressor.Close(); closeErr != nil {
			err = errors.Join(err, fmt.Errorf("close decompressor: %w", closeErr))
		}
		// Avoid retaining the caller's compressed byte slice while pooled.
		if resetErr := decompressor.Reset(bytes.NewReader(nil), nil); resetErr == nil {
			readerPool.Put(decompressor)
		}
	}()

	limited := &io.LimitedReader{R: decompressor, N: maxOutputSize}
	if _, err := io.Copy(dest, limited); err != nil {
		return fmt.Errorf("decompress data: %w", err)
	}

	// Probe the decompressor without writing another byte to distinguish output
	// that exactly matched the limit from output that would exceed it.
	var probe [1]byte
	n, readErr := io.ReadFull(decompressor, probe[:])
	if n > 0 {
		return ErrDecompressedSizeExceeded
	}
	if readErr != nil && !errors.Is(readErr, io.EOF) {
		return fmt.Errorf("decompress data: %w", readErr)
	}
	return nil
}
