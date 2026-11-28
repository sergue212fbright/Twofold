package org.twofold.app;

import android.content.Context;
import android.graphics.*;
import android.os.*;
import android.view.*;
import android.widget.*;
import org.json.*;
import java.io.IOException;
import java.util.concurrent.*;

/** A local viewing choice. Sender metadata, cached preview, uploads and widget never change. */
final class MomentPhotoView extends FrameLayout {
    interface PhotoSource { Bitmap[] load() throws Exception; }
    interface Failure { void show(Exception error); }
    private final JSONObject row;
    private final String corner;
    private final int senderMain;
    private int main;
    private Bitmap preview,first,second;
    private final PhotoSource source;
    private final Failure failure;
    private final ExecutorService jobs;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final PhotoCanvas canvas;
    private final ImageButton inset;
    private final ProgressBar progress;
    private boolean loading,released;

    MomentPhotoView(Context context,JSONObject row,Bitmap preview,PhotoSource source,Failure failure,Runnable open){
        this(context,row,preview,source,failure,open,Executors.newSingleThreadExecutor());
    }
    MomentPhotoView(Context context,JSONObject row,Bitmap preview,PhotoSource source,Failure failure,Runnable open,ExecutorService jobs){
        super(context);this.row=row;this.preview=preview;this.source=source;this.failure=failure;this.jobs=jobs;
        JSONObject meta=row.optJSONObject("metadata"),layout=meta==null?null:meta.optJSONObject("layout");
        senderMain=layout!=null&&layout.optInt("main_photo")==2?2:1;main=senderMain;
        String position=layout==null?"top_left":layout.optString("inset_corner","top_left");
        corner=position.matches("(top|bottom)_(left|right)")?position:"top_left";
        canvas=new PhotoCanvas(context);addView(canvas,new LayoutParams(-1,-1));
        canvas.setContentDescription(open==null?"Moment photo":"Open moment");
        if(open!=null&&!row.optBoolean("locked"))canvas.setOnClickListener(v->open.run());
        inset=new ImageButton(context);inset.setBackgroundColor(Color.TRANSPARENT);inset.setPadding(0,0,0,0);
        inset.setContentDescription("Enlarge small photo");inset.setOnClickListener(v->swap());
        addView(inset,new LayoutParams(1,1));
        progress=new ProgressBar(context);progress.setContentDescription("Loading photos");
        LayoutParams spinner=new LayoutParams(dp(36),dp(36),Gravity.CENTER);addView(progress,spinner);progress.setVisibility(GONE);
        updateInset();
    }
    private int dp(int value){return Math.round(value*getResources().getDisplayMetrics().density);}
    private boolean pair(){return !row.optBoolean("locked")&&row.optInt("photo_count")==2;}
    int mainPhoto(){return main;}
    private Bitmap large(){return main==1?first:second;}
    private Bitmap small(){return main==1?second:first;}
    private RectF photoBounds(){
        Bitmap image=large()!=null?large():preview;
        if(image==null||getWidth()==0||getHeight()==0)return new RectF();
        float scale=Math.min((float)getWidth()/image.getWidth(),(float)getHeight()/image.getHeight());
        float w=image.getWidth()*scale,h=image.getHeight()*scale;
        return new RectF((getWidth()-w)/2,(getHeight()-h)/2,(getWidth()+w)/2,(getHeight()+h)/2);
    }
    private int[] smallDimensions(){
        Bitmap other=small();if(other!=null)return new int[]{other.getWidth(),other.getHeight()};
        JSONObject meta=row.optJSONObject("metadata");JSONArray images=meta==null?null:meta.optJSONArray("images");
        if(images!=null)for(int i=0;i<images.length();i++){
            JSONObject item=images.optJSONObject(i);if(item==null||!("photo"+(3-main)).equals(item.optString("part")))continue;
            JSONObject details=item.optJSONObject("metadata");if(details==null)continue;
            int w=details.optInt("width"),h=details.optInt("height");JSONObject exif=details.optJSONObject("exif");
            int orientation=exif==null?1:exif.optInt("orientation",1);
            if(orientation>=5&&orientation<=8){int tmp=w;w=h;h=tmp;}
            if(w>0&&h>0)return new int[]{w,h};
        }
        return null;
    }
    RectF insetBounds(){
        RectF photo=photoBounds();Bitmap image=large()!=null?large():preview;int[] dimensions=smallDimensions();
        if(!pair()||image==null||photo.isEmpty()||dimensions==null)return new RectF();
        RectF r=ImageTools.insetRect(image.getWidth(),image.getHeight(),dimensions[0],dimensions[1],corner);
        float scale=photo.width()/image.getWidth();
        return new RectF(photo.left+r.left*scale,photo.top+r.top*scale,photo.left+r.right*scale,photo.top+r.bottom*scale);
    }
    private void updateInset(){
        RectF r=insetBounds();inset.setVisibility(r.isEmpty()?GONE:VISIBLE);inset.setEnabled(!loading&&!released);
        if(!r.isEmpty()){
            float w=Math.max(dp(48),r.width()),h=Math.max(dp(48),r.height());
            LayoutParams p=(LayoutParams)inset.getLayoutParams();int width=Math.round(w),height=Math.round(h);
            int left=Math.max(0,Math.min(getWidth()-width,Math.round(r.centerX()-w/2)));
            int top=Math.max(0,Math.min(getHeight()-height,Math.round(r.centerY()-h/2)));
            if(p.width!=width||p.height!=height||p.leftMargin!=left||p.topMargin!=top){p.width=width;p.height=height;p.leftMargin=left;p.topMargin=top;inset.setLayoutParams(p);}
        }
    }
    @Override protected void onSizeChanged(int w,int h,int oldW,int oldH){super.onSizeChanged(w,h,oldW,oldH);updateInset();}
    @Override protected void onLayout(boolean changed,int left,int top,int right,int bottom){
        super.onLayout(changed,left,top,right,bottom);updateInset();
        // Keep the touch target aligned in this pass, including the first layout after resize.
        if(inset.getVisibility()==VISIBLE){
            LayoutParams p=(LayoutParams)inset.getLayoutParams();
            inset.measure(MeasureSpec.makeMeasureSpec(p.width,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(p.height,MeasureSpec.EXACTLY));
            inset.layout(p.leftMargin,p.topMargin,p.leftMargin+p.width,p.topMargin+p.height);
        }
    }
    private void swap(){
        if(released||loading||!pair())return;
        if(first!=null&&second!=null){main=3-main;updateInset();canvas.invalidate();inset.announceForAccessibility("Small photo enlarged");}
        else load(true);
    }
    // Old moments may lack image dimensions. Opening their viewer discovers the real inset.
    void prepare(){if(pair()&&smallDimensions()==null)load(false);}
    private void load(boolean swapWhenReady){
        if(loading||released||!pair())return;
        loading=true;updateInset();progress.setVisibility(VISIBLE);
        jobs.execute(()->{
            try{
                Bitmap[] photos=source.load();
                handler.post(()->{
                    if(released){recycle(photos);return;}
                    first=photos[0];second=photos[1];main=swapWhenReady?3-main:senderMain;
                    loading=false;progress.setVisibility(GONE);updateInset();canvas.invalidate();
                });
            }catch(Exception e){handler.post(()->{if(released)return;loading=false;progress.setVisibility(GONE);updateInset();failure.show(e);});}
        });
    }
    static Bitmap[] originals(Context context,JSONObject row)throws Exception{
        if(row.optBoolean("locked")||row.optInt("photo_count")!=2)throw new IOException("Share your moment to reveal these photos.");
        JSONObject account=Vault.load(context);
        if(account==null||!account.optBoolean("enrolled"))throw new IOException("Pair this phone first.");
        Bitmap[] result=new Bitmap[2];
        try{
            for(int i=0;i<2;i++){
                if(Thread.currentThread().isInterrupted())throw new InterruptedException();
                result[i]=ImageTools.scaled(Api.media(account,row.getString("id"),"photo"+(i+1)),1600);
            }
            JSONObject current=Vault.load(context);
            if(current==null||!current.optBoolean("enrolled")||!account.getString("token").equals(current.optString("token"))||!account.getString("server").equals(current.optString("server")))throw new IOException("Pairing changed. Reopen the moment.");
            return result;
        }catch(Exception e){recycle(result);throw e;}
    }
    static void recycle(Bitmap[] images){for(Bitmap image:images)if(image!=null&&!image.isRecycled())image.recycle();}
    void release(){
        if(released)return;released=true;jobs.shutdownNow();recycle(new Bitmap[]{preview,first,second});preview=null;first=null;second=null;
    }
    @Override protected void onDetachedFromWindow(){release();super.onDetachedFromWindow();}
    private final class PhotoCanvas extends View {
        private final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
        PhotoCanvas(Context c){super(c);}
        @Override protected void onDraw(Canvas output){
            super.onDraw(output);if(released)return;
            RectF photo=photoBounds();Bitmap image=large()!=null?large():preview;if(image==null)return;
            output.drawBitmap(image,null,photo,paint);
            if(small()!=null){
                RectF r=insetBounds();float border=Math.max(dp(1),photo.width()/240),radius=Math.max(dp(2),photo.width()/80);
                RectF frame=new RectF(r);frame.inset(-border,-border);paint.setColor(Color.WHITE);output.drawRoundRect(frame,radius+border,radius+border,paint);
                Path clip=new Path();clip.addRoundRect(r,radius,radius,Path.Direction.CW);output.save();output.clipPath(clip);
                output.drawBitmap(small(),null,r,paint);output.restore();
            }
        }
    }
}
