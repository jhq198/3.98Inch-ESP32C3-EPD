package com.epd.calendar;

import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.ColorSpace;
import android.graphics.ImageDecoder;
import android.net.Uri;

import java.io.IOException;

final class ImageEditor {
    static Bitmap load(ContentResolver resolver, Uri uri) throws IOException {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri),
                (decoder, info, ignored) -> {
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                    decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB));
                    int width = info.getSize().getWidth();
                    int height = info.getSize().getHeight();
                    float scale = Math.min(1f, 2304f / Math.max(width, height));
                    decoder.setTargetSize(Math.max(1, Math.round(width * scale)),
                            Math.max(1, Math.round(height * scale)));
                });
    }

    static PhotoCodec.Result render(Bitmap source, PhotoEditorView.EditorState state,
                                    int deviceRotation, PhotoCodec.Dither dither,
                                    PhotoCodec.Filter filter) {
        int width = PhotoCodec.logicalWidth(deviceRotation);
        int height = PhotoCodec.logicalHeight(deviceRotation);
        Bitmap resized = PhotoEditorView.renderTarget(source, state, width, height);
        try {
            int[] input = new int[width * height];
            resized.getPixels(input, 0, width, 0, 0, width, height);
            return PhotoCodec.convert(input, deviceRotation, dither, filter);
        } finally {
            resized.recycle();
        }
    }

    static Bitmap preview(int[] pixels, int rotation) {
        return Bitmap.createBitmap(pixels, PhotoCodec.logicalWidth(rotation),
                PhotoCodec.logicalHeight(rotation), Bitmap.Config.ARGB_8888);
    }
}