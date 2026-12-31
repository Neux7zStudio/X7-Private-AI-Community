#pragma once

#include <optional>
#include <string>
#include <string_view>
#include <unordered_map>
#include <vector>

namespace x7::privacy {

class Preview {
public:
    // Only a draft for local review. Names and clinical details require explicit marking.
    static std::optional<Preview> prepare(std::string_view text,
                                         const std::vector<std::string_view> &privateTerms = {});
    const std::string &maskedText() const { return masked_; }
    std::optional<std::string> restoreForDisplay(std::string_view reply) const;

private:
    Preview() = default;
    std::string masked_;
    std::unordered_map<std::string, std::string> originals_;
};

} // namespace x7::privacy
