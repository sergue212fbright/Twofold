package org.twofold.app;

import android.content.*;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.*;
import org.robolectric.annotation.*;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import static org.junit.Assert.*;

/** Enrollment and recovery using real orchestration, with isolated vault/HTTP fixtures. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,instrumentedPackages={"org.twofold.app"},shadows={PairingRegressionTest.FakeVault.class,PairingRegressionTest.FakeApi.class})
public class PairingRegressionTest {
    static final String SERVER="https://example.invalid",INVITE="fixture-invitation";
    @Implements(value=Vault.class,isInAndroidSdk=false)
    public static class FakeVault {
        static JSONObject account;static int saves;static boolean corruptReadback;
        @Implementation public static SharedPreferences prefs(Context c){return c.getSharedPreferences("twofold",Context.MODE_PRIVATE);}
        @Implementation public static JSONObject load(Context c)throws Exception{return account==null?null:new JSONObject(account.toString());}
        @Implementation public static void save(Context c,JSONObject value)throws Exception{account=new JSONObject(value.toString());if(++saves==2&&corruptReadback)account.put("token","corrupted-fixture");}
        @Implementation public static boolean paired(Context c){return account!=null&&account.optBoolean("enrolled");}
        @Implementation public static void clear(Context c){account=null;prefs(c).edit().clear().commit();}
    }
    @Implements(value=Api.class,isInAndroidSdk=false)
    public static class FakeApi {
        static List<String> paths=new ArrayList<>(),tokens=new ArrayList<>();static int slot=1;static boolean rejectVerification,rejectDisconnect;static String verifiedToken;
        @Implementation public static HttpURLConnection connection(String base,String path,String header,String credential)throws Exception{
            Request request=new Request(new URL(base+path));if(credential!=null)request.setRequestProperty(header,credential);return request;
        }
        @Implementation public static String json(HttpURLConnection c,String method,JSONObject body)throws Exception{
            String path=c.getURL().getPath();paths.add(method+" "+path);
            if(path.equals("/v1/enroll")){
                assertNull(c.getRequestProperty("Authorization"));assertFalse(FakeVault.account.optBoolean("enrolled"));
                String token=body.getString("device_token");tokens.add(token);assertEquals(INVITE,body.getString("invite"));
                return new JSONObject().put("token",token).put("slot",slot).put("name","Alex").toString();
            }
            if(path.equals("/v1/me")){
                assertFalse(FakeVault.account.optBoolean("enrolled"));verifiedToken=FakeVault.account.getString("token");
                assertEquals("Bearer "+verifiedToken,c.getRequestProperty("Authorization"));
                if(rejectVerification)throw new Api.Failure(401,"fixture rejection");
                return new JSONObject().put("slot",slot).put("name","Verified Alex").toString();
            }
            if(path.equals("/v1/device")&&method.equals("DELETE")){
                if(rejectDisconnect)throw new Api.Failure(401,"fixture rejection");return "{}";
            }
            throw new AssertionError("Unexpected fixture route");
        }
    }
    static class Request extends HttpURLConnection {
        final Map<String,String> headers=new HashMap<>();
        Request(URL url){super(url);}
        @Override public void setRequestProperty(String key,String value){headers.put(key,value);}
        @Override public String getRequestProperty(String key){return headers.get(key);}
        @Override public void disconnect(){}@Override public boolean usingProxy(){return false;}@Override public void connect(){}
    }
    private Context context;
    @Before public void setup(){
        context=RuntimeEnvironment.getApplication();FakeVault.account=null;FakeVault.saves=0;FakeVault.corruptReadback=false;
        FakeApi.paths.clear();FakeApi.tokens.clear();FakeApi.slot=1;FakeApi.rejectVerification=false;FakeApi.rejectDisconnect=false;FakeApi.verifiedToken=null;
        Vault.prefs(context).edit().clear().putString("mode","periodic").commit();
        for(File f:context.getFilesDir().listFiles())SyncEngine.deleteTree(f);
    }
    private void paired()throws Exception{FakeVault.account=new JSONObject().put("server",SERVER).put("token","A".repeat(43)).put("slot",1).put("name","Alex").put("enrolled",true);}
    private File queued()throws Exception{File d=new File(SyncEngine.queueRoot(context),UUID.randomUUID().toString());assertTrue(d.mkdir());File p=new File(d,"photo1");Files.write(p.toPath(),new byte[]{7,8,9});return p;}
    @Test public void enrollmentVerifiesTheSavedCredentialBeforeSuccess()throws Exception{
        JSONObject result=Pairing.connect(context,SERVER+"/",INVITE);
        assertTrue(Vault.paired(context));assertEquals("Verified Alex",result.getString("name"));assertEquals(FakeApi.verifiedToken,result.getString("token"));
        assertEquals(Arrays.asList("POST /v1/enroll","GET /v1/me"),FakeApi.paths);assertFalse(result.has("pending_invite"));assertEquals(1,result.getInt("paired_slot"));
    }
    @Test public void failedVerificationRetainsRetryTokenAndNeverClaimsSuccess()throws Exception{
        FakeApi.rejectVerification=true;assertThrows(Api.Failure.class,()->Pairing.connect(context,SERVER,INVITE));
        assertFalse(Vault.paired(context));assertEquals(INVITE,Vault.load(context).getString("pending_invite"));
        FakeApi.rejectVerification=false;Pairing.connect(context,SERVER,INVITE);
        assertTrue(Vault.paired(context));assertEquals(2,FakeApi.tokens.size());assertEquals(FakeApi.tokens.get(0),FakeApi.tokens.get(1));
    }
    @Test public void corruptedSavedCredentialCannotPassEnrollment()throws Exception{
        FakeVault.corruptReadback=true;assertThrows(IOException.class,()->Pairing.connect(context,SERVER,INVITE));
        assertFalse(Vault.paired(context));assertEquals(Collections.singletonList("POST /v1/enroll"),FakeApi.paths);
    }
    @Test public void repairKeepsQueuedBytesSettingsAndAccountBinding()throws Exception{
        paired();File photo=queued();Vault.prefs(context).edit().putString("mode","ntfy").putString("push_subscription","fixture-subscription").commit();
        Pairing.prepareRepair(context);assertFalse(Vault.paired(context));assertArrayEquals(new byte[]{7,8,9},Files.readAllBytes(photo.toPath()));
        assertEquals("ntfy",Vault.prefs(context).getString("mode",""));assertEquals("fixture-subscription",Vault.prefs(context).getString("push_subscription",""));
        Pairing.connect(context,SERVER,INVITE);assertTrue(Vault.paired(context));assertTrue(photo.exists());assertEquals(1,Vault.load(context).getInt("paired_slot"));
    }
    @Test public void queuedPhotosCannotBeDisconnectedOrMovedToAnotherServer()throws Exception{
        paired();File photo=queued();assertThrows(IOException.class,()->Pairing.disconnect(context));
        assertThrows(IOException.class,()->Pairing.connect(context,"https://other.invalid",INVITE));
        assertTrue(Vault.paired(context));assertTrue(photo.exists());assertTrue(FakeApi.paths.isEmpty());
    }
    @Test public void otherSlotInvitationNeverEnablesSendingQueuedPhotos()throws Exception{
        paired();File photo=queued();Pairing.prepareRepair(context);FakeApi.slot=2;
        assertThrows(IOException.class,()->Pairing.connect(context,SERVER,INVITE));
        assertFalse(Vault.paired(context));assertTrue(photo.exists());assertEquals(1,Vault.load(context).getInt("paired_slot"));
    }
    @Test public void disconnectWorksLocallyWhenRevocationReturns401()throws Exception{
        paired();Files.write(new File(context.getFilesDir(),"latest-fixture.jpg").toPath(),new byte[]{1});FakeApi.rejectDisconnect=true;
        assertFalse(Pairing.disconnect(context));assertNull(Vault.load(context));assertEquals(0,context.getFilesDir().listFiles().length);
        assertEquals(Collections.singletonList("DELETE /v1/device"),FakeApi.paths);
    }
    @Test public void successfulDisconnectConfirmsRevocation()throws Exception{paired();assertTrue(Pairing.disconnect(context));assertNull(Vault.load(context));}
    @Test public void diagnosticFingerprintIsATruncatedHash()throws Exception{
        assertEquals("ba7816bf8f01",Pairing.fingerprint(new JSONObject().put("token","abc")));assertEquals("unavailable",Pairing.fingerprint((JSONObject)null));
    }
    static class Response extends HttpURLConnection {
        final byte[] body;
        Response(int status,String text)throws Exception{super(new URL(SERVER+"/v1/state"));responseCode=status;body=text.getBytes(StandardCharsets.UTF_8);}
        @Override public int getResponseCode(){return responseCode;}
        @Override public InputStream getErrorStream(){return new ByteArrayInputStream(body);}
        @Override public void disconnect(){}@Override public boolean usingProxy(){return false;}@Override public void connect(){}
    }
    @Test public void errorsDistinguishKnownAuthFromProxyAndShareGate()throws Exception{
        Api.Failure auth=assertThrows(Api.Failure.class,()->Api.result(new Response(401,"{\"error\":\"Pair this phone again with a fresh invitation.\"}"),100));
        assertTrue(auth.getMessage().contains("Twofold rejected"));assertTrue(auth.getMessage().contains("Request: GET /v1/state"));
        Api.Failure proxy=assertThrows(Api.Failure.class,()->Api.result(new Response(401,"<html>private upstream diagnostic</html>"),100));
        assertTrue(proxy.getMessage().contains("server or proxy"));assertFalse(proxy.getMessage().contains("private upstream"));
        Api.Failure gate=assertThrows(Api.Failure.class,()->Api.result(new Response(403,"{\"error\":\"Share a moment in this round to reveal this photo.\"}"),100));
        assertTrue(gate.getMessage().contains("Share your moment"));assertFalse(gate.getMessage().contains("credential"));
    }
}
