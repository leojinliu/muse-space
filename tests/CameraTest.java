package top.niunaijun.blackbox;

import android.content.*;
import android.app.AlertDialog;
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
        assert bridge.clip==null && bridge.flags==Intent.FLAG_ACTIVITY_NO_ANIMATION && !bridge.hasExtra(EXTRA_OUTPUT);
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
        for(int sdk:new int[]{21,33,34,37}) {
            Build.VERSION.SDK_INT=sdk;
            var relay=launched();
            assert relay.noMotion==(sdk>=34?3:0) && relay.legacy==0;
            relay.onActivityResult(21,0,null);
            done(relay,0,camera_cancelled);
            assert relay.legacy==(sdk<34?1:0);
            ok("API "+sdk+" relay-only no-animation entry and cancelled exit");
        }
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
        assert a.finished && a.starts==0 && ShareLaunch.last==camera_denied && a.noMotion==3;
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
        assert rotated.starts==0 && FileProvider.latest.equals(f) && rotated.noMotion==3;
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
        a.onActivityResult(21,-1,null);done(a,0,camera_invalid_image);BitmapFactory.valid=true;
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
        assert ShareLaunch.events.contains(camera_target_changed) && ShareLaunch.events.contains(camera_target_unsafe);
        Os.stat.st_size=0;
        Context.opened=0;
        a=launched();Files.write(FileProvider.latest.toPath(),image);
        a.onActivityResult(21,0,null);
        assert !a.finished && Context.opened==0 && ShareLaunch.last==camera_review_file;
        var dialog=AlertDialog.last;
        dialog.no.onClick(dialog,0);dialog.yes.onClick(dialog,1);
        done(a,0,camera_review_drop);assert Context.opened==0;
        ok("camera cancelled with output, explicit discard never writes");
        a=launched();Files.write(FileProvider.latest.toPath(),image);
        a.onActivityResult(21,0,null);dialog=AlertDialog.last;
        dialog.cancel.onCancel(dialog);done(a,0,camera_review_drop);assert Context.opened==0;
        ok("back or dismiss during recovery discards");
        a=launched();Files.write(FileProvider.latest.toPath(),image);
        a.onActivityResult(21,0,null);dialog=AlertDialog.last;
        a.onActivityResult(21,-1,null);
        assert !a.finished && Context.opened==0;
        state=new Bundle();a.onSaveInstanceState(state);a.onDestroy();
        assert dialog.dismissed;dialog.yes.onClick(dialog,1);
        rotated=new CameraCaptureActivity();rotated.intent=a.intent;rotated.onCreate(state);
        assert rotated.starts==0 && AlertDialog.last!=dialog && Context.opened==0;
        dialog=AlertDialog.last;
        dialog.yes.onClick(dialog,1);dialog.yes.onClick(dialog,1);
        done(rotated,-1,camera_saved);
        assert Context.opened==1 && Arrays.equals(image,ParcelFileDescriptor.dest.toByteArray());
        assert rotated.reply!=null && rotated.reply.clip==null && rotated.reply.flags==0 && rotated.reply.e.isEmpty();
        ok("review survives rotation, explicit attach copies once without URI or extra grants");
        a=launched();Files.write(FileProvider.latest.toPath(),image);
        a.onActivityResult(21,0,null);dialog=AlertDialog.last;
        BActivityThread.user=2;dialog.yes.onClick(dialog,1);done(a,0,camera_copy_failed);
        BActivityThread.user=1;assert Context.opened==1;
        ok("profile changed before explicit recovery cannot receive photo");
        a=launched();Files.write(FileProvider.latest.toPath(),image);
        a.onActivityResult(21,0,null);dialog=AlertDialog.last;
        BitmapFactory.valid=false;dialog.yes.onClick(dialog,1);done(a,0,camera_invalid_image);BitmapFactory.valid=true;
        assert Context.opened==1;
        ok("discard corrupt file even after opt-in");
        a=launched();a.onActivityResult(21,0,new Intent().putExtra("data",bmp));
        done(a,0,camera_cancelled);assert Context.opened==1;
        ok("cancelled empty capture ignores returned thumbnail");
        a=launched();a.onActivityResult(21,-1,new Intent().putExtra("data",bmp).putExtra("secret",guest));
        done(a,-1,camera_saved);
        assert Context.opened==2 && Arrays.equals(new byte[]{1,2,3},ParcelFileDescriptor.dest.toByteArray());
        assert ShareLaunch.events.contains(camera_bitmap_only) && a.reply.e.isEmpty();
        ok("confirmed thumbnail-only response encoded into guest destination");
        a=launched();Files.write(FileProvider.latest.toPath(),image);
        a.onActivityResult(21,-1,new Intent().putExtra("data",bmp));done(a,-1,camera_saved);
        assert Context.opened==3 && Arrays.equals(image,ParcelFileDescriptor.dest.toByteArray());
        ok("full image always wins over thumbnail");
        bmp.recycled=true;
        a=launched();a.onActivityResult(21,-1,new Intent().putExtra("data",bmp));done(a,0,camera_empty);
        bmp.recycled=false;bmp.width=999999;
        a=launched();a.onActivityResult(21,-1,new Intent().putExtra("data",bmp));done(a,0,camera_empty);
        bmp.width=48;bmp.broken=true;
        a=launched();a.onActivityResult(21,-1,new Intent().putExtra("data",bmp));done(a,0,camera_invalid_image);
        assert Context.opened==3;
        ok("invalid, oversized and failed thumbnail conversions do not open destination");
        Context.missingProvider=true;
        a=launched();Files.write(FileProvider.latest.toPath(),image);a.onActivityResult(21,-1,null);
        done(a,0,camera_copy_failed);assert ShareLaunch.events.contains(camera_target_unavailable);
        Context.missingProvider=false;
        ok("unavailable guest provider fails closed with a distinct diagnostic");
        for(String mode:new String[]{"r","w","rw","rwt","wa","wt","unknown"}) {
            assert PhotoFiles.proxy.openFile("guest","feature",guest,mode,null).equals("host|feature|"+mode);
        }
        ok("legacy openFile changes caller only, preserves tag and mode including invalid inputs");
        for(String mime:new String[]{"*/*","image/*","image/jpeg"}) {
            assert mime.equals(PhotoFiles.proxy.openTypedAssetFile(new Object(),guest,mime,null,null));
        }
        ok("guest attachment read keeps MIME filter for preview and upload");
        assert !CaptureCopy.validSize(0) && !CaptureCopy.validSize((64L<<20)+1);
        for(long size:new long[]{3,5}) {
            try {CaptureCopy.write(new ByteArrayInputStream(new byte[4]),new ByteArrayOutputStream(),size);throw new AssertionError();}
            catch(IOException expected){}
        }
        ok("size limit and short or growing stream");
    }
}
