package io.github.russianranger.trasc;

/** Maps game tiles to the original PNG's coordinates, independent of bitmap downsampling. */
final class CompanionMapCamera {
    final CompanionMapCache.Size image;
    private float width, height, centerX, centerY, playerX, playerY;
    private float scale, fit;
    private boolean following = true;

    CompanionMapCamera(CompanionMapCache.Size image) { this.image = image; }

    void resize(int w, int h) {
        if (w <= 0 || h <= 0) return;
        width = w;
        height = h;
        fit = Math.min(width / image.width, height / image.height);
        scale = Math.max(fit, scale > 0 ? scale : Math.min(width, height) / 480f);
        constrain();
    }

    void movePlayer(int x, int y) {
        // TazUO's PNG has 1px padding plus half a pixel to reach the center of a tile.
        playerX = x + 1.5f;
        playerY = y + 1.5f;
        if (following) recenter();
    }

    void recenter() {
        following = true;
        centerX = playerX;
        centerY = playerY;
        constrain();
    }

    void pan(float dx, float dy) {
        if (scale <= 0) return;
        following = false;
        centerX += dx / scale;
        centerY += dy / scale;
        constrain();
    }

    void zoom(float factor, float focusX, float focusY) {
        if (scale <= 0 || !Float.isFinite(factor) || factor <= 0) return;
        float next = Math.max(fit, Math.min(Math.max(8f, 8 * fit), scale * factor));
        if (next == scale) return;
        // Preserve the point under a pinch. The +/- buttons keep auto-follow enabled.
        if (focusX != width / 2 || focusY != height / 2) following = false;
        centerX += (focusX - width / 2) * (1 / scale - 1 / next);
        centerY += (focusY - height / 2) * (1 / scale - 1 / next);
        scale = next;
        constrain();
    }

    private void constrain() {
        if (scale <= 0) return;
        centerX = limit(following ? playerX : centerX, image.width, width);
        centerY = limit(following ? playerY : centerY, image.height, height);
    }

    private float limit(float center, float extent, float pixels) {
        float margin = Math.max(0, pixels / 2 - 24) / scale;
        if (extent * scale <= pixels) return extent / 2;
        return Math.max(margin, Math.min(extent - margin, center));
    }

    float left() { return width / 2 - centerX * scale; }
    float top() { return height / 2 - centerY * scale; }
    float right() { return left() + image.width * scale; }
    float bottom() { return top() + image.height * scale; }
    float markerX() { return left() + playerX * scale; }
    float markerY() { return top() + playerY * scale; }
}
