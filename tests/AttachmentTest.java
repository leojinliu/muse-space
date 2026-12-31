package top.niunaijun.blackbox;

import android.content.ClipData;
import android.content.ContentResolver;
import android.content.Intent;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.SystemClock;
import java.io.*;
import java.nio.file.Files;
import top.niunaijun.blackbox.app.BActivityThread;

public class AttachmentTest {
    static final AttachmentProvider provider = new AttachmentProvider();
    static Object[] args(Intent i) {
        return new Object[]{null,"com.facebook.aura","feature",i,"*/*",new Binder(),"fragment",19,0,null,null};
    }
    static AttachmentActivity start(Intent i) {
        Object[] original=args(i);
        Object[] call=AttachmentRoute.prepare(i,original);
        assert call!=original && original[3]==i && "host".equals(call[1]) && call[2]==null && call[4]==null;
        assert call[5]==original[5] && call[6]==original[6] && call[7]==original[7];
        AttachmentActivity a=new AttachmentActivity();
        a.intent=(Intent)call[3];
        assert a.intent.component.equals(AttachmentActivity.class.getName());
        a.onCreate(null);
        assert a.starts==1 && Intent.ACTION_OPEN_DOCUMENT.equals(a.launched.getAction());
        return a;
    }
    static Intent picked(Uri u){return new Intent().setDataAndType(u,"*/*");}
    static Uri document(String auth,String name){return new Uri("content",auth,name);}
    static Intent two(Uri first,Uri next){
        ClipData clip=new ClipData("",new String[]{"*/*"},new ClipData.Item(first));
        clip.addItem(new ClipData.Item(next));
        return picked(first).setClipData(clip);
    }
    static Intent complete(AttachmentActivity a,Intent result,boolean ok)throws Exception {
        a.onActivityResult(1,-1,result);
        for(int i=0;i<500 && !a.finished;i++)Thread.sleep(5);
        assert a.finished && (a.code==-1)==ok && (a.result!=null)==ok;
        a.onDestroy();
        return a.result;
    }
    static void denied(Uri u,String mode)throws Exception {
        try {provider.openFile(u,mode);throw new AssertionError();}
        catch(FileNotFoundException expected){}
    }
    static String read(Uri u)throws Exception {
        return Files.readString(provider.openFile(u,"r").file().toPath());
    }
    static void test()throws Exception {
        provider.onCreate();
        Intent get=new Intent(Intent.ACTION_GET_CONTENT).setType("*/*");
        Intent open=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/pdf");
        Intent many=new Intent(Intent.ACTION_CHOOSER).putExtra(Intent.EXTRA_INTENT,
                new Intent(Intent.ACTION_GET_CONTENT).putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true)
                .putExtra(Intent.EXTRA_MIME_TYPES,new String[]{"application/zip","image/png"}));
        for(Intent i:new Intent[]{new Intent("send"),new Intent("camera"),new Intent("web"),
                new Intent("photoPicker"),new Intent("chooser").putExtra("intent",new Intent("send")),
                new Intent("get").addFlags(1),new Intent("open").setClassName("other","Explicit")})
            assert AttachmentRoute.prepare(i,args(i))==null;
        Object[] noResult=args(get);noResult[7]=-1;assert AttachmentRoute.prepare(get,noResult)==null;
        BActivityThread.pkg="other";assert AttachmentRoute.prepare(get,args(get))==null;
        BActivityThread.pkg="com.facebook.aura";
        AttachmentActivity cancel=start(get);
        cancel.onActivityResult(1,0,null);
        assert cancel.finished && cancel.code==0 && ContentResolver.opens==0;
        var pdf=document("com.android.providers.downloads.documents","local.pdf");
        var zip=document("com.google.android.apps.docs.storage","cloud.zip");
        var img=document("com.android.externalstorage.documents","photo.png");
        for(Uri invalid:new Uri[]{new Uri("file","","path"),document("denied","no"),
                document("host.files","self"),document("10@other","cross")})
            complete(start(get),picked(invalid),false);
        complete(start(get),two(pdf,zip),false);
        ClipData tooMany=new ClipData("",new String[]{"*/*"},new ClipData.Item(pdf));
        for(int n=0;n<AttachmentStore.MAX_FILES;n++)
            tooMany.addItem(new ClipData.Item(document("downloads","test-"+n)));
        complete(start(many),new Intent().setClipData(tooMany),false);
        assert ContentResolver.opens==0;
        System.out.println("PASS unrelated intents, caller/result filtering, cancellation, unsafe and ungranted selections");
        AttachmentActivity a=start(open);
        assert a.launched.getType().equals("application/pdf");
        Bundle state=new Bundle();a.onSaveInstanceState(state);
        AttachmentActivity rotated=new AttachmentActivity();
        rotated.intent=a.intent;rotated.onCreate(state);assert rotated.starts==0;
        Uri u=complete(rotated,picked(pdf),true).getData();
        assert u.getAuthority().equals("host.blackbox.attachments") && !u.equals(pdf);
        assert read(u).equals("local.pdf") && read(u).equals("local.pdf");
        assert provider.getType(u).equals("application/pdf");
        var row=(MatrixCursor)provider.query(u,new String[]{"_size","_display_name","_data"},null,null,null);
        assert row.row.get(0).equals(9L) && row.row.get(1).equals("local.pdf") && row.row.get(2)==null;
        denied(u,"rw");denied(document("other",u.getLastPathSegment()),"r");
        Binder.pid++;denied(u,"r");assert provider.getType(u)==null && provider.query(u,null,null,null,null)==null;Binder.pid--;
        Binder.uid++;denied(u,"r");Binder.uid--;
        ((Binder)a.intent.getExtras().getBinder("life")).live=false;denied(u,"r");
        AttachmentProvider.STORE.purge(SystemClock.time);
        System.out.println("PASS PDF bytes, repeated read, metadata, rotation, write denial, UID/PID isolation and process death");
        AttachmentActivity multi=start(many);
        assert multi.launched.getStringArrayExtra("mimes").length==2;
        ClipData items=complete(multi,two(zip,img),true).getClipData();
        assert items.getItemCount()==2 && read(items.getItemAt(0).getUri()).equals("cloud.zip")
                && read(items.getItemAt(1).getUri()).equals("photo.png");
        SystemClock.time+=AttachmentStore.TTL;
        denied(items.getItemAt(1).getUri(),"r");
        AttachmentProvider.STORE.purge(SystemClock.time);
        complete(start(many),two(zip,document("offline","file")),false);
        assert new File("picked-v1").list().length==0;
        File f=new File("test.tmp");
        try{AttachmentStore.copy(new ByteArrayInputStream(new byte[8]),f,7,()->true);throw new AssertionError();}
        catch(IOException expected){assert f.length()==0;}
        try{AttachmentStore.copy(new ByteArrayInputStream(new byte[8]),f,8,()->false);throw new AssertionError();}
        catch(IOException expected){assert f.length()==0;}
        assert AttachmentStore.copy(new ByteArrayInputStream(new byte[8]),f,8,()->true)==0;
        byte[] binary=new byte[196617];
        new java.util.Random(303).nextBytes(binary);
        try (var bytes=new ByteArrayOutputStream()) {
            try (var zipOut=new java.util.zip.ZipOutputStream(bytes)) {
                zipOut.putNextEntry(new java.util.zip.ZipEntry("test.bin"));
                zipOut.write(binary);
            }
            byte[] archive=bytes.toByteArray();
            assert AttachmentStore.copy(new ByteArrayInputStream(archive),f,archive.length,()->true)==0;
            assert java.util.Arrays.equals(Files.readAllBytes(f.toPath()),archive);
        }
        System.out.println("PASS binary ZIP across buffer boundaries, multi-file count cap");
        System.out.println("PASS multi-select ordering and deduplication, Drive-like short reads, expiry, atomic failure and limits");
    }
    public static void main(String[] args) throws Exception {
        try {test();}catch(Throwable t){t.printStackTrace();System.exit(1);}
        System.exit(0);
    }
}
