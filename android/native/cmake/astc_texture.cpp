#include "astc_texture.h"

#include <astcenc.h>
#include <zlib.h>

#include <array>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <memory>
#include <new>
#include <unistd.h>

struct TmlAstcSpool
{
    FILE *file;
    long end = 0;

    explicit TmlAstcSpool(FILE *file) : file(file) {}
    ~TmlAstcSpool() { std::fclose(file); }
};

struct TmlAstcEncoder
{
    astcenc_context *context;
    char directory[1024];
    size_t cacheBytes = 0;
    std::shared_ptr<TmlAstcSpool> spool;
};

struct TmlAstcOriginal
{
    int width;
    int height;
    uLong compressedSize;
    uint8_t *zipped;
    std::shared_ptr<TmlAstcSpool> spool;
    long offset = 0;
};

namespace
{
constexpr int kBlock = 6;
constexpr size_t kCacheBudget = 384 * 1024 * 1024;
constexpr long kSpoolBudget = 384 * 1024 * 1024;
constexpr std::array<char, 4> kMagic = { 'T', 'A', '6', '1' };

bool matchesOriginal(FILE *file, const TmlAstcOriginal &original)
{
    // CRC32 is a filename lookup only. Exact comparison prevents collisions
    // from selecting another texture's ASTC blocks.
    std::array<uint8_t, 8192> chunk;
    for (size_t offset = 0; offset < original.compressedSize;)
    {
        size_t count = original.compressedSize - offset;
        if (count > chunk.size()) count = chunk.size();
        if (std::fread(chunk.data(), 1, count, file) != count ||
            std::memcmp(chunk.data(), original.zipped + offset, count) != 0) return false;
        offset += count;
    }
    return true;
}

bool loadBlocks(const char *path, const TmlAstcOriginal &original, uint8_t *blocks, size_t size)
{
    FILE *file = std::fopen(path, "rb");
    if (!file) return false;

    std::array<char, 4> magic;
    uint32_t checksum;
    bool valid = std::fread(magic.data(), 1, magic.size(), file) == magic.size() && magic == kMagic &&
        std::fread(&checksum, sizeof(checksum), 1, file) == 1 &&
        matchesOriginal(file, original) &&
        std::fread(blocks, 1, size, file) == size && std::fgetc(file) == EOF && !std::ferror(file) &&
        checksum == crc32_z(0, blocks, size);
    std::fclose(file);
    return valid;
}

void saveBlocks(TmlAstcEncoder &encoder, const char *path, const TmlAstcOriginal &original,
    const uint8_t *blocks, size_t size)
{
    size_t total = kMagic.size() + sizeof(uint32_t) + original.compressedSize + size;
    std::error_code error;
    auto previous = std::filesystem::file_size(path, error);
    size_t existing = error ? 0 : static_cast<size_t>(previous);
    const size_t otherFiles = encoder.cacheBytes - (existing < encoder.cacheBytes ? existing : encoder.cacheBytes);
    if (otherFiles >= kCacheBudget || total > kCacheBudget - otherFiles) return;

    // The game owns one device on one render thread. Publish complete files
    // atomically so a killed process leaves a usable cache on the next launch.
    char temporary[1152];
    int len = std::snprintf(temporary, sizeof(temporary), "%s.tmp", path);
    if (len < 0 || static_cast<size_t>(len) >= sizeof(temporary)) return;
    FILE *file = std::fopen(temporary, "wb");
    if (!file) return;
    uint32_t checksum = crc32_z(0, blocks, size);
    bool ok = std::fwrite(kMagic.data(), 1, kMagic.size(), file) == kMagic.size() &&
        std::fwrite(&checksum, sizeof(checksum), 1, file) == 1 &&
        std::fwrite(original.zipped, 1, original.compressedSize, file) == original.compressedSize &&
        std::fwrite(blocks, 1, size, file) == size;
    if (std::fclose(file) == 0 && ok && std::rename(temporary, path) == 0)
        encoder.cacheBytes = otherFiles + total;
    else
        std::remove(temporary);
}
}

