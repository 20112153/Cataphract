package ie.cataphract.phone;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.widget.*;
import java.io.*;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class RelayWorkspaceActivity extends Activity {
    private static final int PICK=891;
    private static final long LIMIT=64L*1024*1024;
    private static final int GREEN=0xff5effa2,PURPLE=0xffc977ff,WHITE=0xffedf2f8;
    private LinearLayout root;
    private TextView status;
    private Button select,refresh,verify,importButton,exportButton;
    private boolean busy;
    private SharedPreferences prefs(){return getSharedPreferences("relay_workspace",MODE_PRIVATE);}
    private File workspace() throws IOException {
        File dir=new File(getFilesDir(),"relay-workspace");
        if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("Workspace unavailable");
        return dir;
    }
    private Uri tree(){String s=prefs().getString("tree",null);return s==null?null:Uri.parse(s);}
    private boolean permission(Uri tree,boolean write){
        if(tree==null)return false;
        for(android.content.UriPermission p:getContentResolver().getPersistedUriPermissions())
            if(tree.equals(p.getUri())&&p.isReadPermission()&&(!write||p.isWritePermission()))return true;
        return false;
    }
    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private TextView text(String value,int size,int color){
        TextView t=new TextView(this);t.setText(value);t.setTextSize(size);t.setTextColor(color);t.setPadding(0,dp(6),0,dp(6));return t;
    }
    private Button button(String value,Runnable run){
        Button b=new Button(this);b.setText(value);b.setAllCaps(false);b.setTextColor(WHITE);b.setMinHeight(dp(52));
        GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{0xff20212a,0xff080c13});g.setCornerRadius(dp(12));g.setStroke(dp(1),PURPLE);
        b.setBackground(g);b.setOnClickListener(v->run.run());LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(8);root.addView(b,lp);return b;
    }
    @Override public void onCreate(Bundle b){
        super.onCreate(b);root=new LinearLayout(this);root.setOrientation(LinearLayout.VERTICAL);root.setPadding(dp(18),dp(18),dp(18),dp(24));
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0xff13091e,0xff050b0a,0xff030408}));
        root.addView(text("RELAY // WORKSPACE",24,PURPLE));
        root.addView(text("A dedicated file-exchange area for development. Paired ADB can access the debuggable Cataphract workspace; Android controls access to other files.",14,WHITE));
        status=text("",15,GREEN);root.addView(status);
        select=button("Authorise shared read/write folder",()->{
            Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
            startActivityForResult(i,PICK);
        });
        refresh=button("Refresh workspace",()->display());
        verify=button("Test actual read/write access",()->work(()->probe()));
        importButton=button("Copy from authorised folder into workspace",()->chooseImport());
        exportButton=button("Publish workspace file to authorised folder",()->chooseExport());
        button("Forget workspace folder permission",()->{
            if(busy)return; Uri old=tree();prefs().edit().remove("tree").apply();
            if(old!=null)try{
                int flags=0;for(android.content.UriPermission p:getContentResolver().getPersistedUriPermissions())if(old.equals(p.getUri())){if(p.isReadPermission())flags|=Intent.FLAG_GRANT_READ_URI_PERMISSION;if(p.isWritePermission())flags|=Intent.FLAG_GRANT_WRITE_URI_PERMISSION;}
                boolean shared=getSharedPreferences("opengym_sync",MODE_PRIVATE).getString("folder","").equals(old.toString())||getSharedPreferences("nexus_discovery",MODE_PRIVATE).getStringSet("folders",java.util.Collections.emptySet()).contains(old.toString()); if(shared){if((flags&Intent.FLAG_GRANT_WRITE_URI_PERMISSION)!=0)getContentResolver().releasePersistableUriPermission(old,Intent.FLAG_GRANT_WRITE_URI_PERMISSION);}else if(flags!=0)getContentResolver().releasePersistableUriPermission(old,flags);
            }catch(Exception e){Toast.makeText(this,"Check Android settings to revoke access",Toast.LENGTH_LONG).show();}
            display();
        });
        button("Back to Relay",()->finish());
        root.addView(text("Use a dedicated folder such as Documents/CataphractRelay. The bridge never executes files, never overwrites existing shared files, and does not request all-files access. Signed APK installation uses Android's separate ADB pairing.",13,0xffaeb9c4));
        ScrollView s=new ScrollView(this);s.setFillViewport(true);s.addView(root);setContentView(s);display();
    }
    @Override public void onResume(){super.onResume();if(status!=null&&!busy)display();}
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request!=PICK||result!=RESULT_OK||data==null||data.getData()==null)return;
        Uri uri=data.getData();int flags=data.getFlags()&(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        if((flags&Intent.FLAG_GRANT_READ_URI_PERMISSION)==0||(flags&Intent.FLAG_GRANT_WRITE_URI_PERMISSION)==0){status.setText("Folder provider did not grant both read and write access.");return;}
        try{
            getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            Uri old=tree();prefs().edit().putString("tree",uri.toString()).apply();
            if(old!=null&&!old.equals(uri)){
                // Keep grants used by other Cataphract features. This only changes the workspace selection.
            }
            display();
        }catch(Exception e){status.setText("Folder grant failed: "+e.getClass().getSimpleName());}
    }
    private void display(){
        try{
            File dir=workspace();File[] files=dir.listFiles();int count=0;if(files!=null)for(File f:files)if(f.isFile())count++;
            Uri t=tree();status.setText("Private workspace: files/relay-workspace ("+count+" files)\nShared folder read: "+permission(t,false)+" | write: "+permission(t,true)+"\nLaptop access: requires authorised ADB pairing; not verified by this screen.");
            importButton.setEnabled(!busy&&permission(t,false));exportButton.setEnabled(!busy&&permission(t,true));
        }catch(Exception e){status.setText("Workspace error: "+e.getClass().getSimpleName());}
    }
    interface Task {String run()throws Exception;}
    private void work(Task task){
        if(busy)return;busy=true;status.setText("Working...");
        for(Button b:new Button[]{select,refresh,verify,importButton,exportButton})b.setEnabled(false);
        new Thread(()->{
            String result;try{result=task.run();}catch(Exception e){result="Operation failed: "+e.getClass().getSimpleName()+": "+e.getMessage();}
            final String output=result;
            runOnUiThread(()->{if(isDestroyed())return;busy=false;select.setEnabled(true);refresh.setEnabled(true);verify.setEnabled(true);display();status.append("\n\n"+output);});
        },"relay-workspace").start();
    }
    private static class Doc {final String name;final Uri uri;Doc(String n,Uri u){name=n;uri=u;}}
    private List<Doc> children(Uri t)throws IOException{
        if(!permission(t,false))throw new IOException("Read permission missing");
        String id=DocumentsContract.getTreeDocumentId(t);Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(t,id);
        ArrayList<Doc> result=new ArrayList<>();
        String[] columns={DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE};
        try(Cursor c=getContentResolver().query(children,columns,null,null,null)){
            if(c==null)throw new IOException("Cannot list folder");
            while(c.moveToNext()&&result.size()<200){
                if(!DocumentsContract.Document.MIME_TYPE_DIR.equals(c.getString(2)))result.add(new Doc(c.getString(1),DocumentsContract.buildDocumentUriUsingTree(t,c.getString(0))));
            }
        }
        return result;
    }
    private void chooseImport(){
        if(busy)return;Uri t=tree();if(!permission(t,false))return;
        work(()->{List<Doc> docs=children(t);runOnUiThread(()->{
            if(isDestroyed())return;
            if(docs.isEmpty()){Toast.makeText(this,"Folder has no readable files",Toast.LENGTH_SHORT).show();return;}
            String[] names=new String[docs.size()];for(int i=0;i<names.length;i++)names[i]=docs.get(i).name;
            new AlertDialog.Builder(this).setTitle("Copy a file into Relay").setItems(names,(dialog,index)->{
                Doc d=docs.get(index);work(()->importDoc(d));}).setNegativeButton("Cancel",null).show();
        });return "Choose a file from the authorised folder." ;});
    }
    private void chooseExport(){
        if(busy)return;Uri t=tree();if(!permission(t,true))return;
        try{
            File[] files=workspace().listFiles(File::isFile);
            if(files==null||files.length==0){status.append("\nWorkspace is empty.");return;}
            String[] names=new String[files.length];for(int i=0;i<files.length;i++)names[i]=files[i].getName();
            new AlertDialog.Builder(this).setTitle("Publish a copy").setItems(names,(dialog,index)->work(()->publish(t,files[index]))).setNegativeButton("Cancel",null).show();
        }catch(Exception e){status.append("\nCannot list workspace.");}
    }
    static String safeName(String name){
        if(name==null)name="file";
        String n=name.replaceAll("[^A-Za-z0-9._ -]","_");
        if(n.length()>100)n=n.substring(n.length()-100);
        if(n.isEmpty()||n.equals(".")||n.equals("..")||n.startsWith("."))n="file-"+n.replace('.','_');
        return n;
    }
    static long copy(InputStream input,OutputStream output,long limit)throws IOException{
        if(input==null||output==null){if(input!=null)input.close();if(output!=null)output.close();throw new IOException("Cannot open file");}
        try(InputStream in=input;OutputStream out=output){
            byte[] buf=new byte[32768];long total=0;int n;
            while((n=in.read(buf))!=-1){if(n==0){int v=in.read();if(v<0)break;if(++total>limit)throw new IOException("File exceeds size limit");out.write(v);continue;}total+=n;if(total>limit)throw new IOException("File exceeds size limit");out.write(buf,0,n);}
            out.flush();return total;
        }
    }
    private String importDoc(Doc d)throws IOException{
        File dir=workspace();File dest=File.createTempFile("in-", "-"+safeName(d.name),dir);
        boolean success=false;
        try{long n=copy(getContentResolver().openInputStream(d.uri),new FileOutputStream(dest),LIMIT);success=true;return "Imported "+n+" bytes as "+dest.getName();}
        finally{if(!success)dest.delete();}
    }
    private Uri create(Uri t,String name)throws IOException{
        if(!permission(t,true))throw new IOException("Write permission missing");
        Uri parent=DocumentsContract.buildDocumentUriUsingTree(t,DocumentsContract.getTreeDocumentId(t));
        Uri item=DocumentsContract.createDocument(getContentResolver(),parent,"application/octet-stream",name);
        if(item==null)throw new IOException("Provider cannot create document");return item;
    }
    private String publish(Uri t,File f)throws IOException{
        if(!f.getCanonicalFile().getParentFile().equals(workspace().getCanonicalFile())||!f.isFile())throw new IOException("Invalid workspace path");
        Uri item=create(t,"relay-"+java.util.UUID.randomUUID().toString().substring(0,8)+"-"+safeName(f.getName()));boolean ok=false;
        try{long n=copy(new FileInputStream(f),getContentResolver().openOutputStream(item,"w"),LIMIT);ok=true;return "Published "+n+" bytes to authorised folder.";}
        finally{if(!ok)try{DocumentsContract.deleteDocument(getContentResolver(),item);}catch(Exception ignored){}}
    }
    private String probe()throws IOException{
        byte[] expected=new byte[256];new SecureRandom().nextBytes(expected);
        File tmp=File.createTempFile("probe-", ".bin",workspace());
        try{copy(new ByteArrayInputStream(expected),new FileOutputStream(tmp),LIMIT);if(!Arrays.equals(expected,readSmall(new FileInputStream(tmp))))throw new IOException("Private read-back mismatch");}
        finally{tmp.delete();}
        Uri t=tree();if(!permission(t,true))return "Private workspace read/write passed. No authorised shared write folder.";
        Uri doc=create(t,"relay-probe-"+java.util.UUID.randomUUID()+".bin");
        try{
            copy(new ByteArrayInputStream(expected),getContentResolver().openOutputStream(doc,"w"),LIMIT);
            if(!Arrays.equals(expected,readSmall(getContentResolver().openInputStream(doc))))throw new IOException("Shared read-back mismatch");
            return "Private workspace and authorised shared folder read/write passed.";
        }finally{try{DocumentsContract.deleteDocument(getContentResolver(),doc);}catch(Exception ignored){}}
    }
    private static byte[] readSmall(InputStream in)throws IOException{ByteArrayOutputStream out=new ByteArrayOutputStream();copy(in,out,1024);return out.toByteArray();}
}