package org.twofold.app;

import android.content.*;
import android.graphics.*;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import java.io.*;
import java.util.*;
import static org.junit.Assert.*;

/** Exercise the real original loader/decoder with isolated authenticated media responses. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,instrumentedPackages={"org.twofold.app"},shadows={ViewerOriginalsTest.FakeVault.class,ViewerOriginalsTest.FakeApi.class})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class ViewerOriginalsTest {
    @Implements(value=Vault.class,isInAndroidSdk=false)
    public static class FakeVault {
        static JSONObject account;
        @Implementation public static JSONObject load(Context c)throws Exception{return new JSONObject(account.toString());}
    }
    @Implements(value=Api.class,isInAndroidSdk=false)
    public static class FakeApi {
        static List<String> calls=new ArrayList<>();static byte[] one,two;static int mode;
        @Implementation public static byte[] media(JSONObject config,String id,String part)throws Exception{
            assertEquals("fixture-only",config.getString("token"));assertEquals("https://example.invalid",config.getString("server"));calls.add(part);
            if(part.equals("photo2")){
                if(mode==1)throw new Api.Failure(403,"Share your moment to reveal this photo (HTTP 403).");
                if(mode==2)FakeVault.account.put("token","replacement-fixture");
                return two;
            }
            assertEquals("photo1",part);return one;
        }
    }
    private Context context;private JSONObject row;
    private byte[] jpeg(int width,int height,int color){Bitmap b=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888);b.eraseColor(color);ByteArrayOutputStream out=new ByteArrayOutputStream();assertTrue(b.compress(Bitmap.CompressFormat.JPEG,90,out));b.recycle();return out.toByteArray();}
    @Before public void setup()throws Exception{
        context=RuntimeEnvironment.getApplication();FakeVault.account=new JSONObject().put("server","https://example.invalid").put("token","fixture-only").put("enrolled",true);
        FakeApi.calls.clear();FakeApi.mode=0;FakeApi.one=jpeg(400,600,Color.RED);FakeApi.two=jpeg(600,400,Color.BLUE);
        row=new JSONObject().put("id",UUID.randomUUID().toString()).put("photo_count",2).put("locked",false);
    }
    @Test public void originalsLoadSeparatelyAndKeepJpegBytesUntouched()throws Exception{
        byte[] one=FakeApi.one.clone(),two=FakeApi.two.clone();Bitmap[] photos=MomentPhotoView.originals(context,row);
        assertEquals(Arrays.asList("photo1","photo2"),FakeApi.calls);assertEquals(400,photos[0].getWidth());assertEquals(600,photos[1].getWidth());
        assertTrue(Color.red(photos[0].getPixel(100,100))>240);assertTrue(Color.blue(photos[1].getPixel(100,100))>240);
        assertArrayEquals(one,FakeApi.one);assertArrayEquals(two,FakeApi.two);MomentPhotoView.recycle(photos);
    }
    @Test public void secondOriginalGateFailureNeverReturnsAPartialPair()throws Exception{
        FakeApi.mode=1;Api.Failure failure=assertThrows(Api.Failure.class,()->MomentPhotoView.originals(context,row));assertEquals(403,failure.status);assertEquals(Arrays.asList("photo1","photo2"),FakeApi.calls);
    }
    @Test public void credentialsChangingDuringDownloadDiscardThePair()throws Exception{
        FakeApi.mode=2;IOException failure=assertThrows(IOException.class,()->MomentPhotoView.originals(context,row));assertTrue(failure.getMessage().contains("Pairing changed"));
    }
}