TmlAstcEncoder *TmlAstc_CreateEncoder(const char *cacheDirectory, int originalsOnDisk)
{
    astcenc_config config;
    if (astcenc_config_init(ASTCENC_PRF_LDR, kBlock, kBlock, 1, ASTCENC_PRE_FASTEST, 0, &config) != ASTCENC_SUCCESS)
        return nullptr;
    auto *encoder = new (std::nothrow) TmlAstcEncoder{};
    if (!encoder) return nullptr;
    if (astcenc_context_alloc(&config, 1, &encoder->context, nullptr) != ASTCENC_SUCCESS)
    {
        delete encoder;
        return nullptr;
    }
    if (cacheDirectory && *cacheDirectory && std::strlen(cacheDirectory) < sizeof(encoder->directory))
    {
        std::error_code error;
        const std::filesystem::directory_iterator end;
        for (std::filesystem::directory_iterator entry(cacheDirectory, error); !error && entry != end; entry.increment(error))
        {
            if (entry->path().extension() != ".ta6") continue;
            std::error_code sizeError;
            auto size = entry->file_size(sizeError);
            if (!sizeError) encoder->cacheBytes += static_cast<size_t>(size);
        }
        if (!error) std::strcpy(encoder->directory, cacheDirectory);
    }
    if (originalsOnDisk && encoder->directory[0])
    {
        char path[1100];
        std::snprintf(path, sizeof(path), "%s/.originals-XXXXXX", encoder->directory);
        const int fd = mkstemp(path);
        if (fd >= 0)
        {
            // Open descriptors survive texture reloads and cache removal. The
            // anonymous file is reclaimed when the renderer and textures close.
            const bool unlinked = unlink(path) == 0;
            FILE *file = unlinked ? fdopen(fd, "w+b") : nullptr;
            if (file)
            {
                auto *spool = new (std::nothrow) TmlAstcSpool(file);
                if (spool) encoder->spool.reset(spool);
                else std::fclose(file);
            }
            else close(fd);
        }
    }
    return encoder;
}

void TmlAstc_DestroyEncoder(TmlAstcEncoder *encoder)
{
    if (!encoder) return;
    astcenc_context_free(encoder->context);
    delete encoder;
}

TmlAstcOriginal *TmlAstc_Encode(TmlAstcEncoder *encoder, int width, int height,
    const void *rgba, size_t rgbaSize, uint8_t **blocks, size_t *blockSize)
{
    *blocks = nullptr;
    *blockSize = 0;
    if (width <= 0 || height <= 0 || !rgba || static_cast<size_t>(width) * height != rgbaSize / 4 ||
        rgbaSize % 4 != 0 || rgbaSize > UINT32_MAX) return nullptr;
    size_t tileCount = ((static_cast<size_t>(width) + kBlock - 1) / kBlock) *
        ((static_cast<size_t>(height) + kBlock - 1) / kBlock);
    *blockSize = tileCount * 16;
    if (*blockSize + sizeof(TmlAstcOriginal) >= rgbaSize) return nullptr;

    auto *original = new (std::nothrow) TmlAstcOriginal{width, height, 0, nullptr, {}};
    if (!original) return nullptr;

    // Limit the lossless backup to bytes that can actually save RAM alongside
    // the GPU copy. This rule applies equally to small and large textures.
    original->compressedSize = rgbaSize - *blockSize - sizeof(TmlAstcOriginal);
    original->zipped = static_cast<uint8_t *>(std::malloc(original->compressedSize));
    if (!original->zipped ||
        compress2(original->zipped, &original->compressedSize, static_cast<const uint8_t *>(rgba), rgbaSize,
            Z_BEST_SPEED) != Z_OK)
    {
        TmlAstc_FreeOriginal(original);
        return nullptr;
    }

    auto *shrunk = static_cast<uint8_t *>(std::realloc(original->zipped, original->compressedSize));
    if (shrunk) original->zipped = shrunk;
    else
    {
        TmlAstc_FreeOriginal(original);
        return nullptr;
    }
    *blocks = static_cast<uint8_t *>(std::malloc(*blockSize));
    if (!*blocks)
    {
        TmlAstc_FreeOriginal(original);
        return nullptr;
    }

    char path[1100];
    bool cache = encoder->directory[0] != '\0';
    if (cache)
    {
        auto crc = static_cast<unsigned long>(crc32_z(0, static_cast<const uint8_t *>(rgba), rgbaSize));
        int len = std::snprintf(path, sizeof(path), "%s/%dx%d-%08lx.ta6", encoder->directory, width, height, crc);
        cache = len > 0 && static_cast<size_t>(len) < sizeof(path);
    }
    if (!cache || !loadBlocks(path, *original, *blocks, *blockSize))
    {
        void *planes[] = { const_cast<void *>(rgba) };
        astcenc_image image = { static_cast<unsigned>(width), static_cast<unsigned>(height), 1, ASTCENC_TYPE_U8, planes };
        const astcenc_swizzle swizzle = { ASTCENC_SWZ_R, ASTCENC_SWZ_G, ASTCENC_SWZ_B, ASTCENC_SWZ_A };
        astcenc_error result = astcenc_compress_image(encoder->context, &image, &swizzle, *blocks, *blockSize, 0);
        astcenc_compress_reset(encoder->context);
        if (result != ASTCENC_SUCCESS)
        {
            TmlAstc_FreeBlocks(*blocks);
            *blocks = nullptr;
            TmlAstc_FreeOriginal(original);
            return nullptr;
        }
        if (cache) saveBlocks(*encoder, path, *original, *blocks, *blockSize);
    }
    if (encoder->spool && original->compressedSize <= static_cast<uLong>(kSpoolBudget - encoder->spool->end))
    {
        auto &spool = *encoder->spool;
        std::clearerr(spool.file);
        if (std::fseek(spool.file, spool.end, SEEK_SET) == 0 &&
            std::fwrite(original->zipped, 1, original->compressedSize, spool.file) == original->compressedSize &&
            std::fflush(spool.file) == 0)
        {
            original->spool = encoder->spool;
            original->offset = spool.end;
            spool.end += original->compressedSize;
            std::free(original->zipped);
            original->zipped = nullptr;
        }
    }
    return original;
}

