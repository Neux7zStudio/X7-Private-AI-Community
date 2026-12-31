#include "X7Privacy.hpp"
#include "X7Review.h"
#include <cstring>
#if defined(__ANDROID__)
#include <jni.h>
#endif

#include <algorithm>
#include <random>

namespace x7::privacy {
namespace {

constexpr size_t maxBytes = 64 * 1024;
constexpr std::string_view marker = "[X7:";
constexpr std::string_view digits = "0123456789";

bool digit(char c) { return c >= '0' && c <= '9'; }
bool letter(char c) { return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z'); }

void markContacts(std::string_view text, std::vector<char> &hidden) {
    constexpr std::string_view separators = " \t\r\n,;:<>()[]\"";
    for (size_t i = 0; i < text.size();) {
        i = text.find_first_not_of(separators, i);
        if (i == text.npos) break;
        size_t end = std::min(text.find_first_of(separators, i), text.size());
        if (text.substr(i, end - i).find('@') != text.npos) {
            size_t stop = end;
            while (stop > i && text[stop - 1] == '.') --stop;
            std::fill(hidden.begin() + i, hidden.begin() + stop, true);
        }
        i = end;
    }

    // Keep the country prefix of Spanish IBANs inside the same mask.
    for (size_t i = 0; i + 2 < text.size(); ++i) {
        if ((i && letter(text[i - 1])) || (text[i] != 'E' && text[i] != 'e') ||
            (text[i + 1] != 'S' && text[i + 1] != 's')) continue;
        size_t end = i + 2, count = 0;
        while (end < text.size() && count < 22) {
            if (digit(text[end])) { ++count; ++end; }
            else if (text[end] == ' ' || text[end] == '-' || text[end] == '\t') ++end;
            else if (text.compare(end, 2, "\xc2\xa0") == 0) end += 2;
            else if (text.compare(end, 3, "\xe2\x80\xaf") == 0) end += 3;
            else break;
        }
        if (count == 22) std::fill(hidden.begin() + i, hidden.begin() + end, true);
    }

    // Long numeric identifiers, including formatted phone numbers and Spanish DNI/NIE.
    for (size_t i = 0; i < text.size();) {
        i = text.find_first_of(digits, i);
        if (i == text.npos) break;
        size_t start = i, stop = i, count = 0;
        while (i < text.size()) {
            if (digit(text[i])) {
                ++count;
                stop = ++i;
            } else if (std::string_view(" .-()").find(text[i]) != text.npos) {
                ++i;
            } else if (text.compare(i, 2, "\xc2\xa0") == 0) {
                i += 2;
            } else if (text.compare(i, 3, "\xe2\x80\xaf") == 0) {
                i += 3;
            } else break;
        }
        if (count < 7) continue;
        if (start && text[start - 1] == '(') --start;
        if (start && text[start - 1] == '+') --start;
        if (count == 7 || count == 8) {
            const auto suffix = text.find_first_not_of(" -", stop);
            if (suffix != text.npos && letter(text[suffix]) &&
                (suffix + 1 == text.size() || !letter(text[suffix + 1]))) {
                stop = suffix + 1;
                if (start && count == 7) {
                    const auto prefix = text.find_last_not_of(" -", start - 1);
                    if (prefix != text.npos && std::string_view("XYZxyz").find(text[prefix]) != text.npos)
                        start = prefix;
                }
            }
        }
        std::fill(hidden.begin() + start, hidden.begin() + stop, true);
    }
}

// Fold ASCII and Latin-1 capitals without changing UTF-8 byte offsets.
std::string folded(std::string_view value) {
    std::string result(value);
    for (size_t i = 0; i < result.size(); ++i) {
        const auto c = static_cast<unsigned char>(result[i]);
        if (c >= 'A' && c <= 'Z') result[i] += 'a' - 'A';
        if (c == 0xc3 && i + 1 < result.size()) {
            const auto next = static_cast<unsigned char>(result[i + 1]);
            if (next >= 0x80 && next <= 0x9e && next != 0x97) result[i + 1] = static_cast<char>(next + 32);
        }
    }
    return result;
}

} // namespace

std::optional<Preview> Preview::prepare(std::string_view text,
                                        const std::vector<std::string_view> &privateTerms) {
    if (text.empty() || text.size() > maxBytes || text.find('\0') != text.npos ||
        text.find(marker) != text.npos || privateTerms.size() > 64) return std::nullopt;

    std::vector<char> hidden(text.size());
    markContacts(text, hidden);
    const auto searchable = folded(text);
    for (auto term : privateTerms) {
        if (term.empty() || term.size() > text.size()) return std::nullopt;
        const auto search = folded(term);
        size_t pos = searchable.find(search);
        if (pos == text.npos) return std::nullopt;
        size_t end = 0;
        while (pos != text.npos) {
            const size_t next = pos + term.size();
            if ((text[pos] & 0xc0) == 0x80 || (next < text.size() && (text[next] & 0xc0) == 0x80))
                return std::nullopt;
            std::fill(hidden.begin() + std::max(pos, end), hidden.begin() + next, true);
            end = next;
            pos = searchable.find(search, pos + 1);
        }
    }

    Preview preview;
    std::unordered_map<std::string_view, std::string> tokens;
    std::string prefix;
    for (size_t i = 0; i < text.size();) {
        if (!hidden[i]) {
            preview.masked_ += text[i++];
            continue;
        }
        const size_t start = i;
        while (i < text.size() && hidden[i]) ++i;
        const auto value = text.substr(start, i - start);
        auto [entry, added] = tokens.try_emplace(value);
        if (added) {
            if (prefix.empty()) {
                std::random_device random;
                prefix = std::string(marker) + std::to_string(random()) + "-" + std::to_string(random()) + ":";
            }
            entry->second = prefix + std::to_string(tokens.size()) + "]";
            preview.originals_.emplace(entry->second, value);
        }
        preview.masked_ += entry->second;
        if (preview.masked_.size() > maxBytes) return std::nullopt;
    }
    if (preview.masked_.size() > maxBytes) return std::nullopt;
    return preview;
}

std::optional<std::string> Preview::restoreForDisplay(std::string_view reply) const {
    if (reply.size() > maxBytes || reply.find('\0') != reply.npos) return std::nullopt;
    std::string result;
    for (size_t pos = 0; pos < reply.size();) {
        const size_t start = reply.find(marker, pos);
        result.append(reply.substr(pos, start - pos));
        if (result.size() > maxBytes) return std::nullopt;
        if (start == reply.npos) break;
        const size_t end = reply.find(']', start);
        if (end == reply.npos) return std::nullopt;
        const auto found = originals_.find(std::string(reply.substr(start, end - start + 1)));
        if (found == originals_.end() || found->second.size() > maxBytes - result.size())
            return std::nullopt;
        result += found->second;
        pos = end + 1;
    }
    return result;
}

} // namespace x7::privacy

int32_t x7_review(const uint8_t *text, int32_t size, const uint8_t *terms, int32_t termSize,
                  uint8_t *output, int32_t capacity) {
    if (!text || size <= 0 || size > 65536 || !terms || termSize < 0 || termSize > 8192 ||
        !output || capacity <= 0) return -1;
    try {
        const std::string_view source(reinterpret_cast<const char *>(text), size);
        if (source.find("[Dato ") != source.npos) return -1;
        std::string_view extra(reinterpret_cast<const char *>(terms), termSize);
        std::vector<std::string_view> marks;
        while (!extra.empty()) {
            const auto end = extra.find('\n');
            const auto term = extra.substr(0, end);
            const auto first = term.find_first_not_of(" \t\r");
            if (first != term.npos) {
                if (marks.size() == 64) return -1;
                marks.push_back(term.substr(first, term.find_last_not_of(" \t\r") - first + 1));
            }
            if (end == extra.npos) break;
            extra.remove_prefix(end + 1);
        }
        const auto review = x7::privacy::Preview::prepare(source, marks);
        if (!review) return -1;
        const auto &masked = review->maskedText();
        std::string result;
        size_t pos = 0;
        while (true) {
            const auto start = masked.find("[X7:", pos);
            if (start == masked.npos) break;
            const auto label = masked.find(':', start + 4);
            const auto end = masked.find(']', start + 4);
            if (label == masked.npos || end == masked.npos || end <= label + 1) return -1;
            result.append(masked, pos, start - pos);
            result += "[Dato ";
            result.append(masked, label + 1, end - label);
            pos = end + 1;
        }
        if (pos == 0) return 0;
        result.append(masked, pos);
        if (result.size() > static_cast<size_t>(capacity)) return -1;
        std::memcpy(output, result.data(), result.size());
        return static_cast<int32_t>(result.size());
    } catch (...) { return -1; }
}

#if defined(__ANDROID__)
extern "C" JNIEXPORT jint JNICALL
Java_com_x7_privateai_PrivacyReview_mask(JNIEnv *env, jobject, jbyteArray input,
                                          jbyteArray terms, jbyteArray output) {
    if (!input || !terms || !output) return -1;
    const auto size = env->GetArrayLength(input);
    const auto termSize = env->GetArrayLength(terms);
    const auto capacity = env->GetArrayLength(output);
    if (size <= 0 || size > 65536 || termSize > 8192 || capacity < 1 || capacity > 65536) return -1;
    try {
        std::vector<jbyte> bytes(size), extra(termSize + 1);
        std::vector<uint8_t> result(capacity);
        env->GetByteArrayRegion(input, 0, size, bytes.data());
        if (termSize) env->GetByteArrayRegion(terms, 0, termSize, extra.data());
        if (env->ExceptionCheck()) return -1;
        const auto length = x7_review(reinterpret_cast<const uint8_t *>(bytes.data()), size,
                                      reinterpret_cast<const uint8_t *>(extra.data()), termSize, result.data(), capacity);
        std::fill(bytes.begin(), bytes.end(), 0);
        std::fill(extra.begin(), extra.end(), 0);
        if (length > 0) env->SetByteArrayRegion(output, 0, length, reinterpret_cast<const jbyte *>(result.data()));
        return length;
    } catch (...) { return -1; }
}
#endif
