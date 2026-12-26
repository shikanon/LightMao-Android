package dev.lightmao.remote;

import android.content.ContentResolver;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.hardware.Camera;
import android.net.Uri;
import android.os.Bundle;
import android.view.*;
import android.widget.*;

import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@SuppressWarnings("deprecation")
public class ScanActivity extends MaoActivity implements SurfaceHolder.Callback {
    private Camera camera;
    private SurfaceView preview;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();

    static String readImage(ContentResolver resolver, Uri uri) throws Remote.Failure {
        if (!"content".equals(uri.getScheme())) throw new Remote.Failure("请选择相册中的图片");
        try {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            try (InputStream in = resolver.openInputStream(uri)) {
                BitmapFactory.decodeStream(in, null, options);
            }
            options.inJustDecodeBounds = false;
            options.inSampleSize = 1;
            while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 2048)
                options.inSampleSize *= 2;
            try (InputStream in = resolver.openInputStream(uri)) {
                Bitmap bitmap = BitmapFactory.decodeStream(in, null, options);
                if (bitmap == null) throw new IllegalArgumentException();
                int w = bitmap.getWidth(), h = bitmap.getHeight();
                int[] pixels = new int[w * h];
                bitmap.getPixels(pixels, 0, w, 0, 0, w, h);
                bitmap.recycle();
                return new QRCodeReader()
                        .decode(
                                new BinaryBitmap(
                                        new HybridBinarizer(new RGBLuminanceSource(w, h, pixels))))
                        .getText();
            }
        } catch (Exception e) {
            throw new Remote.Failure("未识别到二维码，请选择清晰的配对截图");
        }
    }

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(Color.BLACK);
        preview = new SurfaceView(this);
        preview.getHolder().addCallback(this);
        frame.addView(preview);
        getWindow().getDecorView().setSystemUiVisibility(0);
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setNavigationBarColor(Color.BLACK);
        frame.addView(new View(this) {
            final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

            @Override
            protected void onDraw(Canvas canvas) {
                int w = getWidth(), h = getHeight();
                float half = Math.min(w * .36f, h * .26f);
                float x = w / 2f, y = h / 2f;
                canvas.save();
                canvas.clipOutRect(x - half, y - half, x + half, y + half);
                canvas.drawColor(0x99000000);
                canvas.restore();
                paint.setColor(Color.WHITE);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(dp(3));
                paint.setStrokeCap(Paint.Cap.ROUND);
                for (int n = 0; n < 4; n++) {
                    canvas.drawLine(x - half, y - half, x - half + dp(26), y - half, paint);
                    canvas.drawLine(x - half, y - half, x - half, y - half + dp(26), paint);
                    canvas.rotate(90, x, y);
                }
            }
        });
        TextView hint = centered("对准电脑上的轻喵配对二维码", 16, Color.WHITE, true);
        FrameLayout.LayoutParams top = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP);
        top.topMargin = dp(64);
        frame.addView(hint, top);
        TextView close = centered("取消扫描", 16, Color.WHITE, true);
        clickable(close, 0x66444444, 26, this::finish);
        FrameLayout.LayoutParams bottom = new FrameLayout.LayoutParams(
                dp(148), dp(52), Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        bottom.bottomMargin = dp(52);
        frame.addView(close, bottom);
        setContentView(frame);
    }

    private void open() {
        if (camera != null || !preview.getHolder().getSurface().isValid()) return;
        try {
            camera = Camera.open();
            Camera.Parameters p = camera.getParameters();
            Camera.Size best = p.getPreviewSize();
            for (Camera.Size s : p.getSupportedPreviewSizes())
                if (Math.abs(s.width - 1280) < Math.abs(best.width - 1280)) best = s;
            p.setPreviewSize(best.width, best.height);
            if (p.getSupportedFocusModes()
                    .contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))
                p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
            camera.setParameters(p);
            camera.setDisplayOrientation(90);
            int w = getResources().getDisplayMetrics().widthPixels;
            preview.setLayoutParams(
                    new FrameLayout.LayoutParams(w, w * best.width / best.height, Gravity.CENTER));
            camera.setPreviewDisplay(preview.getHolder());
            camera.startPreview();
            scan();
        } catch (Exception e) {
            Toast.makeText(this, "无法打开相机，请粘贴配对码", Toast.LENGTH_LONG).show();
            finish();
        }
    }

    private void scan() {
        camera.setOneShotPreviewCallback(
                (bytes, source) -> {
                    if (source != camera || bytes == null) return;
                    Camera.Size size = source.getParameters().getPreviewSize();
                    worker.execute(
                            () -> {
                                String result = null;
                                try {
                                    LuminanceSource y =
                                            new PlanarYUVLuminanceSource(
                                                    bytes,
                                                    size.width,
                                                    size.height,
                                                    0,
                                                    0,
                                                    size.width,
                                                    size.height,
                                                    false);
                                    result =
                                            new QRCodeReader()
                                                    .decode(
                                                            new BinaryBitmap(
                                                                    new HybridBinarizer(y)))
                                                    .getText();
                                } catch (ReaderException ignored) {
                                }
                                String code = result;
                                runOnUiThread(
                                        () -> {
                                            if (source != camera || isFinishing()) return;
                                            if (code == null) {
                                                scan();
                                                return;
                                            }
                                            setResult(
                                                    RESULT_OK, new Intent().putExtra("code", code));
                                            finish();
                                        });
                            });
                });
    }

    private void release() {
        if (camera != null) {
            camera.release();
            camera = null;
        }
    }

    @Override
    public void surfaceCreated(SurfaceHolder h) {
        open();
    }

    @Override
    public void surfaceChanged(SurfaceHolder h, int f, int w, int height) {}

    @Override
    public void surfaceDestroyed(SurfaceHolder h) {
        release();
    }

    @Override
    protected void onPause() {
        release();
        super.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        open();
    }

    @Override
    protected void onDestroy() {
        worker.shutdownNow();
        super.onDestroy();
    }
}
