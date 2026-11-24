package org.twofold.app;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.graphics.*;
import android.location.*;
import android.os.*;
import android.widget.Switch;
import androidx.exifinterface.media.ExifInterface;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.*;
import org.robolectric.shadows.*;
import org.robolectric.util.ReflectionHelpers;
import java.io.*;
import java.time.Duration;
import java.util.UUID;
import static org.junit.Assert.*;

/** Foreground provider lifecycle and shutter policy; hardware is not simulated. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,shadows={ExperienceTest.FakeVault.class})
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class CameraRegressionTest {
    private Context context;private LocationManager manager;private ShadowLocationManager locations;
    private ActivityController<CameraActivity> controller;
    @Before public void setup()throws Exception{
        context=RuntimeEnvironment.getApplication();ExperienceTest.FakeVault.account=new JSONObject().put("name","Alex").put("enrolled",true);
        Vault.prefs(context).edit().clear().putBoolean("preserve_metadata",true).putBoolean("camera_geotag",true).commit();
        Shadows.shadowOf((Application)context).denyPermissions(Manifest.permission.CAMERA,Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION);
        manager=context.getSystemService(LocationManager.class);locations=Shadows.shadowOf(manager);locations.setLocationEnabled(true);
        locations.setProviderEnabled(LocationManager.NETWORK_PROVIDER,true);locations.setProviderEnabled(LocationManager.GPS_PROVIDER,true);
    }
    @After public void cleanup(){if(controller!=null)controller.pause().stop().destroy();CameraActivity.visible=false;}
    private CameraActivity open(boolean precise){
        Shadows.shadowOf((Application)context).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION);
        if(precise)Shadows.shadowOf((Application)context).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION);
        controller=Robolectric.buildActivity(CameraActivity.class,new Intent(context,CameraActivity.class).putExtra("dual",false)).setup();return controller.get();
    }
    private Location fix(String provider,float accuracy){Location l=new Location(provider);l.setLatitude(45.5);l.setLongitude(-87.25);l.setAccuracy(accuracy);l.setTime(System.currentTimeMillis());l.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());return l;}
    private Location latest(){return ReflectionHelpers.getField(controller.get(),"latestLocation");}
    private void idle(){Shadows.shadowOf(Looper.getMainLooper()).idle();}
    @Test public void approximatePermissionUsesNetworkAndStopsAfterAFix(){
        open(false);assertFalse(locations.getLocationRequests(LocationManager.NETWORK_PROVIDER).isEmpty());assertTrue(locations.getLocationRequests(LocationManager.GPS_PROVIDER).isEmpty());
        locations.simulateLocation(fix(LocationManager.NETWORK_PROVIDER,250));idle();assertEquals(LocationManager.NETWORK_PROVIDER,latest().getProvider());assertTrue(CameraActivity.fresh(latest()));
        assertTrue(locations.getLocationRequests(LocationManager.NETWORK_PROVIDER).isEmpty());assertTrue(ReflectionHelpers.<Boolean>getField(controller.get(),"locationEnabled"));
    }
    @Test public void networkFixIsAvailableWhileGpsCanImproveIt(){
        open(true);assertFalse(locations.getLocationRequests(LocationManager.NETWORK_PROVIDER).isEmpty());assertFalse(locations.getLocationRequests(LocationManager.GPS_PROVIDER).isEmpty());
        locations.simulateLocation(fix(LocationManager.NETWORK_PROVIDER,250));idle();assertEquals(LocationManager.NETWORK_PROVIDER,latest().getProvider());assertFalse(locations.getLocationRequests(LocationManager.GPS_PROVIDER).isEmpty());
        locations.simulateLocation(fix(LocationManager.GPS_PROVIDER,8));idle();assertEquals(LocationManager.GPS_PROVIDER,latest().getProvider());assertEquals(8,latest().getAccuracy(),0);
        assertTrue(locations.getLocationRequests(LocationManager.GPS_PROVIDER).isEmpty());assertTrue(locations.getLocationRequests(LocationManager.NETWORK_PROVIDER).isEmpty());
    }
    @Test public void disablingGpsKeepsTheNetworkFix(){
        open(true);locations.simulateLocation(fix(LocationManager.NETWORK_PROVIDER,250));idle();locations.setProviderEnabled(LocationManager.GPS_PROVIDER,false);idle();
        assertNotNull(latest());assertEquals(LocationManager.NETWORK_PROVIDER,latest().getProvider());assertTrue(locations.getLocationRequests(LocationManager.NETWORK_PROVIDER).isEmpty());
    }
    @Test public void searchTimeoutKeepsUsefulNetworkLocationAndStopsBothProviders(){
        open(true);locations.simulateLocation(fix(LocationManager.NETWORK_PROVIDER,250));idle();Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(46));
        assertNotNull(latest());assertTrue(CameraActivity.fresh(latest()));assertTrue(locations.getLocationRequests(LocationManager.NETWORK_PROVIDER).isEmpty());assertTrue(locations.getLocationRequests(LocationManager.GPS_PROVIDER).isEmpty());
    }
    @Test public void pausingOrTurningLocationOffRemovesAllRequests(){
        CameraActivity activity=open(true);controller.pause();assertTrue(locations.getLocationRequests(LocationManager.NETWORK_PROVIDER).isEmpty());assertTrue(locations.getLocationRequests(LocationManager.GPS_PROVIDER).isEmpty());
        controller.resume();Switch toggle=ReflectionHelpers.getField(activity,"geotag");toggle.setChecked(false);
        assertNull(latest());assertTrue(locations.getLocationRequests(LocationManager.NETWORK_PROVIDER).isEmpty());assertTrue(locations.getLocationRequests(LocationManager.GPS_PROVIDER).isEmpty());
    }
    @Test public void missingFixDoesNotShowACaptureBlockingDialog(){
        CameraActivity activity=open(true);locations.setProviderEnabled(LocationManager.GPS_PROVIDER,false);locations.setProviderEnabled(LocationManager.NETWORK_PROVIDER,false);idle();
        assertNull(latest());ReflectionHelpers.callInstanceMethod(activity,"take");idle();assertNull(ShadowAlertDialog.getLatestAlertDialog());
        // No ready hardware is present in this test; an unaccepted shutter must not disable controls.
        assertFalse(ReflectionHelpers.<Boolean>getField(activity,"busy"));
    }
    @Test public void staleFutureAndInvalidLocationsAreNotSelected(){
        Location network=fix(LocationManager.NETWORK_PROVIDER,200);Location stale=fix(LocationManager.GPS_PROVIDER,3);stale.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos()-121_000_000_000L);
        assertEquals(LocationManager.NETWORK_PROVIDER,CameraActivity.preferredLocation(network,stale).getProvider());
        Location future=fix(LocationManager.GPS_PROVIDER,3);future.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos()+1_000_000_000L);assertFalse(CameraActivity.fresh(future));
        Location invalid=fix(LocationManager.GPS_PROVIDER,3);invalid.setLatitude(Double.NaN);assertFalse(CameraActivity.fresh(invalid));
    }
    @Test public void previewTransformNeverCancelsThePlatformFrontCameraMirror(){
        for(int rotation:new int[]{0,90,180,270})for(boolean front:new boolean[]{false,true}){
            Matrix matrix=CameraActivity.previewTransform(300,400,640,480,front?270:90,rotation,front);float[] values=new float[9];matrix.getValues(values);
            float determinant=values[Matrix.MSCALE_X]*values[Matrix.MSCALE_Y]-values[Matrix.MSKEW_X]*values[Matrix.MSKEW_Y];assertTrue("App transform must not add a second reflection",determinant>0);
        }
        Matrix portrait=CameraActivity.previewTransform(300,400,640,480,270,0,true);float[] leftAndRight={30,200,270,200};portrait.mapPoints(leftAndRight);assertTrue(leftAndRight[0]<leftAndRight[2]);
    }
    @Test public void networkMetadataPreservesSourceAccuracyAndPixels()throws Exception{
        File f=new File(context.getCacheDir(),"network-photo.jpg");Bitmap original=Bitmap.createBitmap(32,32,Bitmap.Config.ARGB_8888);original.eraseColor(Color.rgb(30,90,150));
        try(FileOutputStream out=new FileOutputStream(f)){assertTrue(original.compress(Bitmap.CompressFormat.JPEG,92,out));}original.recycle();Bitmap before=BitmapFactory.decodeFile(f.getPath());int pixel=before.getPixel(16,16);before.recycle();
        Location network=fix(LocationManager.NETWORK_PROVIDER,250);CaptureMetadata.tag(f,null,System.currentTimeMillis(),network,"Alex","front",true,"single",UUID.randomUUID().toString(),"capture_callback",null);
        ExifInterface exif=new ExifInterface(f);assertEquals(250,exif.getAttributeDouble(ExifInterface.TAG_GPS_H_POSITIONING_ERROR,0),0.001);assertNotNull(exif.getLatLong());assertNull(exif.getAttribute(ExifInterface.TAG_GPS_ALTITUDE));assertNull(exif.getAttribute(ExifInterface.TAG_GPS_SPEED));
        assertEquals("network",new JSONObject(exif.getAttribute(ExifInterface.TAG_USER_COMMENT)).getString("location_provider"));
        Bitmap after=BitmapFactory.decodeFile(f.getPath());assertEquals(pixel,after.getPixel(16,16));after.recycle();
    }
}
