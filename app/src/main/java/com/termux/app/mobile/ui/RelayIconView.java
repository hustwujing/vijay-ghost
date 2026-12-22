package com.termux.app.mobile.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.view.View;
import com.termux.R;

/** Small original line icons; no font-dependent emoji or platform glyphs. */
public final class RelayIconView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final String icon;
    private final int color;
    public RelayIconView(Context context, String icon, int color) {
        super(context); this.icon=icon; this.color=color;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.save(); float size=Math.min(getWidth()-getPaddingLeft()-getPaddingRight(),getHeight()-getPaddingTop()-getPaddingBottom());
        canvas.translate(getPaddingLeft()+(getWidth()-getPaddingLeft()-getPaddingRight()-size)/2f,
            getPaddingTop()+(getHeight()-getPaddingTop()-getPaddingBottom()-size)/2f);
        canvas.scale(size/32f,size/32f); canvas.translate(4,4);
        paint.setColor(color); paint.setStrokeWidth(1.65f); paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND); paint.setStrokeJoin(Paint.Join.ROUND);
        if("search".equals(icon)){canvas.drawCircle(10,10,7,paint);line(canvas,15,15,21,21);}
        else if("network".equals(icon)){canvas.drawArc(2,4,22,22,220,100,false,paint);canvas.drawArc(6,9,18,21,220,100,false,paint);paint.setStyle(Paint.Style.FILL);canvas.drawCircle(12,19,1.5f,paint);}
        else if("battery".equals(icon)){canvas.drawRoundRect(2,6,20,18,2,2,paint);line(canvas,22,10,22,14);line(canvas,6,9,6,15);line(canvas,10,9,10,15);line(canvas,14,9,14,15);}
        else if("bell".equals(icon)){Path p=new Path();p.moveTo(4,18);p.lineTo(7,14);p.lineTo(7,9);p.cubicTo(7,2,17,2,17,9);p.lineTo(17,14);p.lineTo(20,18);p.close();canvas.drawPath(p,paint);canvas.drawArc(9,18,15,23,0,180,false,paint);}
        else if("globe".equals(icon)){canvas.drawCircle(12,12,9,paint);canvas.drawOval(8,3,16,21,paint);line(canvas,3,12,21,12);}
        else if ("clock".equals(icon)) {
            canvas.drawCircle(12,12,9,paint);line(canvas,12,7,12,12);line(canvas,12,12,16,14);
        } else if ("backup".equals(icon)) {
            canvas.drawRoundRect(4,8,20,21,2,2,paint);canvas.drawRoundRect(2,3,22,8,1,1,paint);line(canvas,9,12,15,12);
        } else if ("update".equals(icon)) {
            line(canvas,12,3,12,15);line(canvas,7,10,12,15);line(canvas,12,15,17,10);
            line(canvas,4,16,4,20);line(canvas,4,20,20,20);line(canvas,20,20,20,16);
        } else if ("diagnostics".equals(icon)) {
            Path p=new Path();p.moveTo(2,12);p.lineTo(7,12);p.lineTo(10,4);p.lineTo(14,20);
            p.lineTo(17,12);p.lineTo(22,12);canvas.drawPath(p,paint);
        } else if ("plus".equals(icon)) { line(canvas,12,5,12,19); line(canvas,5,12,19,12); }
        else if ("back".equals(icon)) { line(canvas,14,5,7,12); line(canvas,7,12,14,19); }
        else if ("more".equals(icon)) { paint.setStyle(Paint.Style.FILL); for(int x=5;x<=19;x+=7) canvas.drawCircle(x,12,1.4f,paint); }
        else if ("settings".equals(icon)) {
            canvas.drawCircle(12,12,6.4f,paint); canvas.drawCircle(12,12,2.4f,paint);
            for(int i=0;i<8;i++){canvas.save();canvas.rotate(i*45,12,12);line(canvas,12,3.2f,12,5.5f);canvas.restore();}
        } else if ("phone".equals(icon)) { canvas.drawRoundRect(6,2,18,22,3,3,paint); line(canvas,10,18,14,18); }
        else if ("terminal".equals(icon)) { canvas.drawRoundRect(2,4,22,20,3,3,paint);line(canvas,6,9,9,12);line(canvas,9,12,6,15);line(canvas,12,15,17,15); }
        else if ("shield".equals(icon)) {
            Path p=new Path();p.moveTo(12,2);p.lineTo(21,6);p.lineTo(20,14);p.quadTo(18,20,12,23);p.quadTo(6,20,4,14);p.lineTo(3,6);p.close();canvas.drawPath(p,paint);
            line(canvas,8,12,11,15);line(canvas,11,15,17,9);
        } else if ("key".equals(icon)) {canvas.drawCircle(8,8,4.5f,paint);line(canvas,11.3f,11.3f,21,21);line(canvas,16,16,19,13);}
        else { canvas.drawRoundRect(3,3,21,11,2,2,paint);canvas.drawRoundRect(3,14,21,22,2,2,paint);line(canvas,7,7,8,7);line(canvas,7,18,8,18);line(canvas,16,7,18,7);line(canvas,16,18,18,18); }
        canvas.restore();
    }
    private void line(Canvas c,float a,float b,float x,float y){c.drawLine(a,b,x,y,paint);}
}
