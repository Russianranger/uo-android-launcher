package io.github.russianranger.trasc;

import android.Manifest;
import android.app.Activity;
import android.content.*;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.DocumentsContract;
import android.webkit.*;
import org.json.*;
import java.io.*;
import java.util.Properties;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.zip.*;

/** Local asset UI; no remote page can access the native bridge. */
public final class MainActivity extends Activity {
    private WebView web;
    private RuntimeManager runtime;
    private ClientRuntime client;
    private ControllerManager controller;
    private SessionPreferences sessionPreferences;
    private final ExecutorService tasks=Executors.newFixedThreadPool(3);
    private String pickerId,pickerKind,exportPath;
    private static final int IMPORT=10,FOLDER=11,EXPORT=12;
    // Activity recreation must not recover or remove a snapshot still being written.
    private static final ReentrantLock SESSION_ARCHIVES=new ReentrantLock();
    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        sessionPreferences=new SessionPreferences(getFilesDir());
        android.widget.TextView opening=new android.widget.TextView(this);opening.setPadding(24,24,24,24);opening.setText("Checking your saved session…");setContentView(opening);
        android.os.Handler progress=new android.os.Handler(android.os.Looper.getMainLooper());
        Runnable refresh=new Runnable(){public void run(){if(isDestroyed()||web!=null)return;RuntimeManager existing=RuntimeManager.existing();if(existing!=null&&existing.session.busy)opening.setText(existing.session.status);progress.postDelayed(this,500);}};
        progress.post(refresh);
        submit(()->{
            Exception failure=null;
            SESSION_ARCHIVES.lock();
            try{SessionArchive.recover(getFilesDir(),sessionPreferences);SessionArchive.remove(new File(getFilesDir(),"session-restore-staging").toPath());cleanupIncompleteSessionBackups();}
            catch(Exception error){failure=error;}
            finally{SESSION_ARCHIVES.unlock();}
            Exception error=failure;
            runOnUiThread(()->{progress.removeCallbacks(refresh);if(isDestroyed())return;if(error!=null){opening.setText("Session recovery needs attention. Your retained installation has not been started. Close and reopen the app to retry.\n\n"+error.getMessage());return;}initializeUi();});
        });
    }
    private void initializeUi(){
        runtime=RuntimeManager.get(this);client=ClientRuntime.get(this);
        getWindow().setStatusBarColor(0xff17131e);getWindow().setNavigationBarColor(0xff17131e);
        web=new WebView(this);setContentView(web);
        controller=new ControllerManager(this,runtime.work,event->{});
        WebSettings settings=web.getSettings();settings.setJavaScriptEnabled(true);settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(false);settings.setAllowContentAccess(false);settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        web.addJavascriptInterface(new Bridge(),"Memento");
        web.setWebViewClient(new WebViewClient(){
            @Override public WebResourceResponse shouldInterceptRequest(WebView view,WebResourceRequest request){
                Uri uri=request.getUrl();String path=uri.getPath();
                if(!"https".equals(uri.getScheme())||!"app.memento.local".equals(uri.getHost())||path==null||!path.matches("/[A-Za-z0-9_.-]+"))return blocked();
                try{String mime=path.endsWith(".js")?"application/javascript":path.endsWith(".css")?"text/css":path.endsWith(".png")?"image/png":path.endsWith(".webp")?"image/webp":"text/html";
                    WebResourceResponse response=new WebResourceResponse(mime,"UTF-8",getAssets().open("ui"+path));
                    java.util.Map<String,String> headers=new java.util.HashMap<>();headers.put("Content-Security-Policy","default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self'; connect-src 'none'; base-uri 'none'; form-action 'none'");response.setResponseHeaders(headers);return response;
                }catch(IOException e){return blocked();}
            }
            private WebResourceResponse blocked(){return new WebResourceResponse("text/plain","UTF-8",new ByteArrayInputStream(new byte[0]));}
            @Override public boolean shouldOverrideUrlLoading(WebView view,WebResourceRequest request){return true;}
            @Override public boolean onRenderProcessGone(WebView view,RenderProcessGoneDetail detail){runtime.recordFailure("ui",new IOException("WebView renderer exited"));web=null;view.destroy();recreate();return true;}
        });
        web.loadUrl("https://app.memento.local/index.html");
        if(android.os.Build.VERSION.SDK_INT>=33)requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS},20);
    }
    private void service(){startForegroundService(new Intent(this,ServerService.class));}
    private void submit(Runnable task){try{tasks.execute(task);}catch(RejectedExecutionException ignored){}}
    private void reply(String id,Object result,Exception error){
        try{JSONObject value=new JSONObject().put("ok",error==null);if(error==null)value.put("result",result);else value.put("error",String.valueOf(error.getMessage()));
            String script="window.nativeReply("+JSONObject.quote(id)+","+value+")";
            runOnUiThread(()->{if(web!=null&&!isDestroyed())web.evaluateJavascript(script,null);});
        }catch(Exception ignored){}
    }
    private JSONObject realm(String operation,JSONObject args)throws Exception {
        JSONObject response=runtime.request(operation,args);
        if(!response.getBoolean("ok"))throw new IOException(response.optString("error"));
        return response.getJSONObject("result");
    }
    private void requireIdle(JSONObject state)throws Exception {
        JSONArray jobs=state.getJSONArray("jobs");
        for(int i=0;i<jobs.length();i++){
            JSONObject job=jobs.getJSONObject(i);
            if(java.util.Arrays.asList("queued","running").contains(job.optString("status")))
                throw new IOException("Wait for the current realm task to finish: "+job.optString("message"));
        }
    }
    private void awaitServer()throws Exception {
        JSONObject state=realm("state",new JSONObject());requireIdle(state);
        if(!state.optBoolean("mono_ready"))throw new IOException("Open Build and prepare the Mono compiler first");
        if(state.optBoolean("ready"))return;
        String jobId=state.optBoolean("running")?null:realm("server_start",new JSONObject()).getString("id");
        long deadline=android.os.SystemClock.elapsedRealtime()+660000;int dropped=0;
        while(android.os.SystemClock.elapsedRealtime()<deadline){
            runtime.session.checkCancelled();
            JSONObject response;
            try{response=runtime.request("state",new JSONObject());dropped=0;}
            catch(IOException connection){
                // One local state poll can drop while Memento starts (a Pixel 9 Pro logged
                // "unexpected end of stream"); the start job keeps running, so poll again.
                // Timeouts, a stopped runtime and repeated drops still end the launch.
                if(connection instanceof java.net.SocketTimeoutException||!runtime.alive()||++dropped>=3)throw connection;
                Thread.sleep(500);continue;
            }
            if(!response.getBoolean("ok"))throw new IOException(response.optString("error"));
            state=response.getJSONObject("result");
            boolean jobDone=jobId==null;
            if(jobId!=null){
                JSONArray jobs=state.getJSONArray("jobs");boolean found=false;
                for(int i=0;i<jobs.length();i++){
                    JSONObject job=jobs.getJSONObject(i);if(!jobId.equals(job.optString("id")))continue;
                    found=true;
                    if("error".equals(job.optString("status")))throw new IOException(job.optString("error","Server startup failed. Open server.log."));
                    jobDone="done".equals(job.optString("status"));break;
                }
                if(!found)throw new IOException("Server startup task disappeared. Open the Journal for logs.");
            }
            if(jobDone&&state.optBoolean("ready"))return;
            if(jobDone&&!state.optBoolean("running"))throw new IOException("Server stopped before it was ready. Open server.log.");
            Thread.sleep(500);
        }
        throw new IOException("Server is still starting. Check server.log; it has been left running.");
    }
    private void awaitClient(JSONObject options)throws Exception {
        runtime.session.checkCancelled();
        if(!client.alive())client.start(options);
        long deadline=android.os.SystemClock.elapsedRealtime()+180000;
        while(android.os.SystemClock.elapsedRealtime()<deadline){
            runtime.session.checkCancelled();JSONObject state=client.state(),launch=state.optJSONObject("launch");
            if(launch!=null&&launch.has("error"))throw new IOException(launch.optString("error"));
            if(state.optBoolean("display_ready"))return;
            if(!state.optBoolean("alive"))throw new IOException("Client stopped. Open the Journal for logs.");
            Thread.sleep(500);
        }
        throw new IOException("Client is still preparing its display. Check the Journal, then use Return to client when ready.");
    }
    /** Build tab checkmarks: read from installed files so they survive restarts. */
    private JSONObject setupState()throws Exception {
        boolean installed=SetupProgress.runtime(runtime.rootfs),mono=SetupProgress.mono(runtime.rootfs),built=SetupProgress.server(runtime.work);
        boolean imported=SetupProgress.client(runtime.work),clientRuntime=client.installed();
        JSONObject info=null,build=null;
        if(imported)try{info=ClientRuntime.json(new File(runtime.work,"client/current/memento-client.json"));}catch(Exception unreadable){imported=false;}
        if(built)try{build=ClientRuntime.json(new File(runtime.work,"server/memento-build.json"));}catch(Exception unreadable){build=null;}
        boolean dotnet=SetupProgress.dotnet(runtime.work,imported,info!=null&&info.optBoolean("self_contained"));
        JSONObject out=new JSONObject().put("runtime",installed).put("mono",mono).put("server",built).put("client",imported)
            .put("client_runtime",clientRuntime).put("dotnet",dotnet).put("next",SetupProgress.next(installed,mono,built,imported,clientRuntime,dotnet));
        if(build!=null)out.put("build",new JSONObject().put("revision",build.optString("revision")).put("ref",build.optString("ref")));
        if(info!=null)out.put("client_info",new JSONObject().put("executable",info.optString("executable")).put("architecture",info.optString("architecture"))
            .put("self_contained",info.optBoolean("self_contained")).put("dotnet_version",info.optString("dotnet_version")));
        return out;
    }
    private JSONObject launchSession(boolean withClient,JSONObject options)throws Exception {
        LaunchSequence.run(new LaunchSequence.Host(){
            public void checkSetup(boolean includeClient)throws Exception {
                if(!runtime.installed())throw new IOException("Open Build and install the realm runtime first");
                if(!new File(runtime.work,"server/WorldLinux.exe").isFile())throw new IOException("Open Build and pull & build the server first");
                if(includeClient){
                    if(!client.installed())throw new IOException("Open Build and install the client runtime first");
                    File metadata=new File(client.client,"memento-client.json");
                    if(!metadata.isFile())throw new IOException("Open Build and import the complete Memento client first");
                    if(!ClientRuntime.json(metadata).optBoolean("self_contained")&&!new File(client.dotnet,"dotnet.exe").isFile())throw new IOException("Open Build and prepare the required .NET runtime first");
                    if(client.busy)throw new IOException("Finish the current client setup task first");
                }
            }
            public void progress(String message)throws Exception {runtime.session.progress(message);}
            public void openRuntime()throws Exception {runtime.start();}
            public void awaitServer()throws Exception {MainActivity.this.awaitServer();}
            public void awaitClient()throws Exception {MainActivity.this.awaitClient(options);}
        },withClient);
        runtime.session.checkCancelled();
        if(withClient)runOnUiThread(()->{if(!isDestroyed()&&!runtime.session.closing())startActivity(new Intent(MainActivity.this,ClientActivity.class));});
        return new JSONObject().put("message",runtime.session.status);
    }
    private void cleanupIncompleteSessionBackups()throws IOException {
        File folder=new File(getFilesDir(),"work/exports");
        if(!java.nio.file.Files.isDirectory(folder.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS))return;
        File[] files=folder.listFiles();if(files==null)throw new IOException("Cannot inspect incomplete session backups");
        for(File file:files)if(file.getName().matches("memento-session-(before-restore-)?[0-9]+-[a-f0-9]{8}\\.zip\\.pending")&&java.nio.file.Files.isRegularFile(file.toPath(),java.nio.file.LinkOption.NOFOLLOW_LINKS))java.nio.file.Files.delete(file.toPath());
    }
    private JSONObject sessionPreview(File archive,String relative)throws Exception {
        Properties info=SessionArchive.preview(archive,text->runtime.session.status=text);
        JSONObject ui=new JSONObject(SessionArchive.archivedPreferences(archive));
        JSONArray components=new JSONArray();for(String name:info.getProperty("components","").split(","))if(!name.trim().isEmpty())components.put(name.trim());
        return new JSONObject().put("file",relative).put("created_at",Double.parseDouble(info.getProperty("created_at","0")))
            .put("bytes",archive.length()).put("unpacked_bytes",Long.parseLong(info.getProperty("uncompressed_bytes","0")))
            .put("files",Long.parseLong(info.getProperty("entries","0"))).put("components",components)
            .put("version",info.getProperty("app_version","")).put("excluded",info.getProperty("excluded","")).put("ui",ui);
    }
    private JSONObject transferUi(JSONObject args)throws Exception {
        JSONObject ui=args.optJSONObject("ui");return ui==null?new JSONObject(sessionPreferences.read()):ui;
    }
    private File createSessionSnapshot(JSONObject ui,boolean beforeRestore)throws Exception {
        File archive=LocalSessionBackups.createPath(runtime.work,beforeRestore),pendingArchive=new File(archive.getPath()+".pending");
        try{
            SessionArchive.create(runtime.home,pendingArchive,BuildConfig.VERSION_NAME,ui.toString(),text->runtime.session.status=text);
            java.nio.file.Files.move(pendingArchive.toPath(),archive.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            SessionArchive.syncDirectory(archive.toPath().getParent());
            return archive;
        }finally{if(pendingArchive.exists())SessionArchive.remove(pendingArchive.toPath());}
    }
    private JSONObject backupSession(JSONObject args)throws Exception {
        SESSION_ARCHIVES.lock();
        try{return backupSessionLocked(args);}finally{SESSION_ARCHIVES.unlock();}
    }
    private JSONObject backupSessionLocked(JSONObject args)throws Exception {
        if(!runtime.installed())throw new IOException("Install the realm runtime before creating a complete session backup");
        JSONObject ui=transferUi(args);
        try{
            ServerService.closeSession(runtime,client);
            File archive=createSessionSnapshot(ui,false);
            return new JSONObject().put("message","Complete session backup ready. Export it outside the app.").put("file","exports/"+archive.getName());
        }finally{if(!client.alive()&&!runtime.alive())stopService(new Intent(MainActivity.this,ServerService.class));}
    }
    private JSONObject restoreSession(JSONObject args)throws Exception {
        SESSION_ARCHIVES.lock();
        try{return restoreSessionLocked(args);}finally{SESSION_ARCHIVES.unlock();}
    }
    private JSONObject restoreSessionLocked(JSONObject args)throws Exception {
        File archive=LocalSessionBackups.archive(runtime.work,args.getString("file"));
        // Complete validation happens before closing or touching the current session.
        sessionPreview(archive,args.getString("file"));
        JSONObject currentUi=transferUi(args);File staging=new File(runtime.home,"session-restore-staging"),rollback=null;
        try{
            ServerService.closeSession(runtime,client);
            if(runtime.installed())rollback=createSessionSnapshot(currentUi,true);
            SessionArchive.remove(staging.toPath());
            SessionArchive.restore(archive,staging,text->runtime.session.status=text);
            JSONObject restoredUi=new JSONObject(SessionArchive.restoredPreferences(staging));
            sessionPreferences.write(currentUi.toString());
            SessionArchive.activate(runtime.home,staging,sessionPreferences,text->runtime.session.status=text);
            boolean cleanupPending=new File(runtime.home,SessionArchive.TRANSACTION).exists();
            runOnUiThread(()->{if(!isDestroyed()&&controller!=null)controller.reload();});runtime.status=cleanupPending?"Session restored. Close and reopen the app to finish previous-session cleanup.":"Complete session restored. Ready to open your realm.";client.status=client.installed()?"FEX / ARM64EC runtime ready.":"Install the FEX client runtime to use the new engine.";
            JSONObject result=new JSONObject().put("message",cleanupPending?runtime.status:"Complete session restored. Use Play to reopen it.").put("ui",restoredUi).put("ui_revision",sessionPreferences.state().optString("revision"));
            if(rollback!=null)result.put("rollback_backup","exports/"+rollback.getName());
            return result;
        }finally{
            // A failed recovery keeps its staged/original trees for the next startup.
            if(!new File(runtime.home,SessionArchive.TRANSACTION).exists())SessionArchive.remove(staging.toPath());
            if(!client.alive()&&!runtime.alive())stopService(new Intent(MainActivity.this,ServerService.class));
        }
    }
    private void requireRecovered(String operation)throws IOException {
        if(new File(getFilesDir(),SessionArchive.TRANSACTION).exists()&&!java.util.Arrays.asList("native_state","client_native_state","state","logs","export_logs","backups","session_backups","session_ui_preferences","export").contains(operation))throw new IOException("Session recovery is incomplete. Close and reopen the app to finish it.");
    }
    final class Bridge {
        @JavascriptInterface public void call(String id,String operation,String input){submit(()->{
            boolean guarded=false;
            try{requireRecovered(operation);JSONObject args=new JSONObject(input);Object result;
                if(java.util.Arrays.asList("session_close","session_cancel").contains(operation)){
                    runtime.session.beginShutdown();guarded=true;
                }else if(!java.util.Arrays.asList("native_state","client_native_state","state","logs","export_logs","controller_open","client_view","pick","export","backups","backup_preview","settings_read","session_backups","session_ui_preferences").contains(operation)){
                    runtime.session.begin("Working · "+operation.replace('_',' '));guarded=true;
                    runtime.session.cancellable=java.util.Arrays.asList("session_play","server_start").contains(operation);
                }
                switch(operation){
                    case "native_state":result=runtime.nativeState().put("setup",setupState());break;
                    case "client_native_state":result=client.state();break;
                    case "runtime_install":service();runtime.installOnline();result=runtime.nativeState();break;
                    case "runtime_start":service();runtime.start();result=runtime.nativeState();break;
                    case "runtime_stop":runtime.stop();if(!client.alive()&&!client.busy)stopService(new Intent(MainActivity.this,ServerService.class));result=runtime.nativeState();break;
                    case "client_runtime_online":service();result=client.installOnline();break;
                    case "session_play":service();result=launchSession(true,args);break;
                    case "server_start":service();result=launchSession(false,args);break;
                    case "session_close":case "session_cancel":service();result=ServerService.closeSession(runtime,client);if(!client.alive()&&!runtime.alive())stopService(new Intent(MainActivity.this,ServerService.class));break;
                    case "client_start":service();result=client.start(args);break;
                    case "save_backup":service();runtime.start();requireIdle(realm("state",new JSONObject()));client.stop();result=realm("save_backup",args);break;
                    case "client_stop":client.stop();result=client.state();break;
                    case "client_view":if(!client.state().optBoolean("display_ready"))throw new IOException("Wait for the client display and controls to finish preparing");runOnUiThread(()->startActivity(new Intent(MainActivity.this,ClientActivity.class)));result=new JSONObject();break;
                    case "controller_open":if(runtime.session.busy)throw new IOException("Finish the current launch or setup task first");runOnUiThread(()->{controller.reload();new ControllerDialog(MainActivity.this,controller,()->{}).show();reply(id,new JSONObject(),null);});return;
                    case "logs":result=runtime.logs(args.optString("name","runtime.log"));break;
                    case "export_logs":result=runtime.exportLogs();break;
                    case "backups":result=LocalBackups.inventory(runtime.work);break;
                    case "session_backups":result=LocalSessionBackups.inventory(runtime.work);break;
                    case "session_ui_preferences":result=sessionPreferences.state();break;
                    case "session_backup_preview":result=sessionPreview(LocalSessionBackups.archive(runtime.work,args.getString("file")),args.getString("file"));break;
                    case "session_backup":service();result=backupSession(args);break;
                    case "session_restore":service();result=restoreSession(args);break;
                    case "discard_import":{
                        String name=args.getString("file");if(!name.matches("[0-9a-f-]{36}\\.zip"))throw new IOException("Invalid pending import");
                        File file=TarExtractor.path(runtime.work,"incoming/"+name);if(file.isFile()&&!file.delete())throw new IOException("Could not discard the pending import");
                        result=new JSONObject().put("message","Import cancelled");break;
                    }
                    case "pick":if(runtime.session.busy)throw new IOException("Finish the current launch or setup task first");runOnUiThread(()->pick(id,args.optString("kind","client")));return;
                    case "export":runOnUiThread(()->export(id,args.optString("path")));return;
                    default:
                        service();
                        synchronized(client){
                            if(java.util.Arrays.asList("import_client_zip","prepare_dotnet","pull_compile","import_server_zip","compile_server","restore_world").contains(operation)&&(client.alive()||client.busy))throw new IOException("Stop the client before changing its files or world");
                            if(!"state".equals(operation))runtime.start();
                            if(java.util.Arrays.asList("save_backup","backup_world","restore_world","settings_save","settings_undo").contains(operation))requireIdle(realm("state",new JSONObject()));
                            JSONObject response=runtime.request(operation,args);if(!response.getBoolean("ok"))throw new IOException(response.optString("error"));result=response.get("result");
                        }
                }
                reply(id,result,null);
            }catch(Exception e){if(guarded)runtime.session.status=e.getMessage();runtime.recordFailure(operation,e);reply(id,null,e);}
            finally{if(guarded)runtime.session.finish();}
        });}
    }
    private void pick(String id,String kind){
        if(pickerId!=null){reply(id,null,new IOException("Finish the current file picker first"));return;}
        pickerId=id;pickerKind=kind;
        Intent intent=kind.equals("client-folder")?new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE):new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try{startActivityForResult(intent,kind.equals("client-folder")?FOLDER:IMPORT);}catch(Exception e){pickerId=null;reply(id,null,e);}
    }
    private File exportFile(String path)throws IOException{File file=TarExtractor.path(runtime.work,path);if(!path.startsWith("exports/")||!file.isFile())throw new IOException("Select an exported backup or log archive");return file;}
    private void export(String id,String path){
        if(pickerId!=null){reply(id,null,new IOException("Finish the current file picker first"));return;}
        try{File file=exportFile(path);pickerId=id;exportPath=path;startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip").putExtra(Intent.EXTRA_TITLE,file.getName()),EXPORT);}catch(Exception e){pickerId=null;reply(id,null,e);}
    }
    private void zipTree(Uri tree,String doc,String prefix,ZipOutputStream out,int[] count,long[] bytes)throws Exception{
        if(prefix.split("/").length>48)throw new IOException("Folder nesting is too deep");
        Uri children=DocumentsContract.buildChildDocumentsUriUsingTree(tree,doc);
        String[] columns={DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE};
        try(Cursor cursor=getContentResolver().query(children,columns,null,null,null)){
            if(cursor==null)throw new IOException("Cannot read selected folder");
            while(cursor.moveToNext()){
                if(++count[0]>250000)throw new IOException("Too many imported files");
                String child=cursor.getString(0),name=cursor.getString(1),mime=cursor.getString(2);
                if(name==null||name.equals(".")||name.equals("..")||name.contains("/")||name.contains("\\")||name.contains(":"))throw new IOException("Unsupported filename");
                String relative=prefix+name;
                if(DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)){zipTree(tree,child,relative+"/",out,count,bytes);continue;}
                runtime.status="Importing · "+count[0]+" files · "+bytes[0]/1048576+" MB";
                out.putNextEntry(new ZipEntry(relative));
                try(InputStream in=getContentResolver().openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree,child))){
                    if(in==null)throw new IOException("Cannot read "+name);byte[] buffer=new byte[1024*1024];int n;
                    while((n=in.read(buffer))!=-1){bytes[0]+=n;if(bytes[0]>32L*1024*1024*1024||runtime.home.getUsableSpace()<128L*1024*1024)throw new IOException("Import exceeds available storage");out.write(buffer,0,n);}
                }out.closeEntry();
            }
        }
    }
    @Override protected void onActivityResult(int request,int code,Intent data){
        super.onActivityResult(request,code,data);if(request!=IMPORT&&request!=FOLDER&&request!=EXPORT)return;
        String id=pickerId,kind=pickerKind,path=exportPath;pickerId=null;if(id==null)return;
        if(code!=RESULT_OK||data==null||data.getData()==null){reply(id,null,new IOException("File selection cancelled"));return;}
        Uri uri=data.getData();service();submit(()->{File temp=null;boolean guarded=false;
            try{
                if(request==EXPORT){try(InputStream in=new FileInputStream(exportFile(path));OutputStream out=getContentResolver().openOutputStream(uri,"wt")){if(out==null)throw new IOException("Cannot write destination");byte[] b=new byte[1024*1024];int n;while((n=in.read(b))!=-1)out.write(b,0,n);}LocalBackups.markExported(runtime.work,path);LocalSessionBackups.markExported(runtime.work,path);reply(id,new JSONObject().put("message","File exported"),null);return;}
                requireRecovered("import");
                runtime.session.begin("Importing selected files…");guarded=true;
                synchronized(client){
                    if(!kind.equals("session")&&(client.alive()||client.busy))throw new IOException("Stop the client before importing");
                    client.busy=true;
                }
                try{
                    temp=new File(runtime.work,"incoming/"+java.util.UUID.randomUUID()+".zip");
                    if(request==FOLDER){try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(temp))){zip.setLevel(0);zipTree(uri,DocumentsContract.getTreeDocumentId(uri),"",zip,new int[]{0},new long[]{0});}}
                    else try(InputStream in=getContentResolver().openInputStream(uri)){if(in==null)throw new IOException("Cannot read file");RuntimeManager.copy(in,temp);}
                }finally{client.busy=false;}
                if(kind.equals("runtime")){runtime.beginInstall();try{runtime.installArchive(temp);}finally{runtime.installing=false;}reply(id,runtime.nativeState(),null);}
                else if(kind.equals("client-runtime")){reply(id,client.installOffline(temp),null);}
                else if(kind.equals("session")){reply(id,sessionPreview(temp,temp.getName()),null);temp=null;}
                else{
                    synchronized(client){
                        if(client.alive()||client.busy)throw new IOException("Stop the client before importing");
                        runtime.start();
                        JSONObject response=runtime.request(kind.equals("world")?"preview_world":kind.equals("server")?"import_server_zip":"import_client_zip",new JSONObject().put("file",temp.getName()));
                        if(!response.getBoolean("ok"))throw new IOException(response.optString("error"));reply(id,response.get("result"),null);temp=null;
                    }
                }
            }catch(Exception e){runtime.recordFailure("import_export",e);reply(id,null,e);}finally{if(temp!=null)temp.delete();if(guarded)runtime.session.finish();if(!client.alive()&&!client.busy&&!runtime.alive()&&!runtime.session.busy)stopService(new Intent(MainActivity.this,ServerService.class));}
        });
    }
    @Override public void onBackPressed(){super.onBackPressed();}
    @Override protected void onDestroy(){if(controller!=null)controller.close();if(web!=null){web.removeJavascriptInterface("Memento");web.destroy();web=null;}tasks.shutdown();super.onDestroy();}
}
