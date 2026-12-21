package cn.xinyu.guard;

import android.app.Activity;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.media.*;
import android.webkit.*;
import org.json.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

public final class Main extends Activity {
    private WebView web;
    private SharedPreferences prefs;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Map<Integer,Uri> selected=new HashMap<>();
    private int serial,remaining;
    private static final int PICK_AUDIO=4;
    private volatile ImportTask currentImport;

    private final class ImportTask {
        boolean cancelled(){return currentImport!=this;}
        void progress(String label){
            if(cancelled())throw new CancellationException();
            runOnUiThread(()->{if(!cancelled())event("progress",label);});
        }
        void finish(String type,String data){
            runOnUiThread(()->{
                if(cancelled())return;
                currentImport=null;
                web.setKeepScreenOn(false);
                event(type,data);
            });
        }
    }
    private ImportTask beginImport(){
        currentImport=new ImportTask();
        web.setKeepScreenOn(true);
        return currentImport;
    }
    private final ExecutorService audio=Executors.newSingleThreadExecutor();
    private org.vosk.Model model;
    private volatile Recording mic;
    private static final class Recording {volatile boolean stop, ready;}
    private static final String BASE="https://ui.invalid/";

    @Override public void onCreate(Bundle saved){
        super.onCreate(saved);
        prefs=getSharedPreferences("local",MODE_PRIVATE);
        web=new WebView(this);
        WebSettings settings=web.getSettings();
        settings.setAllowFileAccess(false);
        settings.setAllowContentAccess(false);
        settings.setJavaScriptEnabled(true);
        settings.setTextZoom(100);
        settings.setCacheMode(WebSettings.LOAD_NO_CACHE);
        web.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){return true;}
            @Override public WebResourceResponse shouldInterceptRequest(WebView v,WebResourceRequest r){
                String url=r.getUrl().toString(), mime=null;
                if(url.equals(BASE+"index.html")) mime="text/html";
                if(url.equals(BASE+"app.js")) mime="application/javascript";
                if(url.equals(BASE+"style.css")) mime="text/css";
                if(url.equals(BASE+"serif.woff2")) mime="font/woff2";
                if(mime!=null)try{
                    return new WebResourceResponse(mime,mime.startsWith("font")?null:"UTF-8",getAssets().open(url.substring(BASE.length())));
                }catch(IOException ignored){}
                return new WebResourceResponse("text/plain","UTF-8",new ByteArrayInputStream(new byte[0]));
            }
        });
        web.addJavascriptInterface(new Bridge(),"Guard");
        setContentView(web);
        web.loadUrl(BASE+"index.html");
    }

    private void event(String type,Object data){
        String js="receive("+JSONObject.quote(type)+","+(data instanceof String ? JSONObject.quote((String)data) : String.valueOf(data))+")";
        runOnUiThread(()->{if(!isDestroyed()&&!isFinishing())web.evaluateJavascript(js,null);});
    }
    private void error(String message){event("error",message);}

    public final class Bridge {
        @JavascriptInterface public void exit(){runOnUiThread(()->moveTaskToBack(true));}
        @JavascriptInterface public boolean remember(){return prefs.getBoolean("remember",true);}
        @JavascriptInterface public void setRemember(boolean b){prefs.edit().putBoolean("remember",b).apply();}
        @JavascriptInterface public void save(String records){
            prefs.edit().putString("v2",records).remove("records").apply();
        }
        @JavascriptInterface public String records(){
            if(prefs.contains("v2"))return prefs.getString("v2","[]");
            JSONArray out=new JSONArray();
            try{
                JSONArray old=new JSONArray(prefs.getString("records","[]"));
                for(int i=old.length()-1;i>=0;i--){
                    JSONArray a=old.optJSONArray(i);
                    if(a==null)continue;
                    JSONObject answer=new JSONObject().put("level","旧版记录").put("summary",a.optString(2));
                    out.put(new JSONObject().put("legacy",a.optString(0)).put("text",a.optString(1)).put("answer",answer));
                }
            }catch(JSONException ignored){}
            return out.toString();
        }
        @JavascriptInterface public void pick(int max){
            runOnUiThread(()->{
                remaining=Math.min(max,5-selected.size());
                if(remaining<=0){error("最多添加 5 张截图");return;}
                Intent pick=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("image/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE,remaining>1);
                try{startActivityForResult(pick,1);}
                catch(ActivityNotFoundException e){error("没有可用的图片选择器");}
            });
        }
        @JavascriptInterface public void drop(int id){runOnUiThread(()->selected.remove(id));}
        @JavascriptInterface public void speech(){runOnUiThread(Main.this::speech);}
        @JavascriptInterface public void pickAudio(){
            runOnUiThread(()->{
                Intent pick=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("audio/*");
                try{startActivityForResult(pick,PICK_AUDIO);}
                catch(ActivityNotFoundException e){
                    try{startActivityForResult(pick.setAction(Intent.ACTION_GET_CONTENT),PICK_AUDIO);}
                    catch(ActivityNotFoundException ignored){error("没有可用的音频文件选择器");}
                }
            });
        }
        @JavascriptInterface public void cancelImport(){
            runOnUiThread(()->{if(currentImport!=null)currentImport.finish("cancelled","");});
        }
        @JavascriptInterface public void extract(String ids){
            runOnUiThread(()->{
                List<Uri> files=resolve(ids);
                if(files==null||files.isEmpty()){error("请重新选择图片");return;}
                ImportTask job=beginImport();
                worker.execute(()->extractBatch(files,job));
            });
        }
        @JavascriptInterface public void analyze(String text,String ids){
            runOnUiThread(()->{
                List<Uri> files=resolve(ids);
                if(files==null||(files.isEmpty()&&text.trim().isEmpty())){error("请重新添加对话");return;}
                worker.execute(()->{
                    try{event("result",DeepSeek.ask(Main.this,text,files));}
                    catch(IOException e){error(e.getMessage()==null?"连接中断，请重试":e.getMessage());}
                    catch(OutOfMemoryError e){error("图片太大，请分批添加");}
                    catch(Exception e){error("报告生成失败，请重试");}
                });
            });
        }
    }
    private List<Uri> resolve(String ids){
        try{
            List<Uri> uris=new ArrayList<>();
            JSONArray a=new JSONArray(ids);
            if(a.length()>5)return null;
            for(int i=0;i<a.length();i++){
                Uri u=selected.get(a.getInt(i));
                if(u==null)return null;
                uris.add(u);
            }
            return uris;
        }catch(JSONException e){return null;}
    }
    private void extractBatch(List<Uri> files,ImportTask job){
        StringBuilder out=new StringBuilder();
        for(int i=0;i<files.size();i++){
            final int n=i+1;
            String failure;
            try{
                if(job.cancelled())return;
                String text=ChatOcr.read(getApplicationContext(),files.get(i),percent->
                    job.progress("识别截图 "+n+" / "+files.size()+" · "+percent+"%"));
                if(!text.isEmpty()){
                    if(out.length()>0)out.append('\n');
                    out.append(text);
                    continue;
                }
                failure="未找到对话，请使用清晰原图";
            }catch(CancellationException e){return;}
            catch(OutOfMemoryError e){failure="内存不足，请分批添加";}
            catch(IOException | SecurityException e){failure="无法读取原图，请重新选择 JPG 或 PNG";}
            catch(Exception | LinkageError e){failure="识别失败，请重试或更换图片";}
            job.finish("error","第 "+n+" 张："+failure);
            return;
        }
        job.finish("text",out.toString());
    }

    private void importAudio(Uri uri){
        ImportTask job=beginImport();
        job.progress("正在加载离线模型…");
        audio.execute(()->{
            try{
                if(job.cancelled())return;
                if(model==null){
                    try{model=new org.vosk.Model(modelPath());}
                    catch(IOException | RuntimeException e){
                        job.finish("error","加载离线模型失败，请检查手机剩余空间");return;
                    }
                }
                AudioFile file=new AudioFile(job::cancelled,job::progress);
                String result=file.transcribe(getApplicationContext(),uri,model);
                job.finish("audioText",result);
            }catch(CancellationException ignored){}
            catch(IOException e){job.finish("error",e.getMessage()==null?"无法读取录音，请重新选择":e.getMessage());}
            catch(OutOfMemoryError e){job.finish("error","可用内存不足，请关闭其他应用后重试");}
            catch(RuntimeException | LinkageError e){job.finish("error","音频无法解码，请导出为 MP3、M4A 或 WAV 后重试");}
        });
    }

    @Override protected void onActivityResult(int req,int code,Intent intent){
        super.onActivityResult(req,code,intent);
        if(req==PICK_AUDIO){
            if(code!=RESULT_OK||intent==null){event("cancelled","");return;}
            Uri uri=intent.getData();
            if(uri==null||!"content".equals(uri.getScheme())){error("请选择手机上的音频文件");return;}
            importAudio(uri);
            return;
        }
        if(req!=1)return;
        if(code!=RESULT_OK||intent==null){event("photos",new JSONArray());return;}
        List<Uri> files=new ArrayList<>();
        ClipData clip=intent.getClipData();
        if(clip!=null)for(int i=0;i<clip.getItemCount();i++)files.add(clip.getItemAt(i).getUri());
        else if(intent.getData()!=null)files.add(intent.getData());
        if(files.size()>remaining){error("还能添加 "+remaining+" 张，请重新选择");return;}
        for(Uri u:files)if(u==null||!"content".equals(u.getScheme())){error("请选择相册中的图片");return;}
        worker.execute(()->{
            try{
                JSONArray a=new JSONArray();
                Map<Integer,Uri> add=new HashMap<>();
                for(Uri uri:files){
                    int id=++serial;
                    add.put(id,uri);
                    ChatImage.Preview preview=ChatImage.thumbnail(this,uri);
                    a.put(new JSONObject().put("id",id).put("src",preview.src).put("tall",preview.tall));
                }
                runOnUiThread(()->{selected.putAll(add);event("photos",a);});
            }catch(IOException e){error(e.getMessage()==null?"无法打开截图，请重新选择":e.getMessage());}
            catch(OutOfMemoryError e){error("内存不足，请分批添加截图");}
            catch(Exception e){error("无法读取图片，请重试");}
        });
    }

    private void speech(){
        if(mic!=null){mic.stop=true;return;}
        if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=0){
            requestPermissions(new String[]{android.Manifest.permission.RECORD_AUDIO},2);return;
        }
        Recording r=new Recording();
        mic=r;
        event("preparing","");
        audio.execute(()->record(r));
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] grants){
        super.onRequestPermissionsResult(request,permissions,grants);
        if(request==2){
            if(grants.length>0&&grants[0]==0)speech();
            else event("voiceError","请在设置 → 应用 → 心语鉴 → 权限中允许麦克风");
        }
    }
    private String modelPath() throws IOException{
        File root=new File(getNoBackupFilesDir(),"vosk-model-small-cn-0.22");
        File marker=new File(root,".complete");
        if(!marker.exists()){
            try(java.util.zip.ZipInputStream zip=new java.util.zip.ZipInputStream(getAssets().open("cn.zip"))){
                java.util.zip.ZipEntry entry;
                byte[] buf=new byte[65536];
                while((entry=zip.getNextEntry())!=null){
                    if(entry.isDirectory())continue;
                    File file=new File(getNoBackupFilesDir(),entry.getName());
                    if(!file.getCanonicalPath().startsWith(root.getCanonicalPath()+File.separator))throw new IOException();
                    file.getParentFile().mkdirs();
                    try(FileOutputStream out=new FileOutputStream(file)){
                        int n;
                        while((n=zip.read(buf))!=-1)out.write(buf,0,n);
                    }
                }
            }
            marker.createNewFile();
        }
        return root.getAbsolutePath();
    }
    private String words(String json)throws JSONException{
        return new JSONObject(json).optString("text","").replace(" ","");
    }
    private void record(Recording r){
        AudioRecord source=null;
        StringBuilder result=new StringBuilder();
        String error="离线模型加载失败，请检查手机剩余空间";
        try{
            if(model==null)model=new org.vosk.Model(modelPath());
            if(mic!=r||r.stop){finish(r,"voiceEnd","");return;}
            try(org.vosk.Recognizer decoder=new org.vosk.Recognizer(model,16000f)){
                error="录音失败，请检查麦克风权限或关闭占用麦克风的应用";
                int channel=AudioFormat.CHANNEL_IN_MONO, pcm=AudioFormat.ENCODING_PCM_16BIT;
                source=new AudioRecord(MediaRecorder.AudioSource.MIC,16000,channel,pcm,
                    Math.max(32000,AudioRecord.getMinBufferSize(16000,channel,pcm)));
                source.startRecording();
                if(source.getRecordingState()!=AudioRecord.RECORDSTATE_RECORDING)throw new IOException();
                runOnUiThread(()->{if(mic==r&&!r.stop){r.ready=true;event("listening","");}});
                short[] data=new short[1600];
                long end=SystemClock.elapsedRealtime()+60000;
                while(mic==r&&!r.stop&&SystemClock.elapsedRealtime()<end){
                    int n=source.read(data,0,data.length);
                    if(n<=0)throw new IOException();
                    if(decoder.acceptWaveForm(data,n))result.append(words(decoder.getResult()));
                }
                source.stop();
                if(mic!=r)return;
                result.append(words(decoder.getFinalResult()));
            }
            if(!r.ready)finish(r,"voiceEnd","");
            else if(result.length()==0)finish(r,"voiceError","没有听清，请靠近麦克风说普通话");
            else finish(r,"voice",result.toString());
        }catch(Exception|LinkageError ex){finish(r,"voiceError",error);}
        finally{if(source!=null)source.release();}
    }
    private void finish(Recording r,String type,String data){
        runOnUiThread(()->{if(mic==r){mic=null;event(type,data);}});
    }
    @Override public void onBackPressed(){web.evaluateJavascript("back()",null);}
    @Override protected void onStop(){if(mic!=null){mic=null;event("voiceEnd","");}super.onStop();}
    @Override protected void onDestroy(){
        mic=null;
        currentImport=null;
        audio.execute(()->{if(model!=null)model.close();});
        audio.shutdown();
        worker.shutdownNow();web.destroy();super.onDestroy();
    }
}
