package com.termux.app.mobile.files;

import android.content.Context;
import android.graphics.*;
import android.text.TextUtils;
import android.text.format.Formatter;
import android.view.*;
import android.widget.*;
import com.termux.R;
import java.util.List;
import static com.termux.app.mobile.ui.RelayUi.*;

final class FileTreeAdapter extends BaseAdapter {
    private final FileTree tree;
    private List<FileTree.Row> rows;

    FileTreeAdapter(FileTree tree) { this.tree = tree; rows = tree.rows(); }
    void reload() { rows = tree.rows(); notifyDataSetChanged(); }
    @Override public int getCount() { return rows.size(); }
    @Override public FileTree.Row getItem(int i) { return rows.get(i); }
    @Override public long getItemId(int i) { return i; }
    @Override public boolean areAllItemsEnabled() { return false; }
    @Override public boolean isEnabled(int i) {
        FileTree.Row r = getItem(i);
        return r.entry != null || tree.error(r.path);
    }

    @Override public View getView(int i, View old, ViewGroup parent) {
        Item item = old instanceof Item ? (Item) old : new Item(parent.getContext());
        item.bind(rows.get(i), tree);
        return item;
    }

    private static final class Item extends LinearLayout {
        private final TextView name, size;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();
        private final int blue, muted, border, surface;
        private int depth;
        private boolean directory, open, checked, note;

        Item(Context c) {
            super(c);
            setWillNotDraw(false);
            setGravity(Gravity.CENTER_VERTICAL);
            setMinimumHeight(dp(c,52));
            blue=color(c,R.color.mr_blue);
            muted=color(c,R.color.mr_secondary);
            border=color(c,R.color.mr_border);
            surface=color(c,R.color.mr_surface);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            name=text(c,"",15,R.color.mr_text,false);
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            name.setTextDirection(TEXT_DIRECTION_FIRST_STRONG);
            addView(name,new LayoutParams(0,-2,1));
            size=text(c,"",12,R.color.mr_secondary,false);
            size.setPadding(dp(c,6),0,0,0);
            addView(size);
        }

        void bind(FileTree.Row row, FileTree tree) {
            Context c=getContext();
            note=row.entry==null;
            directory=!note && row.entry.dir();
            open=directory && tree.expanded.contains(row.path);
            checked=!note && tree.selected.contains(row.path);
            boolean current=directory && row.path.equals(tree.folder);
            // Leave space for names and extensions even in narrow split-screen windows.
            depth=Math.min(getResources().getConfiguration().screenWidthDp < 340 ? 3 : 5,row.depth);
            int inset=depth*15;
            setPadding(dp(c,inset+(note?28:58)),dp(c,9),dp(c,note||directory?14:40),dp(c,9));
            setBackgroundColor(current||checked?color(c,R.color.mr_blue_soft):surface);
            String title=note ? row.note + (tree.permissionDenied(row.path) ? " · 查看解决办法"
                    : tree.error(row.path) ? " · 点按重试" : "") : row.entry.name;
            name.setSingleLine(!note);
            name.setEllipsize(note ? null : TextUtils.TruncateAt.MIDDLE);
            name.setText(title);
            name.setTypeface(Typeface.create(directory?"sans-serif-medium":"sans-serif",Typeface.NORMAL));
            name.setTextColor(note?(tree.error(row.path)?color(c,R.color.mr_danger):muted)
                :current||checked?blue:color(c,R.color.mr_text));
            String detail=note||directory||row.entry.size<0?"":Formatter.formatShortFileSize(c,row.entry.size);
            size.setText(detail);
            size.setVisibility(detail.isEmpty()?GONE:VISIBLE);
            setContentDescription(title+(note?"":directory?(open?"，已展开":"，已收起")
                    :"，"+detail+(checked?"，已选择":"，未选择")));
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float d=getResources().getDisplayMetrics().density;
            float w=getWidth()/d, h=getHeight()/d;
            canvas.save();
            canvas.scale(d,d);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1);
            paint.setColor(border);
            for(int i=0;i<depth;i++) canvas.drawLine(15+i*15,0,15+i*15,h,paint);
            canvas.translate(depth*15,h/2);
            if (!note) {
                paint.setStrokeWidth(1.65f);
                if(directory) {
                    paint.setColor(open?blue:muted);
                    path.rewind();
                    if(open){path.moveTo(11,-2);path.lineTo(15,2);path.lineTo(19,-2);}
                    else {path.moveTo(13,-4);path.lineTo(17,0);path.lineTo(13,4);}
                    canvas.drawPath(path,paint);
                    paint.setStyle(Paint.Style.FILL);
                    paint.setColor(blue);
                    canvas.drawRoundRect(27,-9,38,-1,2,2,paint);
                    canvas.drawRoundRect(27,-6.5f,49,8,2,2,paint);
                    paint.setColor(surface);
                    paint.setAlpha(75);
                    canvas.drawRoundRect(27,-4,49,8,2,2,paint);
                } else {
                    paint.setColor(muted);
                    path.rewind();
                    path.moveTo(31,-10);path.lineTo(40,-10);path.lineTo(46,-4);path.lineTo(46,10);
                    path.lineTo(31,10);path.close();path.moveTo(40,-10);path.lineTo(40,-4);path.lineTo(46,-4);
                    canvas.drawPath(path,paint);
                    canvas.drawLine(35,1,42,1,paint);
                    canvas.drawLine(35,5,40,5,paint);
                    float x=w-20-depth*15;
                    paint.setColor(checked?blue:muted);
                    paint.setStyle(checked?Paint.Style.FILL:Paint.Style.STROKE);
                    if(!checked) paint.setAlpha(130);
                    canvas.drawCircle(x,0,9,paint);
                    if(checked){
                        paint.setColor(surface);
                        paint.setStyle(Paint.Style.STROKE);
                        canvas.drawLine(x-4,0,x-1,3,paint);
                        canvas.drawLine(x-1,3,x+4,-3,paint);
                    }
                }
            }
            canvas.restore();
        }
    }
}
