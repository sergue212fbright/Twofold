package org.twofold.app;

import android.app.Activity;
import android.content.Context;
import android.graphics.*;
import android.os.Looper;
import android.view.*;
import android.widget.*;
import androidx.exifinterface.media.ExifInterface;
import org.json.*;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,qualifiers="w393dp-h851dp",instrumentedPackages={"org.twofold.app"})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class MomentPhotoViewTest {
    private ActivityController<Activity> controller;private Context context;private MomentPhotoView view;
    private int loads,errors,opens;
    static class Immediate extends AbstractExecutorService {
        boolean stopped;
        public void shutdown(){stopped=true;}public List<Runnable> shutdownNow(){stopped=true;return Collections.emptyList();}
        public boolean isShutdown(){return stopped;}public boolean isTerminated(){return stopped;}
        public boolean awaitTermination(long value,TimeUnit unit){return stopped;}public void execute(Runnable action){action.run();}
    }
    @Before public void setup(){controller=Robolectric.buildActivity(Activity.class).setup();context=controller.get();}
    @After public void cleanup(){if(view!=null)view.release();controller.pause().stop().destroy();}
    private Bitmap bitmap(int w,int h,int color){Bitmap b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);b.eraseColor(color);return b;}
    private JSONObject row(int main,String corner,boolean dimensions)throws Exception{
        JSONObject metadata=new JSONObject().put("layout",new JSONObject().put("main_photo",main).put("inset_corner",corner));
        if(dimensions)metadata.put("images",new JSONArray().put(new JSONObject().put("part","photo1").put("metadata",new JSONObject().put("width",600).put("height",800)))
            .put(new JSONObject().put("part","photo2").put("metadata",new JSONObject().put("width",800).put("height",600))));
        return new JSONObject().put("photo_count",2).put("locked",false).put("metadata",metadata);
    }
    private void mount(JSONObject row)throws Exception{
        int main=row.getJSONObject("metadata").getJSONObject("layout").getInt("main_photo");
        view=new MomentPhotoView(context,row,bitmap(main==1?600:800,main==1?800:600,Color.GREEN),()->{loads++;return new Bitmap[]{bitmap(600,800,Color.RED),bitmap(800,600,Color.BLUE)};},e->errors++,()->opens++,new Immediate());
        controller.get().setContentView(view);layout();
    }
    private void layout(){view.measure(View.MeasureSpec.makeMeasureSpec(600,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(900,View.MeasureSpec.EXACTLY));view.layout(0,0,600,900);}
    private void idle(){Shadows.shadowOf(Looper.getMainLooper()).idle();layout();}
    private void tap(float x,float y){long now=android.os.SystemClock.uptimeMillis();MotionEvent down=MotionEvent.obtain(now,now,MotionEvent.ACTION_DOWN,x,y,0),up=MotionEvent.obtain(now,now+20,MotionEvent.ACTION_UP,x,y,0);view.dispatchTouchEvent(down);view.dispatchTouchEvent(up);down.recycle();up.recycle();idle();}
    private void tapInset(){RectF r=view.insetBounds();assertFalse(r.isEmpty());tap(r.centerX(),r.centerY());}
    private int pixel(float x,float y){Bitmap rendered=bitmap(600,900,Color.BLACK);view.draw(new Canvas(rendered));int color=rendered.getPixel(Math.round(x),Math.round(y));rendered.recycle();return color;}
    private int center(){return pixel(300,450);}
    @Test public void tappingActualInsetSwapsBothWaysWithoutChangingSenderLayout()throws Exception{
        for(String corner:new String[]{"top_left","top_right","bottom_left","bottom_right"})for(int main:new int[]{1,2}){
            JSONObject row=row(main,corner,true);String original=row.toString();mount(row);
            assertEquals(main,view.mainPhoto());assertEquals(Color.GREEN,center());assertEquals(0,loads);
            tapInset();assertEquals(3-main,view.mainPhoto());assertEquals(1,loads);assertEquals(0,opens);
            assertEquals(main==1?Color.BLUE:Color.RED,center());
            RectF r=view.insetBounds();assertEquals(corner.endsWith("right"),r.centerX()>300);assertEquals(corner.startsWith("bottom"),r.centerY()>450);
            assertEquals(main==1?Color.RED:Color.BLUE,pixel(r.centerX(),r.centerY()));
            tapInset();assertEquals(main,view.mainPhoto());assertEquals(1,loads);assertEquals(main==1?Color.RED:Color.BLUE,center());assertEquals(original,row.toString());
            view.release();loads=0;
        }
    }
    @Test public void reopeningStartsInSenderLayoutAndNeverLoadsUntilRequested()throws Exception{
        JSONObject row=row(2,"bottom_right",true);mount(row);tapInset();assertEquals(1,view.mainPhoto());view.release();loads=0;
        mount(row);assertEquals(2,view.mainPhoto());assertEquals(0,loads);assertEquals(0,errors);
    }
    @Test public void mainPhotoOpensViewerWithoutSwapping()throws Exception{
        mount(row(1,"top_left",true));tap(300,450);assertEquals(1,opens);assertEquals(1,view.mainPhoto());assertEquals(0,loads);
    }
    @Test public void missingLegacyDimensionsCanBeLoadedWithoutChangingMain()throws Exception{
        mount(row(2,"top_right",false));assertTrue(view.insetBounds().isEmpty());view.prepare();idle();
        assertEquals(2,view.mainPhoto());assertEquals(1,loads);assertFalse(view.insetBounds().isEmpty());tapInset();assertEquals(1,view.mainPhoto());assertEquals(1,loads);
    }
    @Test public void lockedAndSingleMomentsNeverRequestHiddenOriginals()throws Exception{
        JSONObject row=row(1,"top_left",true).put("locked",true);mount(row);view.prepare();tap(30,150);
        assertTrue(view.insetBounds().isEmpty());assertEquals(0,loads);assertEquals(0,opens);
        assertThrows(IOException.class,()->MomentPhotoView.originals(context,row));
        view.release();row.put("locked",false).put("photo_count",1);mount(row);view.prepare();assertTrue(view.insetBounds().isEmpty());assertEquals(0,loads);
    }
    @Test public void failureKeepsOriginalPreviewAndOffersRetry()throws Exception{
        JSONObject row=row(1,"top_left",true);
        view=new MomentPhotoView(context,row,bitmap(600,800,Color.GREEN),()->{loads++;throw new IOException("fixture-only");},e->errors++,null,new Immediate());
        controller.get().setContentView(view);layout();tapInset();assertEquals(1,errors);assertEquals(1,view.mainPhoto());assertEquals(Color.GREEN,center());tapInset();assertEquals(2,errors);assertEquals(2,loads);
    }
    @Test public void closingDuringLoadDiscardsIncomingBitmaps()throws Exception{
        Bitmap a=bitmap(600,800,Color.RED),b=bitmap(800,600,Color.BLUE);JSONObject row=row(1,"top_left",true);
        view=new MomentPhotoView(context,row,bitmap(600,800,Color.GREEN),()->new Bitmap[]{a,b},e->errors++,null,new Immediate());controller.get().setContentView(view);layout();
        ImageButton target=(ImageButton)view.getChildAt(1);target.performClick();view.release();idle();assertTrue(a.isRecycled());assertTrue(b.isRecycled());assertEquals(0,errors);
    }
    @Test public void metadataRotationPlacesInsetUsingDisplayedDimensions()throws Exception{
        JSONObject row=row(1,"top_left",true);row.getJSONObject("metadata").getJSONArray("images").getJSONObject(1).getJSONObject("metadata").put("exif",new JSONObject().put("orientation",6));
        mount(row);RectF inset=view.insetBounds();assertEquals(600f/800f,inset.width()/inset.height(),0.01);
    }
    @Test public void jpegViewerDecodeHonorsExifAndPreservesOriginalBytes()throws Exception{
        File file=new File(context.getCacheDir(),"viewer-orientation.jpg");Bitmap original=bitmap(400,200,Color.RED);
        try(FileOutputStream out=new FileOutputStream(file)){original.compress(Bitmap.CompressFormat.JPEG,90,out);}original.recycle();
        ExifInterface exif=new ExifInterface(file);exif.setAttribute(ExifInterface.TAG_ORIENTATION,"6");exif.saveAttributes();byte[] bytes=Files.readAllBytes(file.toPath()),copy=bytes.clone();
        Bitmap decoded=ImageTools.scaled(bytes,300);assertEquals(150,decoded.getWidth());assertEquals(300,decoded.getHeight());decoded.recycle();assertArrayEquals(copy,bytes);assertArrayEquals(copy,Files.readAllBytes(file.toPath()));
    }
}
