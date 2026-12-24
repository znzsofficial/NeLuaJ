package com.nekolaska.config;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import com.nekolaska.layout.ImageAsset;
import java.io.IOException;
import java.io.InterruptedIOException;

/** One bounded decoder for the layout loader, IDE image picker and APK icon check.
 * Dimensions and MIME are those of the encoded image, not its sampled preview. */
public final class ProjectBitmap {
    public final Bitmap bitmap;
    public final int width, height;
    public final String extension;

    private ProjectBitmap(Bitmap bitmap, int width, int height, String extension) {
        this.bitmap = bitmap;
        this.width = width;
        this.height = height;
        this.extension = extension;
    }

    public boolean canBeIcon() {
        return extension.equals("png") && width <= 2048 && height <= 2048;
    }

    public static ProjectBitmap decode(byte[] bytes, int pixels) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        if (bytes.length == 0 || bytes.length > ImageAsset.MAX_BYTES) throw new IOException("图片为空或超过 4 MiB");
        var opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
        final String extension;
        if ("image/png".equals(opts.outMimeType)) extension = "png";
        else if ("image/jpeg".equals(opts.outMimeType)) extension = "jpg";
        else if ("image/webp".equals(opts.outMimeType)) extension = "webp";
        else throw new IOException("仅支持 PNG、JPEG 和 WebP 图片");
        int width = opts.outWidth, height = opts.outHeight;
        opts.inSampleSize = ImageAsset.sample(width, height, pixels);
        opts.inJustDecodeBounds = false;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
        Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
        // Native decoding may finish after the owning page cancels its task.
        if (Thread.currentThread().isInterrupted()) {
            if (bitmap != null) bitmap.recycle();
            throw new InterruptedIOException();
        }
        if (bitmap == null) throw new IOException("图片无法解码");
        if (bitmap.getAllocationByteCount() > pixels * 4) {
            bitmap.recycle();
            throw new IOException("图片超过解码上限");
        }
        return new ProjectBitmap(bitmap, width, height, extension);
    }
}
