#include "color_sample.h"

#include <algorithm>
#include <cmath>
#include <vector>

namespace {

int channel(int32_t argb, int shift) { return (argb >> shift) & 0xFF; }

int color_dist(int32_t a, int32_t b) {
    int dr = channel(a, 16) - channel(b, 16);
    int dg = channel(a, 8) - channel(b, 8);
    int db = channel(a, 0) - channel(b, 0);
    return static_cast<int>(std::sqrt(dr * dr + dg * dg + db * db));
}

int32_t median_color(const std::vector<int32_t>& colors) {
    if (colors.empty()) return static_cast<int32_t>(0xFFFFFFFF);
    size_t n = colors.size();
    std::vector<int> r(n), g(n), b(n);
    for (size_t i = 0; i < n; ++i) {
        r[i] = channel(colors[i], 16);
        g[i] = channel(colors[i], 8);
        b[i] = channel(colors[i], 0);
    }
    auto mid = [n](std::vector<int>& v) {
        std::nth_element(v.begin(), v.begin() + n / 2, v.end());
        return v[n / 2];
    };
    return static_cast<int32_t>(0xFF000000u | (mid(r) << 16) | (mid(g) << 8) | mid(b));
}

int clampi(int v, int lo, int hi) { return std::max(lo, std::min(hi, v)); }

}  // namespace

ColorSample sample_colors(const int32_t* pixels, int width, int height,
                          int x0, int y0, int x1, int y1) {
    ColorSample out{static_cast<int32_t>(0xFFFFFFFF), static_cast<int32_t>(0xFF000000), true, 0};
    if (pixels == nullptr || width <= 0 || height <= 0) return out;
    x0 = clampi(x0, 0, width - 1);
    x1 = clampi(x1, 0, width - 1);
    y0 = clampi(y0, 0, height - 1);
    y1 = clampi(y1, 0, height - 1);
    if (x1 <= x0 || y1 <= y0) return out;

    auto px = [&](int x, int y) { return pixels[y * width + x]; };

    // Background: median of border pixels just outside the box.
    std::vector<int32_t> border;
    border.reserve(2048);
    const int m = std::max(2, width / 300);
    for (int x = std::max(0, x0 - m); x <= std::min(width - 1, x1 + m); x += 2) {
        if (y0 - m >= 0) border.push_back(px(x, y0 - m));
        if (y1 + m < height) border.push_back(px(x, y1 + m));
    }
    for (int y = y0; y <= y1; y += 2) {
        if (x0 - m >= 0) border.push_back(px(x0 - m, y));
        if (x1 + m < width) border.push_back(px(x1 + m, y));
    }
    if (!border.empty()) {
        out.bg_argb = median_color(border);
        int spread = 0;
        for (int32_t c : border) spread = std::max(spread, color_dist(c, out.bg_argb));
        out.bg_spread = spread;
        out.bg_uniform = spread < 90;
    }

    // Ink: median of pixels far from the background inside the box.
    // Stride keeps huge boxes cheap; anti-aliased edges are excluded by
    // the distance threshold, so the median lands on solid glyph color.
    std::vector<int32_t> ink;
    ink.reserve(8192);
    const int step_x = std::max(1, (x1 - x0) / 400);
    const int step_y = std::max(1, (y1 - y0) / 200);
    for (int y = y0; y <= y1; y += step_y) {
        for (int x = x0; x <= x1; x += step_x) {
            int32_t c = px(x, y);
            if (color_dist(c, out.bg_argb) > 110) ink.push_back(c);
        }
    }
    if (!ink.empty()) out.text_argb = median_color(ink);
    return out;
}
