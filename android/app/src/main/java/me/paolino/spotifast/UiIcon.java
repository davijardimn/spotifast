package me.paolino.spotifast;

import android.graphics.*;
import android.graphics.drawable.Drawable;

final class UiIcon extends Drawable {
    private final String name;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

    UiIcon(String name, int color) {
        this.name = name;
        paint.setColor(color);
        paint.setStrokeWidth(1.8f);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeCap(Paint.Cap.ROUND);
    }

    @Override public void draw(Canvas canvas) {
        int checkpoint = canvas.save();
        canvas.translate(getBounds().left, getBounds().top);
        canvas.scale(getBounds().width() / 24f, getBounds().height() / 24f);
        paint.setStyle(Paint.Style.STROKE);
        switch (name) {
            case "home": shape(canvas, 3,10, 12,3, 21,10, 21,21, 15,21, 15,14, 9,14, 9,21, 3,21, 3,10); break;
            case "search": canvas.drawCircle(10,10,6,paint); shape(canvas, 15,15, 21,21); break;
            case "library": shape(canvas, 4,4, 4,20); shape(canvas, 9,6, 9,20);
                shape(canvas, 14,5, 14,20); shape(canvas, 18,6, 22,20); break;
            case "settings": canvas.drawCircle(12,12,7,paint); canvas.drawCircle(12,12,2.5f,paint);
                for (int i = 0; i < 8; i++) {
                    canvas.rotate(45,12,12);
                    canvas.drawLine(12,2,12,5,paint);
                }
                break;
            case "back": shape(canvas, 15,5, 8,12, 15,19); break;
            case "down": shape(canvas, 5,9, 12,16, 19,9); break;
            case "next": paint.setStyle(Paint.Style.FILL); shape(canvas, 5,4, 17,12, 5,20, 5,4);
                canvas.drawRect(18,4,20,20,paint); break;
            case "previous": paint.setStyle(Paint.Style.FILL); shape(canvas, 19,4, 7,12, 19,20, 19,4);
                canvas.drawRect(4,4,6,20,paint); break;
            case "pause": paint.setStyle(Paint.Style.FILL);
                canvas.drawRoundRect(6,4,10,20,1,1,paint); canvas.drawRoundRect(14,4,18,20,1,1,paint); break;
            case "play": paint.setStyle(Paint.Style.FILL); shape(canvas, 7,4, 20,12, 7,20, 7,4); break;
            case "wave":
                for (int i = 0; i < 5; i++) {
                    int h = new int[]{6,12,18,11,6}[i];
                    canvas.drawLine(4 + 4*i, 12-h/2f, 4+4*i, 12+h/2f, paint);
                }
                break;
        }
        canvas.restoreToCount(checkpoint);
    }

    private void shape(Canvas canvas, float... coordinates) {
        Path path = new Path();
        path.moveTo(coordinates[0], coordinates[1]);
        for (int i = 2; i < coordinates.length; i += 2) path.lineTo(coordinates[i], coordinates[i+1]);
        canvas.drawPath(path, paint);
    }

    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
