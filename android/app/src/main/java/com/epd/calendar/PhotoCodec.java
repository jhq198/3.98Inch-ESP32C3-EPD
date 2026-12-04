package com.epd.calendar;

import java.util.Arrays;
import java.util.zip.CRC32;

final class PhotoCodec {
    static final int WIDTH = 768;
    static final int HEIGHT = 552;
    static final int BYTE_COUNT = WIDTH * HEIGHT / 4;
    // Palette index is the firmware's 2-bit wire value.
    private static final int[] PALETTE = {0xff000000, 0xffffffff, 0xffffff00, 0xffff0000};

    enum Dither {
        FLOYD_STEINBERG("Floyd–Steinberg"),
        ATKINSON("Atkinson"),
        NONE("无抖动"),
        // Keep the experimental value at its historical ordinal so restored UI state stays valid.
        R39_EXPERIMENT("彩色灰阶"),
        JARVIS("Jarvis"),
        BAYER_4X4("Bayer 4×4"),
        BAYER_8X8("Bayer 8×8");

        final String label;

        Dither(String label) { this.label = label; }
    }

    enum Filter {
        NONE("原色"),
        AUTO("自动增强"),
        VIVID("鲜艳"),
        CONTRAST("高对比"),
        WARM("暖调"),
        COOL("冷调"),
        MONO("黑白"),
        FADE("褪色");

        final String label;

        Filter(String label) { this.label = label; }
    }

    private static final int[][] BAYER_4 = bayer(4);
    private static final int[][] BAYER_8 = bayer(8);

    static int logicalWidth(int rotation) { return (rotation & 1) == 0 ? WIDTH : HEIGHT; }
    static int logicalHeight(int rotation) { return (rotation & 1) == 0 ? HEIGHT : WIDTH; }

    record Result(byte[] packed, int[] preview, int rotation) {}

    static Result convert(int[] pixels, int rotation, Dither dither) {
        return convert(pixels, rotation, dither, Filter.NONE);
    }

    static Result convert(int[] pixels, int rotation, Dither dither, Filter filter) {
        int width = logicalWidth(rotation);
        int height = logicalHeight(rotation);
        if (pixels.length != width * height || rotation < 0 || rotation > 3) {
            throw new IllegalArgumentException("图片尺寸或方向不正确");
        }
        if (dither == Dither.R39_EXPERIMENT) {
            return R39Photo.convert(filter == Filter.NONE ? pixels : filterPixels(pixels, filter), rotation);
        }
        byte[] packed = new byte[BYTE_COUNT];
        int[] preview = new int[pixels.length];
        // Three rows: the current row, the next row and the row after that.
        // The two cells at each end are the diffusion margin.
        float[][] errors = new float[3][(width + 4) * 3];
        float[] rgb = new float[3];
        for (int y = 0; y < height; y++) {
            float[] row = errors[y % 3];
            float[] next = errors[(y + 1) % 3];
            float[] last = errors[(y + 2) % 3];
            int step = (y & 1) == 0 ? 1 : -1;
            for (int i = 0; i < width; i++) {
                int x = step == 1 ? i : width - 1 - i;
                int index = y * width + x;
                int pixel = pixels[index];
                int pos = (x + 2) * 3;
                rgb[0] = (pixel >>> 16) & 0xff;
                rgb[1] = (pixel >>> 8) & 0xff;
                rgb[2] = pixel & 0xff;
                applyFilter(filter, rgb);
                float threshold = orderedOffset(dither, x, y);
                float red = clamp(rgb[0] + row[pos] + threshold);
                float green = clamp(rgb[1] + row[pos + 1] + threshold);
                float blue = clamp(rgb[2] + row[pos + 2] + threshold);
                int color = nearest(red, green, blue, filter == Filter.MONO);
                int ink = PALETTE[color];
                preview[index] = ink;
                int physical = physicalPixelIndex(x, y, rotation);
                packed[physical >>> 2] |= (byte) (color << (6 - 2 * (physical & 3)));

                float dr = red - ((ink >>> 16) & 0xff);
                float dg = green - ((ink >>> 8) & 0xff);
                float db = blue - (ink & 0xff);
                int dx = step * 3;
                switch (dither) {
                    case FLOYD_STEINBERG -> {
                        add(row, pos + dx, dr, dg, db, 7f / 16);
                        add(next, pos - dx, dr, dg, db, 3f / 16);
                        add(next, pos, dr, dg, db, 5f / 16);
                        add(next, pos + dx, dr, dg, db, 1f / 16);
                    }
                    case ATKINSON -> {
                        add(row, pos + dx, dr, dg, db, 1f / 8);
                        add(row, pos + 2 * dx, dr, dg, db, 1f / 8);
                        add(next, pos - dx, dr, dg, db, 1f / 8);
                        add(next, pos, dr, dg, db, 1f / 8);
                        add(next, pos + dx, dr, dg, db, 1f / 8);
                        add(last, pos, dr, dg, db, 1f / 8);
                    }
                    case JARVIS -> {
                        add(row, pos + dx, dr, dg, db, 7f / 48);
                        add(row, pos + 2 * dx, dr, dg, db, 5f / 48);
                        add(next, pos - 2 * dx, dr, dg, db, 3f / 48);
                        add(next, pos - dx, dr, dg, db, 5f / 48);
                        add(next, pos, dr, dg, db, 7f / 48);
                        add(next, pos + dx, dr, dg, db, 5f / 48);
                        add(next, pos + 2 * dx, dr, dg, db, 3f / 48);
                        add(last, pos - 2 * dx, dr, dg, db, 1f / 48);
                        add(last, pos - dx, dr, dg, db, 3f / 48);
                        add(last, pos, dr, dg, db, 5f / 48);
                        add(last, pos + dx, dr, dg, db, 3f / 48);
                        add(last, pos + 2 * dx, dr, dg, db, 1f / 48);
                    }
                    case NONE, BAYER_4X4, BAYER_8X8 -> {}
                    case R39_EXPERIMENT -> throw new IllegalStateException("已在前面处理");
                }
            }
            Arrays.fill(row, 0);
        }
        return new Result(packed, preview, rotation);
    }

