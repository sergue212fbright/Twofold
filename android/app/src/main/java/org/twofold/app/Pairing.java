package org.twofold.app;

import android.content.*;
import android.app.job.JobScheduler;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/** Verified enrollment and local recovery; never discard queued uploads to re-pair. */
final class Pairing {
    static JSONObject connect(Context c,String address,String invitation)throws Exception{
        String server=Api.normalize(address),code=invitation.trim();
        if(code.isEmpty())throw new IOException("Enter a fresh invitation code.");
        synchronized(SyncEngine.class){
            JSONObject previous=Vault.load(c);
            String oldServer=previous==null?"":previous.optString("paired_server",previous.optString("server"));
            int oldSlot=previous==null?0:previous.optInt("paired_slot",previous.optInt("slot"));
            if(SyncEngine.pending(c)>0&&!oldServer.isEmpty()&&!server.equals(oldServer))throw new IOException("Unsent photos belong to your previous server. Reconnect to that server first.");
            boolean retry=previous!=null&&code.equals(previous.optString("pending_invite"))&&server.equals(previous.optString("server"));
            String token=retry?previous.optString("token"):Tokens.random();
            JSONObject staged=new JSONObject().put("server",server).put("token",token).put("pending_invite",code).put("enrolled",false)
                .put("paired_server",oldServer).put("paired_slot",oldSlot);
            Vault.save(c,staged);
            JSONObject result=new JSONObject(Api.json(Api.connection(server,"/v1/enroll",null,null),"POST",new JSONObject().put("invite",code).put("device_token",token)));
            String returned=result.getString("token");int slot=result.getInt("slot");
            if(!returned.matches("[A-Za-z0-9_-]{43}")||(slot!=1&&slot!=2))throw new IOException("The server returned an invalid pairing response.");
            staged.put("token",returned).put("slot",slot).put("name",result.getString("name"));Vault.save(c,staged);
            JSONObject stored=Vault.load(c);
            if(stored==null||!returned.equals(stored.optString("token"))||!server.equals(stored.optString("server")))throw new IOException("The phone could not verify its saved pairing. Retry this invitation.");
            // Authenticate using the actual saved credential before saying pairing succeeded.
            JSONObject verified=Api.get(stored,"/v1/me");
            if(verified.getInt("slot")!=slot)throw new IOException("The server returned a different account during pairing verification.");
            if(SyncEngine.pending(c)>0&&oldSlot!=0&&oldSlot!=slot)throw new IOException("This invitation is for the other person. Your unsent photos are kept; use an invitation for your original slot.");
            boolean sameAccount=server.equals(oldServer)&&slot==oldSlot;
            stored.put("name",verified.getString("name")).put("enrolled",true).put("paired_server",server).put("paired_slot",slot);stored.remove("pending_invite");Vault.save(c,stored);
            android.content.SharedPreferences.Editor edit=Vault.prefs(c).edit().remove("sync_error").putBoolean("direct_paused",false).putBoolean("push_dirty",true).putBoolean("push_problem",false).putLong("push_retry_after",0).remove("push_challenge");
            if(!sameAccount){edit.remove("state").remove("archive_status").remove("reminder_round").remove("followup_round");File[] cached=c.getFilesDir().listFiles(f->f.getName().startsWith("latest-")||f.getName().startsWith("locked-"));if(cached!=null)for(File f:cached)f.delete();}
            edit.commit();PhotoWidget.updateAll(c);return stored;
        }
    }
    static void prepareRepair(Context c)throws Exception{
        c.stopService(new Intent(c,DirectService.class));c.getSystemService(JobScheduler.class).cancelAll();
        synchronized(SyncEngine.class){
            JSONObject config=Vault.load(c);if(config==null)return;
            config.put("enrolled",false);config.remove("pending_invite");Vault.save(c,config);
            Vault.prefs(c).edit().remove("sync_error").putBoolean("push_dirty",true).remove("push_challenge").commit();
        }
    }
    static boolean disconnect(Context c)throws Exception{
        synchronized(SyncEngine.class){
            if(SyncEngine.pending(c)>0)throw new IOException("Your unsent photos are kept. Use Reconnect this phone to renew pairing.");
            JSONObject config=Vault.load(c);boolean revoked=false;
            if(config!=null)try{Api.json(Api.relay(config,"/v1/device"),"DELETE",null);revoked=true;}catch(IOException ignored){/* Explicit local disconnect must work even when authentication/network fails. */}
            c.stopService(new Intent(c,DirectService.class));PushDelivery.disable(c);c.getSystemService(JobScheduler.class).cancelAll();Vault.clear(c);
            File[] files=c.getFilesDir().listFiles();if(files!=null)for(File f:files)SyncEngine.deleteTree(f);
            return revoked;
        }
    }
    static String fingerprint(Context c){try{return fingerprint(Vault.load(c));}catch(Exception e){return "unavailable";}}
    static String fingerprint(JSONObject account)throws Exception{
        if(account==null||account.optString("token").isEmpty())return "unavailable";
        byte[] hash=MessageDigest.getInstance("SHA-256").digest(account.getString("token").getBytes(StandardCharsets.UTF_8));StringBuilder out=new StringBuilder();
        for(int i=0;i<6;i++)out.append(String.format(Locale.ROOT,"%02x",hash[i]&255));return out.toString();
    }
}
