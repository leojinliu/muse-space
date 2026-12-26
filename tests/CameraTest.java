package top.niunaijun.blackbox;

import android.content.*;
import android.net.Uri;
import android.os.*;
import android.graphics.*;
import android.system.Os;
import java.io.*;
import java.nio.file.Files;
import java.util.Arrays;
import top.niunaijun.blackbox.app.BActivityThread;
import top.niunaijun.blackbox.fake.provider.FileProvider;
import static android.provider.MediaStore.*;
import static top.niunaijun.blackbox.ShareLaunch.Stage.*;

public class CameraTest {
    static final Uri guest = new Uri("guest.images");
    static Intent photo() {
        Intent i = new Intent(ACTION_IMAGE_CAPTURE).putExtra(EXTRA_OUTPUT,guest);
        i.setClipData(ClipData.newRawUri("",guest));
        i.addFlags(3);
        return i;
    }
    static Intent route(Intent i,int code) {
        Object[] args = {null,"com.facebook.aura","feature",i,null,new IBinder(){},"caller",code,0,null,null};
        Object[] call = CameraRoute.prepare(i,args);
        if (call == null) return null;
        assert call[1].equals("host") && call[2]==null && args[3]==i;
        for (int j=4;j<args.length;j++) assert args[j]==call[j];
        Intent bridge=(Intent)call[3];
        assert bridge.getComponent().equals(CameraCaptureActivity.class.getName());
        assert bridge.clip==null && bridge.flags==0 && !bridge.hasExtra(EXTRA_OUTPUT);
        return bridge;
    }
    static CameraCaptureActivity create(Intent i) {
        var a=new CameraCaptureActivity();
        a.intent=route(i,1234);
        assert a.intent!=null;
        return a;
    }
    static CameraCaptureActivity launched() {
        var a=create(photo());
        a.onCreate(null);
        assert a.starts==1 && a.sent.flags==3 && a.sent.getAction().equals(ACTION_IMAGE_CAPTURE);
        assert a.sent.e.size()==1 && a.sent.e.get(EXTRA_OUTPUT)==a.sent.clip.uri;
        assert a.sent.clip.uri.getAuthority().equals("host.blackbox.FileProvider");
        return a;
    }
    static void done(CameraCaptureActivity a,int result,ShareLaunch.Stage marker) throws Exception {
        for(int i=0;i<100&&!a.finished;i++)Thread.sleep(10);
        assert a.finished && a.code==result && ShareLaunch.last==marker : ShareLaunch.last;
        a.onDestroy();
        if(a.sent!=null && a.sent.hasExtra(EXTRA_OUTPUT))assert a.revokes==1;
        assert !FileProvider.latest.exists();
    }
    static void ok(String s){System.out.println("PASS "+s);}
    public static void main(String[] args)throws Exception {
        assert route(new Intent("other"),1)==null && route(photo(),-1)==null;
        BActivityThread.pkg="other";assert route(photo(),1)==null;BActivityThread.pkg="com.facebook.aura";
        ok("other actions, no response expected and other packages unchanged");
        Intent test=photo();test.component="forced";assert route(test,1)==null;
        test=photo();test.pkg="forced";assert route(test,1)==null;
        test=photo();test.addFlags(128);assert route(test,1)==null;
        ok("explicit camera and broad grants unchanged");
        test=photo();test.clip.count=2;assert route(test,1)==null;
        test=photo();test.clip.uri=new Uri("unrelated");assert route(test,1)==null;
        test=photo();test.clip=null;assert route(test,1)!=null;
        ok("only matching ClipData or none");
        assert route(new Intent(ACTION_IMAGE_CAPTURE).putExtra(EXTRA_OUTPUT,new Uri("foreign")),1)==null;
        BActivityThread.p.exported=true;assert route(photo(),1)==null;BActivityThread.p.exported=false;
        BActivityThread.p.grantUriPermissions=false;assert route(photo(),1)==null;BActivityThread.p.grantUriPermissions=true;
        ok("only private provider declared by caller with grant support");
        var a=create(photo());a.permission=-1;a.onCreate(null);
        assert a.requests==1 && a.starts==0;
        a.onRequestPermissionsResult(20,new String[]{"camera"},new int[]{-1});
        assert a.finished && a.starts==0 && ShareLaunch.last==camera_denied;
        ok("denial returns cancelled without launching camera");
        a=create(photo());a.permission=-1;a.onCreate(null);
        a.onRequestPermissionsResult(20,new String[]{"camera"},new int[]{0});
        assert a.starts==1;
        a.onActivityResult(21,0,null);done(a,0,camera_cancelled);
        ok("permission then cancellation clears grant and temporary file");
        a=create(photo());a.missing=true;a.onCreate(null);done(a,0,camera_unavailable);
        ok("no installed camera cleans up without retry");
        a=launched();a.onActivityResult(21,-1,null);done(a,0,camera_empty);
        assert Context.opened==0;
        ok("zero bytes never touch guest output");
        a=launched();File f=FileProvider.latest;
        byte[] image=new byte[130007];new java.util.Random(6).nextBytes(image);
        Files.write(f.toPath(),image);
        Bundle state=new Bundle();a.onSaveInstanceState(state);a.onDestroy();
        var rotated=new CameraCaptureActivity();rotated.intent=a.intent;rotated.onCreate(state);
        assert rotated.starts==0 && FileProvider.latest.equals(f);
        rotated.onActivityResult(21,-1,null);done(rotated,-1,camera_saved);
        assert Arrays.equals(image,ParcelFileDescriptor.dest.toByteArray());
        assert Context.opened==1;
        ok("rotation, null result intent, output copied exactly once, no second launch");
        assert !((ICameraTarget)a.intent.e.get("target")).save(ParcelFileDescriptor.open(f,1));
        assert Context.opened==1;
        ok("no reuse of callback");
        a=launched();Files.write(FileProvider.latest.toPath(),image);BActivityThread.user=2;
        a.onActivityResult(21,-1,null);done(a,0,camera_copy_failed);
        assert Context.opened==1;BActivityThread.user=1;
        ok("profile change aborts before opening destination");
        a=launched();Files.write(FileProvider.latest.toPath(),image);BitmapFactory.valid=false;
        a.onActivityResult(21,-1,null);done(a,0,camera_copy_failed);BitmapFactory.valid=true;
        assert Context.opened==1;
        ok("invalid bounds never touch destination");
        Os.stat.st_size=1;a=launched();Files.write(FileProvider.latest.toPath(),image);
        a.onActivityResult(21,-1,null);done(a,0,camera_copy_failed);
        assert Context.opened==2 && Arrays.equals(image,ParcelFileDescriptor.dest.toByteArray());
        ok("pre-existing nonempty file not overwritten");
        a=create(new Intent(ACTION_IMAGE_CAPTURE));a.onCreate(null);
        assert a.sent.flags==0 && a.sent.clip==null;
        Bitmap bmp=new Bitmap();a.onActivityResult(21,-1,new Intent().putExtra("data",bmp).putExtra("unrelated",guest));
        done(a,-1,camera_preview);assert a.reply.e.size()==1 && a.reply.e.get("data")==bmp;
        ok("preview forwards only thumbnail");
        assert !CaptureCopy.validSize(0) && !CaptureCopy.validSize((64L<<20)+1);
        for(long size:new long[]{3,5}) {
            try {CaptureCopy.write(new ByteArrayInputStream(new byte[4]),new ByteArrayOutputStream(),size);throw new AssertionError();}
            catch(IOException expected){}
        }
        ok("size limit and short or growing stream");
    }
}