    static int[] unpackPreview(byte[] packed, int rotation) {
        if (!validLength(packed.length)) throw new IllegalArgumentException("图片长度异常");
        boolean r39 = R39Photo.validLength(packed.length);
        int width = logicalWidth(rotation);
        int height = logicalHeight(rotation);
        int[] output = new int[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int pixel = physicalPixelIndex(x, y, rotation);
                output[y * width + x] = r39 ? R39Photo.pixel(packed, pixel)
                        : PALETTE[(packed[pixel >>> 2] >>> (6 - 2 * (pixel & 3))) & 3];
            }
        }
        return output;
    }

    static boolean validLength(int size) {
        return size == BYTE_COUNT || R39Photo.validLength(size);
    }

    // Matches display_rotation_map_point; each output row contains 192 bytes.
    static int physicalPixelIndex(int x, int y, int rotation) {
        return switch (rotation) {
            case 1 -> (HEIGHT - 1 - x) * WIDTH + y;
            case 2 -> (HEIGHT - 1 - y) * WIDTH + WIDTH - 1 - x;
            case 3 -> x * WIDTH + WIDTH - 1 - y;
            default -> y * WIDTH + x;
        };
    }

    private static int[] filterPixels(int[] pixels, Filter filter) {
        int[] output = new int[pixels.length];
        float[] rgb = new float[3];
        for (int i = 0; i < pixels.length; i++) {
            int pixel = pixels[i];
            rgb[0] = (pixel >>> 16) & 0xff;
            rgb[1] = (pixel >>> 8) & 0xff;
            rgb[2] = pixel & 0xff;
            applyFilter(filter, rgb);
            output[i] = 0xff000000 | (Math.round(clamp(rgb[0])) << 16)
                    | (Math.round(clamp(rgb[1])) << 8) | Math.round(clamp(rgb[2]));
        }
        return output;
    }

    private static void applyFilter(Filter filter, float[] rgb) {
        switch (filter) {
            case NONE -> {}
            case AUTO -> {
                rgb[0] = contrast(rgb[0], 1.14f);
                rgb[1] = contrast(rgb[1], 1.14f);
                rgb[2] = contrast(rgb[2], 1.14f);
                saturate(rgb, 1.14f);
                addLight(rgb, 3);
            }
            case VIVID -> {
                rgb[0] = contrast(rgb[0], 1.08f);
                rgb[1] = contrast(rgb[1], 1.08f);
                rgb[2] = contrast(rgb[2], 1.08f);
                saturate(rgb, 1.45f);
            }
            case CONTRAST -> {
                rgb[0] = contrast(rgb[0], 1.52f);
                rgb[1] = contrast(rgb[1], 1.52f);
                rgb[2] = contrast(rgb[2], 1.52f);
            }
            case WARM -> {
                saturate(rgb, 1.08f);
                rgb[0] += 16;
                rgb[1] += 5;
                rgb[2] -= 14;
            }
            case COOL -> {
                saturate(rgb, 0.95f);
                rgb[0] -= 10;
                rgb[1] += 2;
                rgb[2] += 12;
            }
            case MONO -> {
                float light = contrast(luma(rgb[0], rgb[1], rgb[2]), 1.18f);
                rgb[0] = light;
                rgb[1] = light;
                rgb[2] = light;
            }
            case FADE -> {
                rgb[0] = contrast(rgb[0], 0.8f) + 14;
                rgb[1] = contrast(rgb[1], 0.8f) + 14;
                rgb[2] = contrast(rgb[2], 0.8f) + 14;
                saturate(rgb, 0.72f);
            }
        }
        rgb[0] = clamp(rgb[0]);
        rgb[1] = clamp(rgb[1]);
        rgb[2] = clamp(rgb[2]);
    }

    private static float contrast(float value, float amount) {
        return (value - 128f) * amount + 128f;
    }

    private static float luma(float r, float g, float b) {
        return 0.299f * r + 0.587f * g + 0.114f * b;
    }

    private static void saturate(float[] rgb, float amount) {
        float light = luma(rgb[0], rgb[1], rgb[2]);
        rgb[0] = light + (rgb[0] - light) * amount;
        rgb[1] = light + (rgb[1] - light) * amount;
        rgb[2] = light + (rgb[2] - light) * amount;
    }

    private static void addLight(float[] rgb, float amount) {
        rgb[0] += amount;
        rgb[1] += amount;
        rgb[2] += amount;
    }

    private static float orderedOffset(Dither dither, int x, int y) {
        int value;
        int size;
        if (dither == Dither.BAYER_4X4) {
            value = BAYER_4[y & 3][x & 3];
            size = 16;
        } else if (dither == Dither.BAYER_8X8) {
            value = BAYER_8[y & 7][x & 7];
            size = 64;
        } else {
            return 0;
        }
        return ((value + 0.5f) / size - 0.5f) * 64f;
    }

    private static int[][] bayer(int size) {
        if (size == 1) return new int[][]{{0}};
        int half = size / 2;
        int[][] previous = bayer(half);
        int[][] matrix = new int[size][size];
        for (int y = 0; y < size; y++) {
            for (int x = 0; x < size; x++) {
                int quadrant = y < half ? (x < half ? 0 : 2) : (x < half ? 3 : 1);
                matrix[y][x] = previous[y % half][x % half] * 4 + quadrant;
            }
        }
        return matrix;
    }

    private static float clamp(float value) {
        return Math.max(0, Math.min(255, value));
    }

    private static int nearest(float r, float g, float b, boolean monoOnly) {
        float best = Float.POSITIVE_INFINITY;
        int bestColor = 0;
        int count = monoOnly ? 2 : PALETTE.length;
        for (int color = 0; color < count; color++) {
            int ink = PALETTE[color];
            float dr = r - ((ink >>> 16) & 0xff);
            float dg = g - ((ink >>> 8) & 0xff);
            float db = b - (ink & 0xff);
            float distance = dr * dr + dg * dg + db * db;
            if (distance < best) {
                best = distance;
                bestColor = color;
            }
        }
        return bestColor;
    }

    private static void add(float[] row, int start, float dr, float dg, float db, float weight) {
        row[start] += dr * weight;
        row[start + 1] += dg * weight;
        row[start + 2] += db * weight;
    }

    static int crc32(byte[] data) {
        CRC32 crc = new CRC32();
        crc.update(data);
        return (int) crc.getValue();
    }
}