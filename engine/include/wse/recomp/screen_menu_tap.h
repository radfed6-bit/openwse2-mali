// Universal On-Screen Menu Item Tap Parser & Hit-Testing
// (Warband / WSE2 Battle Orders, Custom Server B-Menus, Polls & Presentations).
//
// Converts live visible `rglWidget` text overlays and native order labels into normalized
// screen-space hit-test rectangles bound to their DirectInput key codes (`0`..`9`, `F1`..`F12`,
// `Numpad 0`..`9`, `Esc`, `Backspace`, etc.) so players can tap any menu item directly on screen
// even when the mouse cursor is hidden (`prsntf_read_only` HUD menus & battle orders).
//
// Clean-room, header-only, standalone-compilable.

#pragma once

#include <algorithm>
#include <cctype>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <string>
#include <string_view>
#include <vector>

namespace wse::recomp::shim {

// DirectInput scan code constants mirrored locally so this header stays standalone-compilable.
namespace menu_dik {
inline constexpr std::uint8_t kEscape = 0x01U;
inline constexpr std::uint8_t k1 = 0x02U;
inline constexpr std::uint8_t k2 = 0x03U;
inline constexpr std::uint8_t k3 = 0x04U;
inline constexpr std::uint8_t k4 = 0x05U;
inline constexpr std::uint8_t k5 = 0x06U;
inline constexpr std::uint8_t k6 = 0x07U;
inline constexpr std::uint8_t k7 = 0x08U;
inline constexpr std::uint8_t k8 = 0x09U;
inline constexpr std::uint8_t k9 = 0x0AU;
inline constexpr std::uint8_t k0 = 0x0BU;
inline constexpr std::uint8_t kBackspace = 0x0EU;
inline constexpr std::uint8_t kTab = 0x0FU;
inline constexpr std::uint8_t kReturn = 0x1CU;
inline constexpr std::uint8_t kSpace = 0x39U;
inline constexpr std::uint8_t kF1 = 0x3BU;
inline constexpr std::uint8_t kF2 = 0x3CU;
inline constexpr std::uint8_t kF3 = 0x3DU;
inline constexpr std::uint8_t kF4 = 0x3EU;
inline constexpr std::uint8_t kF5 = 0x3FU;
inline constexpr std::uint8_t kF6 = 0x40U;
inline constexpr std::uint8_t kF7 = 0x41U;
inline constexpr std::uint8_t kF8 = 0x42U;
inline constexpr std::uint8_t kF9 = 0x43U;
inline constexpr std::uint8_t kF10 = 0x44U;
inline constexpr std::uint8_t kNumpad7 = 0x47U;
inline constexpr std::uint8_t kNumpad8 = 0x48U;
inline constexpr std::uint8_t kNumpad9 = 0x49U;
inline constexpr std::uint8_t kNumpad4 = 0x4BU;
inline constexpr std::uint8_t kNumpad5 = 0x4CU;
inline constexpr std::uint8_t kNumpad6 = 0x4DU;
inline constexpr std::uint8_t kNumpad1 = 0x4FU;
inline constexpr std::uint8_t kNumpad2 = 0x50U;
inline constexpr std::uint8_t kNumpad3 = 0x51U;
inline constexpr std::uint8_t kNumpad0 = 0x52U;
inline constexpr std::uint8_t kF11 = 0x57U;
inline constexpr std::uint8_t kF12 = 0x58U;

[[nodiscard]] inline std::uint8_t digit_to_dik(int digit) noexcept {
    if (digit == 0) return k0;
    if (digit >= 1 && digit <= 9) return static_cast<std::uint8_t>(k1 + (digit - 1));
    return 0U;
}

[[nodiscard]] inline std::uint8_t numpad_to_dik(int digit) noexcept {
    switch (digit) {
    case 0: return kNumpad0;
    case 1: return kNumpad1;
    case 2: return kNumpad2;
    case 3: return kNumpad3;
    case 4: return kNumpad4;
    case 5: return kNumpad5;
    case 6: return kNumpad6;
    case 7: return kNumpad7;
    case 8: return kNumpad8;
    case 9: return kNumpad9;
    default: return 0U;
    }
}

[[nodiscard]] inline std::uint8_t fn_to_dik(int fn_num) noexcept {
    if (fn_num >= 1 && fn_num <= 10) return static_cast<std::uint8_t>(kF1 + (fn_num - 1));
    if (fn_num == 11) return kF11;
    if (fn_num == 12) return kF12;
    return 0U;
}
}  // namespace menu_dik

// Selection format for on-screen battle/order/custom B-menus:
//   0 = direct  (original direct tap on Warband menu rows)
//   1 = panel   (large native mobile list card with scroll, flip & collapse)
//   2 = preview (hold-and-slide near menu with magnetic snap & top preview banner)
//   3 = radial  (large native radial wedge wheel with pagination & swipe/tap select)
namespace menu_selection_mode {
inline constexpr std::uint8_t kDirect = 0U;
inline constexpr std::uint8_t kPanel = 1U;
inline constexpr std::uint8_t kPreview = 2U;
inline constexpr std::uint8_t kRadial = 3U;
}  // namespace menu_selection_mode

// A single live tappable menu item projected into normalized top-down screen space [0..1]x[0..1].
struct ScreenMenuItem {
    float nx0 = 0.0F;
    float ny0 = 0.0F;
    float nx1 = 0.0F;
    float ny1 = 0.0F;
    std::uint8_t dik_code = 0U;
    bool from_native_order = false;
    bool from_read_only_pres = false;
    bool is_clickable_widget = false;
    std::string key_badge;  // Short uppercase ASCII badge ("1", "F1", "0", "ESC")
    std::string label;      // Clean UTF-8 option text ("Heal Self", "Movement Orders", "Accept")
};

// Live scrub/magnifier focus state for MenuSelectionMode::kPreview (mode 2).
struct ActiveMenuPreview {
    bool active = false;
    bool canceled = false;
    int index = -1;
    int total = 0;
    std::uint8_t dik_code = 0U;
    std::string key_badge;
    std::string label;
};

// Normalizes a raw Warband `rglString` into valid UTF-8: valid UTF-8 sequences pass through intact,
// while invalid high-bit bytes (0x80..0xFF) are decoded as Windows-1251 (CP1251) so Russian
// Warband / Napoleonic Wars servers never display garbled text in native Android overlays.
[[nodiscard]] inline std::string normalize_warband_utf8(std::string_view raw) {
    auto append_utf8 = [](std::string& dst, std::uint32_t cp) {
        if (cp < 0x80U) {
            dst.push_back(static_cast<char>(cp));
        } else if (cp < 0x800U) {
            dst.push_back(static_cast<char>(0xC0U | (cp >> 6)));
            dst.push_back(static_cast<char>(0x80U | (cp & 0x3FU)));
        } else {
            dst.push_back(static_cast<char>(0xE0U | (cp >> 12)));
            dst.push_back(static_cast<char>(0x80U | ((cp >> 6) & 0x3FU)));
            dst.push_back(static_cast<char>(0x80U | (cp & 0x3FU)));
        }
    };
    auto cp1251_to_unicode = [](std::uint8_t b) -> std::uint32_t {
        if (b >= 0xC0U) return 0x0410U + static_cast<std::uint32_t>(b - 0xC0U);  // А..Я, а..я
        switch (b) {
        case 0xA8U: return 0x0401U;  // Ё
        case 0xB8U: return 0x0451U;  // ё
        case 0xAAU: return 0x0404U;  // Є
        case 0xBAU: return 0x0454U;  // є
        case 0xAFU: return 0x0407U;  // Ї
        case 0xBFU: return 0x0457U;  // ї
        case 0xB2U: return 0x0406U;  // І
        case 0xB3U: return 0x0456U;  // і
        case 0xA1U: return 0x040EU;  // Ў
        case 0xA2U: return 0x045EU;  // ў
        case 0x85U: return 0x2026U;  // …
        case 0x93U: return 0x201CU;  // “
        case 0x94U: return 0x201DU;  // ”
        case 0x96U: return 0x2013U;  // –
        case 0x97U: return 0x2014U;  // —
        case 0xABU: return 0x00ABU;  // «
        case 0xBBU: return 0x00BBU;  // »
        case 0xB9U: return 0x2116U;  // №
        default: return static_cast<std::uint32_t>(b);
        }
    };

    bool valid_utf8 = true;
    for (std::size_t i = 0U; i < raw.size();) {
        const auto c = static_cast<std::uint8_t>(raw[i]);
        if (c < 0x80U) {
            ++i;
        } else if ((c & 0xE0U) == 0xC0U && i + 1U < raw.size() &&
                   (static_cast<std::uint8_t>(raw[i + 1U]) & 0xC0U) == 0x80U && c >= 0xC2U) {
            i += 2U;
        } else if ((c & 0xF0U) == 0xE0U && i + 2U < raw.size() &&
                   (static_cast<std::uint8_t>(raw[i + 1U]) & 0xC0U) == 0x80U &&
                   (static_cast<std::uint8_t>(raw[i + 2U]) & 0xC0U) == 0x80U) {
            i += 3U;
        } else if ((c & 0xF8U) == 0xF0U && i + 3U < raw.size() &&
                   (static_cast<std::uint8_t>(raw[i + 1U]) & 0xC0U) == 0x80U &&
                   (static_cast<std::uint8_t>(raw[i + 2U]) & 0xC0U) == 0x80U &&
                   (static_cast<std::uint8_t>(raw[i + 3U]) & 0xC0U) == 0x80U) {
            i += 4U;
        } else {
            valid_utf8 = false;
            break;
        }
    }
    if (valid_utf8) return std::string(raw);

    std::string out;
    out.reserve(raw.size() * 2U);
    for (std::size_t i = 0U; i < raw.size(); ++i) {
        const auto c = static_cast<std::uint8_t>(raw[i]);
        if (c < 0x80U) {
            out.push_back(static_cast<char>(c));
        } else {
            append_utf8(out, cp1251_to_unicode(c));
        }
    }
    return out;
}

// Reads `sizeof(mbAgent)` directly from `mbMission::getAgent`'s x86-64 code:
//   `imul rax, rax, imm32` (`48 69 c0 <imm32>`).
// Returns 0x9620 on WSE2 1.1.5.6 and 0x9640 on WSE2 1.1.5.8, or `fallback` if absent.
[[nodiscard]] inline std::uint32_t agent_stride_from_code(const std::uint8_t* code,
                                                          std::size_t n,
                                                          std::uint32_t fallback = 0x9620U) noexcept {
    if (code == nullptr || n < 7U) return fallback;
    const std::size_t lim = std::min<std::size_t>(n, 64U);
    for (std::size_t i = 0U; i + 7U <= lim; ++i) {
        if (code[i] == 0x48U && code[i + 1U] == 0x69U && code[i + 2U] == 0xC0U) {
            std::uint32_t stride = 0U;
            std::memcpy(&stride, code + i + 3U, sizeof(stride));
            if (stride >= 0x4000U && stride <= 0x20000U && (stride & 0xFU) == 0U) {
                return stride;
            }
        }
    }
    return fallback;
}

// Reads `rglWidget::m_text` offset directly from `rglWidget::setText`'s x86-64 code:
//   `add rcx, imm32` (`48 81 c1 <imm32>`).
// Returns 0x1e0 on WSE2 1.1.5.8, or `fallback` if absent.
[[nodiscard]] inline std::uint32_t widget_text_offset_from_code(const std::uint8_t* code,
                                                                std::size_t n,
                                                                std::uint32_t fallback = 0x1e0U) noexcept {
    if (code == nullptr || n < 7U) return fallback;
    const std::size_t lim = std::min<std::size_t>(n, 128U);
    for (std::size_t i = 0U; i + 7U <= lim; ++i) {
        if (code[i] == 0x48U && code[i + 1U] == 0x81U && code[i + 2U] == 0xC1U) {
            std::uint32_t off = 0U;
            std::memcpy(&off, code + i + 3U, sizeof(off));
            if (off >= 0x180U && off <= 0x260U && (off & 7U) == 0U) {
                return off;
            }
        }
    }
    return fallback;
}

namespace screen_menu_detail {

inline bool is_ascii_space(char c) noexcept {
    return c == ' ' || c == '\t' || c == '\r' || c == '\n';
}

inline char ascii_upper(char c) noexcept {
    return (c >= 'a' && c <= 'z') ? static_cast<char>(c - 'a' + 'A') : c;
}

inline bool is_ascii_digit(char c) noexcept {
    return c >= '0' && c <= '9';
}

inline bool is_ascii_alpha(char c) noexcept {
    return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
}

// True for ASCII letters or non-ASCII UTF-8 lead bytes (e.g. Cyrillic option labels).
inline bool is_label_letter(unsigned char c) noexcept {
    return is_ascii_alpha(static_cast<char>(c)) || c >= 0x80U;
}

inline bool starts_with_ci(std::string_view s, std::string_view prefix) noexcept {
    if (s.size() < prefix.size()) return false;
    for (std::size_t i = 0U; i < prefix.size(); ++i) {
        if (ascii_upper(s[i]) != ascii_upper(prefix[i])) return false;
    }
    return true;
}

inline std::string_view ltrim(std::string_view s) noexcept {
    while (!s.empty() && is_ascii_space(s.front())) s.remove_prefix(1U);
    return s;
}

inline std::string_view rtrim(std::string_view s) noexcept {
    while (!s.empty() && is_ascii_space(s.back())) s.remove_suffix(1U);
    return s;
}

inline std::string_view trim(std::string_view s) noexcept {
    return rtrim(ltrim(s));
}

// Strips Warband's optional leading `{!}` / `{@...}` non-display markers.
inline std::string_view strip_warband_prefix_tags(std::string_view s) noexcept {
    s = ltrim(s);
    while (s.size() >= 3U && s[0] == '{') {
        const std::size_t close = s.find('}');
        if (close == std::string_view::npos || close > 12U) break;
        const std::string_view inside = s.substr(1U, close - 1U);
        if (inside == "!" || (!inside.empty() && inside[0] == '@')) {
            s.remove_prefix(close + 1U);
            s = ltrim(s);
        } else {
            break;
        }
    }
    return s;
}

// Counts UTF-8 codepoints for horizontal width estimation.
inline std::size_t count_utf8_chars(std::string_view s) noexcept {
    std::size_t n = 0U;
    for (const char ch : s) {
        const auto b = static_cast<unsigned char>(ch);
        if ((b & 0xC0U) != 0x80U) ++n;
    }
    return n;
}

// Consumes UTF-8 em-dash (E2 80 94) or en-dash (E2 80 93) at `pos`.
inline std::size_t match_utf8_dash(std::string_view s, std::size_t pos) noexcept {
    if (pos + 3U <= s.size() &&
        static_cast<unsigned char>(s[pos]) == 0xE2U &&
        static_cast<unsigned char>(s[pos + 1U]) == 0x80U &&
        (static_cast<unsigned char>(s[pos + 2U]) == 0x93U ||
         static_cast<unsigned char>(s[pos + 2U]) == 0x94U)) {
        return 3U;
    }
    return 0U;
}

// Checks whether a non-empty descriptive option label appears after a delimiter.
// Rejects pure numeric pairs like "1:30" (clock) or "3 - 2" (team score).
inline bool has_valid_option_label(std::string_view rest, char delim_char) noexcept {
    rest = ltrim(rest);
    if (rest.empty()) return false;
    // Reject clock/score patterns where a digit immediately follows ':' or '-' or '/'.
    if ((delim_char == ':' || delim_char == '/' || delim_char == '-') && is_ascii_digit(rest.front())) {
        // Allow labels that contain letters after a short number (e.g. "- 1st Guard", "- 2 Rows"),
        // but reject pure scores/times like "1:30", "3 - 2", "12 / 24".
        bool has_letter = false;
        for (const char ch : rest) {
            if (is_label_letter(static_cast<unsigned char>(ch))) {
                has_letter = true;
                break;
            }
        }
        return has_letter;
    }
    // Require at least one letter or recognized punctuation/symbol (never bare punctuation).
    for (const char ch : rest) {
        if (is_label_letter(static_cast<unsigned char>(ch))) return true;
    }
    return false;
}

struct ParsedHotkey {
    std::uint8_t dik = 0U;
    std::string badge;
    std::string label;
    std::size_t consumed_end = 0U;
};

// Matches a key token at `s[pos..]`: F1..F12, NUM0..NUM9, single digit 0..9, ESC, BACKSPACE, TAB.
inline bool match_key_token(std::string_view s, std::size_t pos, ParsedHotkey& out) {
    if (pos >= s.size()) return false;
    const std::string_view tail = s.substr(pos);

    // 1. F1 .. F12 (check 2-digit F10..F12 before 1-digit F1..F9)
    if (tail.size() >= 2U && ascii_upper(tail[0]) == 'F' && is_ascii_digit(tail[1])) {
        int fn = tail[1] - '0';
        std::size_t len = 2U;
        if (tail.size() >= 3U && is_ascii_digit(tail[2])) {
            const int fn2 = fn * 10 + (tail[2] - '0');
            if (fn2 >= 10 && fn2 <= 12) {
                fn = fn2;
                len = 3U;
            } else {
                return false;  // e.g. F15 is invalid
            }
        }
        if (fn < 1 || fn > 12) return false;
        // Must not be part of an identifier like "F1A"
        if (pos + len < s.size() && (is_ascii_alpha(s[pos + len]) || is_ascii_digit(s[pos + len]))) {
            return false;
        }
        out.dik = menu_dik::fn_to_dik(fn);
        out.badge = "F" + std::to_string(fn);
        out.consumed_end = pos + len;
        return out.dik != 0U;
    }

    // 2. NUMPAD0..9 / NUM0..9 / NP0..9 (optional space between NUMPAD and digit)
    for (std::string_view pfx : {"NUMPAD", "NUM", "NP"}) {
        if (starts_with_ci(tail, pfx)) {
            std::size_t q = pfx.size();
            if (q < tail.size() && (tail[q] == ' ' || tail[q] == '_')) ++q;
            if (q < tail.size() && is_ascii_digit(tail[q])) {
                if (q + 1U < tail.size() && is_ascii_digit(tail[q + 1U])) return false;
                const int d = tail[q] - '0';
                out.dik = menu_dik::numpad_to_dik(d);
                out.badge = "N" + std::to_string(d);
                out.consumed_end = pos + q + 1U;
                return out.dik != 0U;
            }
        }
    }

    // 3. Named navigation keys
    struct NamedKey {
        std::string_view name;
        std::uint8_t dik;
        const char* badge;
    };
    static constexpr NamedKey kNamed[] = {
        {"BACKSPACE", menu_dik::kBackspace, "BKSP"},
        {"BKSP", menu_dik::kBackspace, "BKSP"},
        {"ESCAPE", menu_dik::kEscape, "ESC"},
        {"ESC", menu_dik::kEscape, "ESC"},
        {"RETURN", menu_dik::kReturn, "ENT"},
        {"ENTER", menu_dik::kReturn, "ENT"},
        {"SPACE", menu_dik::kSpace, "SPC"},
        {"TAB", menu_dik::kTab, "TAB"},
    };
    for (const auto& nk : kNamed) {
        if (starts_with_ci(tail, nk.name)) {
            const std::size_t end_i = pos + nk.name.size();
            if (end_i < s.size() && (is_ascii_alpha(s[end_i]) || is_ascii_digit(s[end_i]))) {
                continue;
            }
            out.dik = nk.dik;
            out.badge = nk.badge;
            out.consumed_end = end_i;
            return true;
        }
    }

    // 4. Single digit 0..9 (reject multi-digit numbers like "10", "1812", "100%")
    if (is_ascii_digit(tail[0])) {
        if (tail.size() >= 2U && is_ascii_digit(tail[1])) return false;
        if (tail.size() >= 2U && tail[1] == '%') return false;
        const int d = tail[0] - '0';
        out.dik = menu_dik::digit_to_dik(d);
        out.badge = std::string(1U, tail[0]);
        out.consumed_end = pos + 1U;
        return out.dik != 0U;
    }
    return false;
}

// Parses a menu line starting with a hotkey such as:
//   "1. Fix Bayonets", "2) Heal", "[3] Close", "(0) Back", "F1 - Movement",
//   "F4: Volley Fire", "Press 1 to Accept", "Нажмите 1 - Да", "Backspace - Map".
inline bool parse_leading_hotkey(std::string_view raw_line, ParsedHotkey& out) {
    std::string_view s = strip_warband_prefix_tags(raw_line);
    if (s.empty()) return false;

    // Optional prompt verb prefix ("Press ", "Key ", "Hit ", Russian "Нажмите " / "Клавиша ").
    static constexpr std::string_view kPromptPrefixes[] = {
        "PRESS ", "KEY ", "HIT ",
        "\xD0\x9D\xD0\xB0\xD0\xB6\xD0\xBC\xD0\xB8\xD1\x82\xD0\xB5 ",  // Нажмите
        "\xD0\x9D\xD0\x90\xD0\x96\xD0\x9C\xD0\x98\xD0\xA2\xD0\x95 ",  // НАЖМИТЕ
        "\xD0\xBD\xD0\xB0\xD0\xB6\xD0\xBC\xD0\xB8\xD1\x82\xD0\xB5 ",  // нажмите
        "\xD0\x9A\xD0\xBB\xD0\xB0\xD0\xB2\xD0\xB8\xD1\x88\xD0\xB0 ",  // Клавиша
    };
    bool had_prompt_verb = false;
    for (const auto pfx : kPromptPrefixes) {
        if (starts_with_ci(s, pfx)) {
            s.remove_prefix(pfx.size());
            s = ltrim(s);
            had_prompt_verb = true;
            break;
        }
    }

    // Optional leading bullet/list marker ("- [1] ...", "> 1. ...", "* 1) ...").
    if (s.size() >= 2U && (s[0] == '>' || s[0] == '*') && s[1] == ' ') {
        s.remove_prefix(2U);
        s = ltrim(s);
    }

    char expected_close = '\0';
    if (!s.empty() && (s[0] == '[' || s[0] == '(' || s[0] == '{' || s[0] == '<')) {
        expected_close = (s[0] == '[') ? ']' : (s[0] == '(') ? ')' : (s[0] == '{') ? '}' : '>';
        s.remove_prefix(1U);
        s = ltrim(s);
    }

    ParsedHotkey cand{};
    if (!match_key_token(s, 0U, cand)) return false;

    std::size_t p = cand.consumed_end;
    if (expected_close != '\0') {
        while (p < s.size() && is_ascii_space(s[p])) ++p;
        if (p >= s.size() || s[p] != expected_close) return false;
        ++p;
        // Bracketed hotkey like "[1] Close" or "[F1] Movement" may be followed by space or punctuation.
        std::string_view rest = ltrim(s.substr(p));
        if (!rest.empty() && (rest[0] == '-' || rest[0] == ':' || rest[0] == '=' || rest[0] == '.')) {
            rest.remove_prefix(1U);
        } else if (const std::size_t dlen = match_utf8_dash(rest, 0U); dlen > 0U) {
            rest.remove_prefix(dlen);
        }
        rest = trim(rest);
        if (rest.empty()) {
            // Reject standalone parenthesized/bracketed digits like "( 0 )", "(2)", "[1]" used by
            // multiplayer scoreboards (e.g. NW `prsnt_multiplayer_stats_chart` team score badges).
            // Only allow standalone square-bracketed multi-char function/named keys like "[F1]".
            if (expected_close != ']' || cand.badge.size() < 2U) return false;
        } else if (!has_valid_option_label(rest, ']')) {
            return false;
        }
        out = cand;
        out.label = std::string(rest);
        out.consumed_end = p;
        return true;
    }

    // Unbracketed key: require an explicit delimiter after the key (unless preceded by "Press "/"Нажмите ").
    char delim = '\0';
    std::size_t after_delim = p;
    if (p < s.size() && (s[p] == '.' || s[p] == ')' || s[p] == ']' || s[p] == ':' || s[p] == '=' || s[p] == '-')) {
        delim = s[p];
        after_delim = p + 1U;
    } else if (const std::size_t dlen = match_utf8_dash(s, p); dlen > 0U) {
        delim = '-';
        after_delim = p + dlen;
    } else if (p < s.size() && is_ascii_space(s[p])) {
        std::size_t q = p;
        while (q < s.size() && is_ascii_space(s[q])) ++q;
        if (q < s.size() && (s[q] == '-' || s[q] == ':' || s[q] == '=' || s[q] == '|' || s[q] == '>' || s[q] == '/')) {
            delim = s[q];
            after_delim = q + 1U;
        } else if (const std::size_t dlen2 = match_utf8_dash(s, q); dlen2 > 0U) {
            delim = '-';
            after_delim = q + dlen2;
        } else if (had_prompt_verb || cand.badge.size() >= 2U) {
            // "Press 1 to accept" or "F1 Hold Position" / "ESC Close"
            delim = ' ';
            after_delim = q;
        } else {
            return false;
        }
    } else {
        return false;
    }

    const std::string_view rest = s.substr(after_delim);
    if (!has_valid_option_label(rest, delim)) return false;

    out = cand;
    out.label = std::string(trim(rest));
    out.consumed_end = after_delim;
    return true;
}

struct InlineChoice {
    std::uint8_t dik = 0U;
    std::string badge;
    std::string label;
    std::size_t start_char = 0U;
    std::size_t end_char = 0U;
};

// Detects multiple inline choices on a single line, e.g.:
//   "Poll to kick player X: 1 = Accept, 2 = Decline"
//   "[1] Yes  [2] No"
//   "1 - Yes / 2 - No"
inline std::vector<InlineChoice> parse_inline_hotkeys(std::string_view raw_line) {
    std::vector<InlineChoice> found;
    const std::string_view s = trim(strip_warband_prefix_tags(raw_line));
    if (s.size() < 7U) return found;

    for (std::size_t i = 0U; i < s.size(); ++i) {
        // Must sit at a token boundary (start, space, ':', ',', '/', '|', '(' or '[').
        if (i > 0U) {
            const char prev = s[i - 1U];
            if (!(prev == ' ' || prev == '\t' || prev == ':' || prev == ',' || prev == '/' || prev == '|')) {
                continue;
            }
        }
        std::size_t p = i;
        char close_ch = '\0';
        if (s[p] == '[' || s[p] == '(') {
            close_ch = (s[p] == '[') ? ']' : ')';
            ++p;
        }
        ParsedHotkey hk{};
        if (!match_key_token(s, p, hk)) continue;
        p = hk.consumed_end;
        bool valid_sep = false;
        if (close_ch != '\0') {
            if (p < s.size() && s[p] == close_ch) {
                ++p;
                valid_sep = true;
            }
        } else {
            std::size_t q = p;
            while (q < s.size() && s[q] == ' ') ++q;
            if (q < s.size() && (s[q] == '=' || s[q] == '-' || s[q] == ':' || s[q] == ')' || s[q] == '.')) {
                p = q + 1U;
                valid_sep = true;
            } else if (const std::size_t dlen = match_utf8_dash(s, q); dlen > 0U) {
                p = q + dlen;
                valid_sep = true;
            }
        }
        if (!valid_sep) continue;
        // Require a word label immediately following this separator (before next comma/slash/pipe).
        std::size_t lbl_start = p;
        while (lbl_start < s.size() && s[lbl_start] == ' ') ++lbl_start;
        if (lbl_start >= s.size() || !is_label_letter(static_cast<unsigned char>(s[lbl_start]))) continue;

        std::size_t lbl_end = lbl_start;
        while (lbl_end < s.size() && s[lbl_end] != ',' && s[lbl_end] != '/' && s[lbl_end] != '|' &&
               s[lbl_end] != ';' && s[lbl_end] != '[' && s[lbl_end] != '(') {
            ++lbl_end;
        }
        while (lbl_end > lbl_start && s[lbl_end - 1U] == ' ') --lbl_end;
        if (lbl_end <= lbl_start) continue;

        // Avoid duplicate keys in the same line.
        bool dup = false;
        for (const auto& prev_c : found) {
            if (prev_c.dik == hk.dik) {
                dup = true;
                break;
            }
        }
        if (!dup) {
            InlineChoice c{};
            c.dik = hk.dik;
            c.badge = hk.badge;
            c.label = std::string(trim(s.substr(lbl_start, lbl_end - lbl_start)));
            c.start_char = count_utf8_chars(s.substr(0U, i));
            c.end_char = count_utf8_chars(s.substr(0U, lbl_end));
            found.push_back(std::move(c));
        }
        i = (lbl_end > i) ? (lbl_end - 1U) : i;
    }

    // Only treat as an inline multi-choice prompt when >= 2 distinct keys appear on the same line.
    if (found.size() < 2U) found.clear();
    return found;
}

}  // namespace screen_menu_detail

// Extracts zero or more tappable `ScreenMenuItem`s from a single live Warband widget's text and
// UI-space geometry (`abs_x/y`, `lower_left_x/y`, `upper_right_x/y`, `text_size_x/y`, `text_flags`).
// `height_ratio` is Warband's UI vertical extent (standard 0.75F, bottom-up).
inline void extract_menu_hotkeys_from_widget(std::string_view text,
                                             float abs_x,
                                             float abs_y,
                                             float lower_left_x,
                                             float lower_left_y,
                                             float upper_right_x,
                                             float upper_right_y,
                                             float text_size_x,
                                             float text_size_y,
                                             std::uint32_t text_flags,
                                             float height_ratio,
                                             bool from_native_order,
                                             bool from_read_only_pres,
                                             bool is_clickable_widget,
                                             std::uint8_t fallback_dik,
                                             std::string_view fallback_badge,
                                             std::vector<ScreenMenuItem>& out) {
    if (text.empty()) return;
    if (!std::isfinite(abs_x) || !std::isfinite(abs_y)) return;
    if (!std::isfinite(height_ratio) || height_ratio < 0.35F || height_ratio > 1.5F) {
        height_ratio = 0.75F;
    }
    const std::string utf8_text = normalize_warband_utf8(text);
    const std::string_view text_u = utf8_text;
    const float tw = (std::isfinite(text_size_x) && text_size_x > 0.004F && text_size_x < 0.25F) ? text_size_x : 0.020F;
    const float th = (std::isfinite(text_size_y) && text_size_y > 0.004F && text_size_y < 0.25F) ? text_size_y : 0.020F;

    // Split on '\n' and Warband's '^' line-break token, preserving internal empty lines for layout.
    std::vector<std::string_view> lines;
    std::size_t pos = 0U;
    while (pos <= text_u.size()) {
        std::size_t sep = pos;
        while (sep < text_u.size() && text_u[sep] != '\n' && text_u[sep] != '^') ++sep;
        std::string_view line = text_u.substr(pos, sep - pos);
        if (!line.empty() && line.back() == '\r') line.remove_suffix(1U);
        lines.push_back(line);
        if (sep >= text_u.size()) break;
        pos = sep + 1U;
    }
    while (!lines.empty() && screen_menu_detail::trim(lines.back()).empty()) {
        lines.pop_back();
    }
    if (lines.empty()) return;

    const std::size_t line_count = lines.size();
    const bool valid_ll = std::isfinite(lower_left_x) && std::isfinite(lower_left_y);
    const bool valid_ur = std::isfinite(upper_right_x) && std::isfinite(upper_right_y);
    const float lx = valid_ll ? lower_left_x : 0.0F;
    const float ly = valid_ll ? lower_left_y : 0.0F;
    const float ux = valid_ur ? upper_right_x : 0.0F;
    const float uy = valid_ur ? upper_right_y : 0.0F;

    float ui_x0 = abs_x + lx;
    float ui_x1 = abs_x + ux;
    float ui_y0 = abs_y + ly;
    float ui_y1 = abs_y + uy;

    const float est_line_h = std::max(th * 1.25F, 0.022F);
    if (ui_y1 <= ui_y0 + 0.002F) {
        const float total_h = static_cast<float>(line_count) * est_line_h;
        ui_y0 = abs_y;
        ui_y1 = abs_y + total_h;
    }
    float line_h_ui = (ui_y1 - ui_y0) / static_cast<float>(line_count);
    if (line_h_ui < 0.012F || line_h_ui > 0.16F) {
        line_h_ui = std::clamp(est_line_h, 0.018F, 0.085F);
    }

    const bool align_center = (text_flags & 0x10U) != 0U;  // tf_center_justify
    const bool align_right = (text_flags & 0x08U) != 0U;   // tf_right_align
    const float raw_box_w = ui_x1 - ui_x0;

    for (std::size_t li = 0U; li < line_count; ++li) {
        const std::string_view line_trimmed = screen_menu_detail::trim(lines[li]);
        if (line_trimmed.empty()) continue;

        const float ly_top = ui_y1 - static_cast<float>(li) * line_h_ui;
        const float ly_bot = ly_top - line_h_ui;
        const float ny0_raw = 1.0F - (ly_top / height_ratio);
        const float ny1_raw = 1.0F - (ly_bot / height_ratio);
        if (ny1_raw <= 0.0F || ny0_raw >= 1.0F) continue;

        const std::size_t char_count = std::max<std::size_t>(1U, screen_menu_detail::count_utf8_chars(line_trimmed));
        const float est_w = std::max(0.09F, static_cast<float>(char_count) * tw * 0.62F + 0.028F);
        float use_w = est_w;
        if (raw_box_w > 0.02F) {
            // Tighten full-screen default text overlay width (0.90) around actual visible text so
            // left-aligned menus never steal taps from empty right-hand camera space.
            use_w = std::min(raw_box_w, std::max(est_w, std::min(raw_box_w, 0.20F)));
        }

        float line_x0 = ui_x0;
        float line_x1 = ui_x0 + use_w;
        if (align_center) {
            const float cx = (raw_box_w > 0.02F) ? 0.5F * (ui_x0 + ui_x1) : abs_x;
            line_x0 = cx - 0.5F * use_w;
            line_x1 = cx + 0.5F * use_w;
        } else if (align_right) {
            const float rx = (raw_box_w > 0.02F) ? ui_x1 : abs_x;
            line_x1 = rx;
            line_x0 = rx - use_w;
        }
        if (line_x1 <= 0.0F || line_x0 >= 1.0F) continue;

        // First check inline multi-choice line ("Poll...: 1 = Accept, 2 = Decline", "[1] Yes [2] No").
        const auto inline_choices = screen_menu_detail::parse_inline_hotkeys(line_trimmed);
        if (inline_choices.size() >= 2U) {
            const float span_w = std::max(0.04F, line_x1 - line_x0);
            for (const auto& ch : inline_choices) {
                const float f0 = static_cast<float>(ch.start_char) / static_cast<float>(char_count);
                const float f1 = static_cast<float>(std::max(ch.end_char, ch.start_char + 2U)) /
                                 static_cast<float>(char_count);
                const float cx0 = std::clamp(line_x0 + span_w * f0 - 0.008F, 0.005F, 0.995F - 0.045F);
                const float cx1 = std::clamp(line_x0 + span_w * std::min(1.0F, f1) + 0.012F, cx0 + 0.045F, 0.995F);
                const float ny0 = std::clamp(ny0_raw - 0.005F, 0.005F, 0.995F - 0.036F);
                const float ny1 = std::clamp(ny1_raw + 0.005F, ny0 + 0.036F, 0.995F);
                ScreenMenuItem item{};
                item.nx0 = cx0;
                item.ny0 = ny0;
                item.nx1 = cx1;
                item.ny1 = ny1;
                item.dik_code = ch.dik;
                item.from_native_order = from_native_order;
                item.from_read_only_pres = from_read_only_pres;
                item.is_clickable_widget = is_clickable_widget;
                item.key_badge = ch.badge;
                item.label = ch.label.empty() ? ch.badge : ch.label;
                out.push_back(std::move(item));
            }
            continue;
        }

        // Otherwise check leading hotkey on this line ("1. ...", "[2] ...", "F1 - ...", etc.).
        screen_menu_detail::ParsedHotkey hk{};
        bool matched = screen_menu_detail::parse_leading_hotkey(line_trimmed, hk);
        if (!matched && from_native_order && line_count == 1U && fallback_dik != 0U) {
            hk.dik = fallback_dik;
            hk.badge = std::string(fallback_badge);
            hk.label = std::string(screen_menu_detail::trim(screen_menu_detail::strip_warband_prefix_tags(line_trimmed)));
            matched = true;
        }
        if (!matched) continue;

        const float nx0 = std::clamp(line_x0 - 0.008F, 0.005F, 0.995F - 0.06F);
        const float nx1 = std::clamp(line_x1 + 0.014F, nx0 + 0.06F, 0.995F);
        float ny0 = std::clamp(ny0_raw - 0.003F, 0.005F, 0.990F);
        float ny1 = std::clamp(ny1_raw + 0.003F, 0.010F, 0.995F);
        // Ensure comfortable thumb height (~3.8% of screen) centered on the text row.
        constexpr float kMinRowH = 0.038F;
        if (ny1 - ny0 < kMinRowH) {
            const float mid = 0.5F * (ny0 + ny1);
            ny0 = std::clamp(mid - 0.5F * kMinRowH, 0.005F, 0.995F - kMinRowH);
            ny1 = ny0 + kMinRowH;
        }

        ScreenMenuItem item{};
        item.nx0 = nx0;
        item.ny0 = ny0;
        item.nx1 = nx1;
        item.ny1 = ny1;
        item.dik_code = hk.dik;
        item.from_native_order = from_native_order;
        item.from_read_only_pres = from_read_only_pres;
        item.is_clickable_widget = is_clickable_widget;
        item.key_badge = std::move(hk.badge);
        item.label = hk.label.empty()
                         ? std::string(screen_menu_detail::trim(screen_menu_detail::strip_warband_prefix_tags(line_trimmed)))
                         : std::move(hk.label);
        out.push_back(std::move(item));
    }
}

// Resolves minor vertical padding overlaps between adjacent stacked menu items cleanly at their
// midpoint so densely-packed menus never bleed taps into neighboring rows.
inline void resolve_screen_menu_overlaps(std::vector<ScreenMenuItem>& items) noexcept {
    const std::size_t n = items.size();
    for (std::size_t i = 0U; i < n; ++i) {
        for (std::size_t j = i + 1U; j < n; ++j) {
            auto& a = items[i];
            auto& b = items[j];
            // Only split if horizontally overlapping.
            if (a.nx1 <= b.nx0 || b.nx1 <= a.nx0) continue;
            const float ca = 0.5F * (a.ny0 + a.ny1);
            const float cb = 0.5F * (b.ny0 + b.ny1);
            if (std::fabs(ca - cb) < 0.004F) continue;
            auto* top = (ca < cb) ? &a : &b;
            auto* bot = (ca < cb) ? &b : &a;
            if (top->ny1 > bot->ny0) {
                const float mid = 0.5F * (top->ny1 + bot->ny0);
                top->ny1 = std::max(top->ny0 + 0.012F, mid - 0.001F);
                bot->ny0 = std::min(bot->ny1 - 0.012F, mid + 0.001F);
            }
        }
    }
}

// Bitmask of recognized multiplayer scoreboard column/header labels (English & Russian) so
// `prsnt_multiplayer_stats_chart` / `prsnt_multiplayer_stats_chart_deathmatch` never pop up
// `ScreenMenuOverlay` even when players have numeric/bracketed regiment tags like "[1] Guards".
[[nodiscard]] inline std::uint32_t scoreboard_marker_bits(std::string_view raw_text) noexcept {
    if (raw_text.empty() || raw_text.size() > 160U) return 0U;
    const std::string utf8 = normalize_warband_utf8(raw_text);
    const std::string_view s = screen_menu_detail::trim(screen_menu_detail::strip_warband_prefix_tags(utf8));
    if (s.empty()) return 0U;

    auto eq_ci = [](std::string_view a, std::string_view b) noexcept {
        return a.size() == b.size() && screen_menu_detail::starts_with_ci(a, b);
    };

    std::uint32_t bits = 0U;
    if (eq_ci(s, "Kills") || s == "\xD0\xA3\xD0\xB1\xD0\xB8\xD0\xB9\xD1\x81\xD1\x82\xD0\xB2\xD0\xB0" ||
        s == "\xD0\xA3\xD0\xB1\xD0\xB8\xD0\xB9\xD1\x81\xD1\x82\xD0\xB2") {
        bits |= 1U << 0;
    }
    if (eq_ci(s, "Deaths") || s == "\xD0\xA1\xD0\xBC\xD0\xB5\xD1\x80\xD1\x82\xD0\xB8" ||
        s == "\xD0\xA1\xD0\xBC\xD0\xB5\xD1\x80\xD1\x82\xD0\xB5\xD0\xB9") {
        bits |= 1U << 1;
    }
    if (eq_ci(s, "Ping") || s == "\xD0\x9F\xD0\xB8\xD0\xBD\xD0\xB3") {
        bits |= 1U << 2;
    }
    if (eq_ci(s, "Player Name") ||
        s == "\xD0\x98\xD0\xBC\xD1\x8F \xD0\xB8\xD0\xB3\xD1\x80\xD0\xBE\xD0\xBA\xD0\xB0" ||
        s == "\xD0\x98\xD0\xB3\xD1\x80\xD0\xBE\xD0\xBA") {
        bits |= 1U << 3;
    }
    if (eq_ci(s, "Spectators") ||
        s == "\xD0\x9D\xD0\xB0\xD0\xB1\xD0\xBB\xD1\x8E\xD0\xB4\xD0\xB0\xD1\x82\xD0\xB5\xD0\xBB\xD0\xB8" ||
        s == "\xD0\x97\xD1\x80\xD0\xB8\xD1\x82\xD0\xB5\xD0\xBB\xD0\xB8") {
        bits |= 1U << 4;
    }
    if (eq_ci(s, "Score") || screen_menu_detail::starts_with_ci(s, "Score:") ||
        s == "\xD0\xA1\xD1\x87\xD0\xB5\xD1\x82" || s == "\xD0\xA1\xD1\x87\xD1\x91\xD1\x82" ||
        s == "\xD0\x9E\xD1\x87\xD0\xBA\xD0\xB8") {
        bits |= 1U << 5;
    }
    return bits;
}

[[nodiscard]] inline bool is_scoreboard_marker_mask(std::uint32_t mask) noexcept {
    // >= 2 distinct scoreboard headers (e.g. Kills + Deaths + Ping + Player Name) uniquely identify
    // a multiplayer scoreboard presentation without ever colliding with B-menus or battle orders.
    return (mask & (mask - 1U)) != 0U;
}

[[nodiscard]] inline bool is_function_key_dik(std::uint8_t dik) noexcept {
    return (dik >= menu_dik::kF1 && dik <= menu_dik::kF10) ||
           dik == menu_dik::kF11 || dik == menu_dik::kF12;
}

// True when the active on-screen menu items belong to a battle-order menu (Warband's native
// F1..F8 order list or Napoleonic Wars' `prsnt_new_order_stuff` F4..F12 order list), used so
// closing the Orders HUD cleanly dismisses an open native order menu via `Esc` without opening pause.
[[nodiscard]] inline bool is_battle_order_menu_items(const std::vector<ScreenMenuItem>& items) noexcept {
    if (items.empty()) return false;
    for (const auto& it : items) {
        if (!it.from_native_order && !is_function_key_dik(it.dik_code)) {
            return false;
        }
    }
    return true;
}

// Serializes the active live screen-menu items and preview state as compact JSON for Android's
// native Panel / Preview / Radial overlays.
[[nodiscard]] inline std::string serialize_screen_menu_json(std::uint64_t version,
                                                            std::uint8_t mode,
                                                            bool cursor_scene,
                                                            const std::vector<ScreenMenuItem>& items,
                                                            const ActiveMenuPreview& preview) {
    auto append_escaped = [](std::string& dst, std::string_view s) {
        dst.push_back('"');
        for (const char ch : s) {
            const auto u = static_cast<unsigned char>(ch);
            if (ch == '"') dst.append("\\\"");
            else if (ch == '\\') dst.append("\\\\");
            else if (ch == '\n') dst.append("\\n");
            else if (ch == '\r') dst.append("\\r");
            else if (ch == '\t') dst.append("\\t");
            else if (u < 0x20U) {
                char esc[8];
                static constexpr char kHex[] = "0123456789abcdef";
                esc[0] = '\\'; esc[1] = 'u'; esc[2] = '0'; esc[3] = '0';
                esc[4] = kHex[(u >> 4) & 0xFU];
                esc[5] = kHex[u & 0xFU];
                esc[6] = '\0';
                dst.append(esc);
            } else {
                dst.push_back(ch);
            }
        }
        dst.push_back('"');
    };

    std::string out;
    out.reserve(256U + items.size() * 96U);
    out.append("{\"v\":");
    out.append(std::to_string(version));
    out.append(",\"mode\":");
    out.append(std::to_string(static_cast<unsigned>(mode)));
    out.append(",\"cursor\":");
    out.append(cursor_scene ? "true" : "false");
    out.append(",\"items\":[");
    bool first = true;
    for (const auto& it : items) {
        if (cursor_scene && it.is_clickable_widget) continue;
        if (!first) out.push_back(',');
        first = false;
        out.append("{\"dik\":");
        out.append(std::to_string(static_cast<unsigned>(it.dik_code)));
        out.append(",\"badge\":");
        append_escaped(out, it.key_badge);
        out.append(",\"label\":");
        append_escaped(out, it.label);
        out.append(",\"ord\":");
        out.append(it.from_native_order ? "true" : "false");
        out.push_back('}');
    }
    out.append("],\"preview\":{\"active\":");
    out.append(preview.active ? "true" : "false");
    out.append(",\"canceled\":");
    out.append(preview.canceled ? "true" : "false");
    out.append(",\"index\":");
    out.append(std::to_string(preview.index));
    out.append(",\"total\":");
    out.append(std::to_string(preview.total));
    out.append(",\"dik\":");
    out.append(std::to_string(static_cast<unsigned>(preview.dik_code)));
    out.append(",\"badge\":");
    append_escaped(out, preview.key_badge);
    out.append(",\"label\":");
    append_escaped(out, preview.label);
    out.append("}}");
    return out;
}

}  // namespace wse::recomp::shim
