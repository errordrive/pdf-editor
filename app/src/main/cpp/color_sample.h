// C++ color analysis over a rendered page bitmap.
// Given ARGB pixels and a text block box, estimates the background color
// (border median), the ink/text color (median of pixels far from the
// background), and whether the background is uniform enough that covering
// the old text will not show a visible box.
#pragma once

#include <cstdint>

struct ColorSample {
    int32_t bg_argb;
    int32_t text_argb;
    bool bg_uniform;
    int32_t bg_spread;
};

ColorSample sample_colors(const int32_t* pixels, int width, int height,
                          int x0, int y0, int x1, int y1);
