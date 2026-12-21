// Clean-room TGA (Truevision) image header inspector and RGBA8 decoder for
// Warband and DLC textures shipped as .tga (e.g. chr_win_shadow.tga,
// shadow_default.tga, sun_bloom.tga in Napoleonic Wars).
//
// Port infrastructure: no retail evidence or VA citations. Every input read is
// bounds-checked against the input byte span and no exceptions escape.

#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <span>
#include <string>
#include <vector>

namespace wse::asset {

inline constexpr std::uint32_t kTgaMaxDimension = 16384U;

struct TgaImageInfo {
    std::uint32_t width = 0;
    std::uint32_t height = 0;
    std::uint8_t bpp = 0;
    std::uint8_t image_type = 0;
    bool has_alpha = false;
    bool top_down = false;
    bool right_to_left = false;
};

namespace tga_detail {

inline bool fail(std::string* error, const char* message) noexcept {
    if (error != nullptr) {
        try {
            *error = message;
        } catch (...) {
            // Keep no-throw guarantee on error reporting.
        }
    }
    return false;
}

[[nodiscard]] inline std::uint16_t read_u16_le(std::span<const std::uint8_t> bytes,
                                               std::size_t offset) noexcept {
    return static_cast<std::uint16_t>(bytes[offset]) |
           static_cast<std::uint16_t>(static_cast<std::uint16_t>(bytes[offset + 1U]) << 8U);
}

[[nodiscard]] inline std::array<std::uint8_t, 4> decode_pixel(const std::uint8_t* src,
                                                              bool is_grayscale,
                                                              std::uint8_t bpp,
                                                              bool has_alpha) noexcept {
    if (is_grayscale) {
        if (bpp == 16U) {
            return {src[0], src[0], src[0], src[1]};
        }
        return {src[0], src[0], src[0], 255U};
    }
    if (bpp == 32U) {
        // TGA stores true-color pixels in BGRA byte order.
        return {src[2], src[1], src[0], src[3]};
    }
    if (bpp == 24U) {
        return {src[2], src[1], src[0], 255U};
    }
    // 16-bit A1R5G5B5 little-endian.
    const std::uint16_t px = static_cast<std::uint16_t>(src[0]) |
                             static_cast<std::uint16_t>(static_cast<std::uint16_t>(src[1]) << 8U);
    const std::uint8_t r5 = static_cast<std::uint8_t>((px >> 10U) & 0x1FU);
    const std::uint8_t g5 = static_cast<std::uint8_t>((px >> 5U) & 0x1FU);
    const std::uint8_t b5 = static_cast<std::uint8_t>(px & 0x1FU);
    const std::uint8_t r = static_cast<std::uint8_t>((r5 << 3U) | (r5 >> 2U));
    const std::uint8_t g = static_cast<std::uint8_t>((g5 << 3U) | (g5 >> 2U));
    const std::uint8_t b = static_cast<std::uint8_t>((b5 << 3U) | (b5 >> 2U));
    const std::uint8_t a = has_alpha ? (((px & 0x8000U) != 0U) ? 255U : 0U) : 255U;
    return {r, g, b, a};
}

}  // namespace tga_detail

// Validates and parses an 18-byte TGA header (uncompressed types 2/3 and RLE
// types 10/11). Rejects color-mapped images, reserved descriptor bits, invalid
// bit depths, and truncated uncompressed payloads.
[[nodiscard]] inline bool peek_tga_header(std::span<const std::uint8_t> bytes,
                                          TgaImageInfo& out,
                                          std::string* error = nullptr) noexcept {
    out = TgaImageInfo{};
    if (error != nullptr) {
        try {
            error->clear();
        } catch (...) {
            // Keep no-throw guarantee.
        }
    }

    constexpr std::size_t kHeaderSize = 18U;
    if (bytes.size() < kHeaderSize) {
        return tga_detail::fail(error, "TGA data too short for header");
    }

    const std::uint8_t id_len = bytes[0];
    const std::uint8_t cmap_type = bytes[1];
    const std::uint8_t img_type = bytes[2];
    if (cmap_type != 0U) {
        return tga_detail::fail(error, "color-mapped TGA is not supported");
    }

    const bool is_truecolor = (img_type == 2U || img_type == 10U);
    const bool is_grayscale = (img_type == 3U || img_type == 11U);
    if (!is_truecolor && !is_grayscale) {
        return tga_detail::fail(error, "unsupported TGA image type");
    }

    const std::uint32_t width = tga_detail::read_u16_le(bytes, 12U);
    const std::uint32_t height = tga_detail::read_u16_le(bytes, 14U);
    if (width == 0U || width > kTgaMaxDimension || height == 0U || height > kTgaMaxDimension) {
        return tga_detail::fail(error, "invalid TGA dimensions");
    }

    const std::uint8_t bpp = bytes[16];
    const std::uint8_t desc = bytes[17];
    if ((desc & 0xC0U) != 0U) {
        return tga_detail::fail(error, "unsupported TGA descriptor flags");
    }

    if (is_truecolor) {
        if (bpp != 16U && bpp != 24U && bpp != 32U) {
            return tga_detail::fail(error, "unsupported true-color TGA bit depth");
        }
    } else {
        if (bpp != 8U && bpp != 16U) {
            return tga_detail::fail(error, "unsupported grayscale TGA bit depth");
        }
    }

    const std::size_t pixel_offset = kHeaderSize + static_cast<std::size_t>(id_len);
    if (pixel_offset >= bytes.size()) {
        return tga_detail::fail(error, "truncated TGA image ID or pixel payload");
    }

    const bool is_rle = (img_type == 10U || img_type == 11U);
    if (!is_rle) {
        const std::uint64_t bytes_per_px = static_cast<std::uint64_t>(bpp / 8U);
        const std::uint64_t required = static_cast<std::uint64_t>(width) * height * bytes_per_px;
        const std::uint64_t available = static_cast<std::uint64_t>(bytes.size() - pixel_offset);
        if (required > available) {
            return tga_detail::fail(error, "truncated uncompressed TGA pixel data");
        }
    }

    const std::uint8_t alpha_bits = static_cast<std::uint8_t>(desc & 0x0FU);
    out.width = width;
    out.height = height;
    out.bpp = bpp;
    out.image_type = img_type;
    out.has_alpha = (is_truecolor && bpp == 32U) ||
                    (is_truecolor && bpp == 16U && alpha_bits > 0U) ||
                    (is_grayscale && bpp == 16U);
    out.top_down = (desc & 0x20U) != 0U;
    out.right_to_left = (desc & 0x10U) != 0U;
    return true;
}

// Decodes uncompressed (types 2, 3) and RLE-compressed (types 10, 11) TGA
// images into top-down, left-to-right tightly packed RGBA8 bytes.
[[nodiscard]] inline bool decode_tga_rgba8(std::span<const std::uint8_t> bytes,
                                           std::uint32_t& width_out,
                                           std::uint32_t& height_out,
                                           std::vector<std::uint8_t>& rgba_out,
                                           bool* has_alpha_out = nullptr,
                                           std::string* error = nullptr) {
    width_out = 0U;
    height_out = 0U;
    rgba_out.clear();
    if (has_alpha_out != nullptr) *has_alpha_out = false;

    TgaImageInfo info{};
    if (!peek_tga_header(bytes, info, error)) {
        return false;
    }

    const std::uint32_t w = info.width;
    const std::uint32_t h = info.height;
    const std::uint64_t total_pixels = static_cast<std::uint64_t>(w) * h;
    const std::uint64_t out_bytes = total_pixels * 4ULL;

    try {
        rgba_out.resize(static_cast<std::size_t>(out_bytes));
    } catch (...) {
        rgba_out.clear();
        return tga_detail::fail(error, "failed to allocate decoded TGA buffer");
    }

    const std::size_t bpp_bytes = static_cast<std::size_t>(info.bpp / 8U);
    const bool is_grayscale = (info.image_type == 3U || info.image_type == 11U);
    const bool is_rle = (info.image_type == 10U || info.image_type == 11U);
    std::size_t pos = 18U + static_cast<std::size_t>(bytes[0]);
    std::uint8_t* const dst = rgba_out.data();

    if (!is_rle) {
        for (std::uint32_t sy = 0U; sy < h; ++sy) {
            const std::uint32_t dy = info.top_down ? sy : (h - 1U - sy);
            std::uint8_t* const row = dst + static_cast<std::size_t>(dy) * w * 4U;
            for (std::uint32_t sx = 0U; sx < w; ++sx) {
                const std::uint32_t dx = info.right_to_left ? (w - 1U - sx) : sx;
                const auto px = tga_detail::decode_pixel(bytes.data() + pos, is_grayscale,
                                                         info.bpp, info.has_alpha);
                pos += bpp_bytes;
                std::uint8_t* const p = row + static_cast<std::size_t>(dx) * 4U;
                p[0] = px[0];
                p[1] = px[1];
                p[2] = px[2];
                p[3] = px[3];
            }
        }
    } else {
        std::uint64_t written = 0ULL;
        std::uint32_t sx = 0U;
        std::uint32_t sy = 0U;
        auto emit_pixel = [&](const std::array<std::uint8_t, 4>& px) noexcept {
            const std::uint32_t dx = info.right_to_left ? (w - 1U - sx) : sx;
            const std::uint32_t dy = info.top_down ? sy : (h - 1U - sy);
            std::uint8_t* const p = dst + (static_cast<std::size_t>(dy) * w + dx) * 4U;
            p[0] = px[0];
            p[1] = px[1];
            p[2] = px[2];
            p[3] = px[3];
            ++sx;
            if (sx == w) {
                sx = 0U;
                ++sy;
            }
        };
        while (written < total_pixels) {
            if (pos >= bytes.size()) {
                rgba_out.clear();
                return tga_detail::fail(error, "truncated TGA RLE stream");
            }
            const std::uint8_t header = bytes[pos++];
            const std::uint32_t count = static_cast<std::uint32_t>(header & 0x7FU) + 1U;
            if (static_cast<std::uint64_t>(count) > total_pixels - written) {
                rgba_out.clear();
                return tga_detail::fail(error, "TGA RLE packet exceeds image dimensions");
            }
            if ((header & 0x80U) != 0U) {
                if (bpp_bytes > bytes.size() - pos) {
                    rgba_out.clear();
                    return tga_detail::fail(error, "truncated TGA RLE run pixel");
                }
                const auto px = tga_detail::decode_pixel(bytes.data() + pos, is_grayscale,
                                                         info.bpp, info.has_alpha);
                pos += bpp_bytes;
                for (std::uint32_t i = 0U; i < count; ++i) {
                    emit_pixel(px);
                }
            } else {
                const std::size_t raw_bytes = static_cast<std::size_t>(count) * bpp_bytes;
                if (raw_bytes > bytes.size() - pos) {
                    rgba_out.clear();
                    return tga_detail::fail(error, "truncated TGA RLE raw packet");
                }
                for (std::uint32_t i = 0U; i < count; ++i) {
                    const auto px = tga_detail::decode_pixel(bytes.data() + pos, is_grayscale,
                                                             info.bpp, info.has_alpha);
                    pos += bpp_bytes;
                    emit_pixel(px);
                }
            }
            written += count;
        }
    }

    width_out = w;
    height_out = h;
    if (has_alpha_out != nullptr) *has_alpha_out = info.has_alpha;
    return true;
}

}  // namespace wse::asset