void TmlAstc_FreeOriginal(TmlAstcOriginal *original)
{
    if (!original) return;
    std::free(original->zipped);
    delete original;
}

void TmlAstc_FreeBlocks(uint8_t *blocks)
{
    std::free(blocks);
}

int TmlAstc_Read(const TmlAstcOriginal *original, int x, int y, int width, int height,
    void *destination, size_t destinationSize)
{
    if (x < 0 || y < 0 || width <= 0 || height <= 0 || x > original->width || y > original->height ||
        width > original->width - x || height > original->height - y ||
        static_cast<size_t>(width) * height > destinationSize / 4) return 0;

    std::unique_ptr<uint8_t[]> stored;
    uint8_t *zipped = original->zipped;
    if (original->spool)
    {
        stored.reset(new (std::nothrow) uint8_t[original->compressedSize]);
        FILE *file = original->spool->file;
        std::clearerr(file);
        if (!stored || std::fseek(file, original->offset, SEEK_SET) != 0 ||
            std::fread(stored.get(), 1, original->compressedSize, file) != original->compressedSize)
            return 0;
        zipped = stored.get();
    }

    uLongf count = static_cast<size_t>(original->width) * original->height * 4;
    if (width == original->width && height == original->height)
        return uncompress(static_cast<uint8_t *>(destination), &count, zipped, original->compressedSize) == Z_OK;

    // Stream through an original row at a time to keep partial reads bounded.
    auto *row = static_cast<uint8_t *>(std::malloc(static_cast<size_t>(original->width) * 4));
    if (!row) return 0;
    z_stream stream{};
    stream.next_in = zipped;
    stream.avail_in = original->compressedSize;
    bool ok = inflateInit(&stream) == Z_OK;
    if (ok)
    {
        auto *target = static_cast<uint8_t *>(destination);
        int stride = original->width * 4;
        for (int pos = 0; pos < y + height; ++pos)
        {
            stream.next_out = row;
            stream.avail_out = stride;
            int status = inflate(&stream, Z_NO_FLUSH);
            if ((status != Z_OK && status != Z_STREAM_END) || stream.avail_out != 0)
            {
                ok = false;
                break;
            }
            if (pos >= y)
                std::memcpy(target + static_cast<size_t>(pos - y) * width * 4, row + x * 4, width * 4);
        }
        inflateEnd(&stream);
    }
    std::free(row);
    return ok;
}
