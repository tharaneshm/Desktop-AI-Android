package com.tharanesh.dualmind;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.speech.RecognizerIntent;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.graphics.*;
import android.graphics.pdf.PdfDocument;
import android.view.Window;
import android.view.WindowManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import android.widget.Toast;
import androidx.webkit.WebViewAssetLoader;
import androidx.webkit.WebViewClientCompat;
import java.io.*;
import java.net.URL;
import javax.net.ssl.HttpsURLConnection;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;
import java.security.KeyStore;
import java.util.ArrayList;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public class MainActivity extends Activity {
    private static final int REQUEST_SPEECH=201, REQUEST_EXPORT=202;
    private WebView web;
    private String pendingText="", pendingName="", pendingFormat="";
    private SharedPreferences secrets;
    private SecretKey secretKey;
    private final ExecutorService network=Executors.newFixedThreadPool(2);

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(Color.WHITE);
        getWindow().setNavigationBarColor(Color.WHITE);
        getWindow().getDecorView().setSystemUiVisibility(android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|android.view.View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        secrets=getSharedPreferences("secure_settings",MODE_PRIVATE);
        try { secretKey=getOrCreateKey(); } catch(Exception e) { Toast.makeText(this,"Secure storage unavailable",Toast.LENGTH_LONG).show(); }
        web=new WebView(this);
        web.setBackgroundColor(Color.WHITE);
        web.setWebChromeClient(new WebChromeClient());
        WebViewAssetLoader loader=new WebViewAssetLoader.Builder().addPathHandler("/assets/",new WebViewAssetLoader.AssetsPathHandler(this)).build();
        web.setWebViewClient(new WebViewClientCompat(){
            @Override public android.webkit.WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request){return loader.shouldInterceptRequest(request.getUrl());}
            @Override public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request){return !request.getUrl().getHost().equals("appassets.androidplatform.net");}
        });
        web.getSettings().setJavaScriptEnabled(true);
        web.getSettings().setDomStorageEnabled(true);
        web.getSettings().setAllowFileAccess(false);
        web.getSettings().setAllowContentAccess(false);
        web.addJavascriptInterface(new NativeBridge(),"AndroidApp");
        setContentView(web);
        web.loadUrl("https://appassets.androidplatform.net/assets/index.html");
    }
    private SecretKey getOrCreateKey() throws Exception {
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
        if(ks.containsAlias("dualmind_api_keys"))return (SecretKey)ks.getKey("dualmind_api_keys",null);
        KeyGenerator kg=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        kg.init(new KeyGenParameterSpec.Builder("dualmind_api_keys",KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT).setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setRandomizedEncryptionRequired(true).build());
        return kg.generateKey();
    }
    private String encrypt(String value) throws Exception {
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");c.init(Cipher.ENCRYPT_MODE,secretKey);
        byte[] cipher=c.doFinal(value.getBytes(StandardCharsets.UTF_8));
        return Base64.encodeToString(c.getIV(),Base64.NO_WRAP)+":"+Base64.encodeToString(cipher,Base64.NO_WRAP);
    }
    private String decrypt(String value) throws Exception {
        String[] p=value.split(":",2);Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE,secretKey,new GCMParameterSpec(128,Base64.decode(p[0],Base64.NO_WRAP)));
        return new String(c.doFinal(Base64.decode(p[1],Base64.NO_WRAP)),StandardCharsets.UTF_8);
    }
    public class NativeBridge {
        @JavascriptInterface public String getSecret(String name){try{String v=secrets.getString(name,null);return v==null?"":decrypt(v);}catch(Exception e){return "";}}
        @JavascriptInterface public void saveSecret(String name,String value){try{if(secretKey!=null)secrets.edit().putString(name,encrypt(value)).apply();}catch(Exception e){runOnUiThread(()->Toast.makeText(MainActivity.this,"Could not save encrypted key",Toast.LENGTH_LONG).show());}}
        @JavascriptInterface public void deleteSecret(String name){secrets.edit().remove(name).apply();}
        @JavascriptInterface public void chatCompletion(String requestId,String which,String base,String model,String messagesJson,int maxTokens){
            network.execute(()->{
                String answer="",error="";
                try{
                    String apiKey=getSecret("key"+which);
                    if(apiKey.isEmpty())throw new Exception("API key is missing for AI "+which+".");
                    if(!base.startsWith("https://"))throw new Exception("Only HTTPS API endpoints are supported.");
                    JSONObject payload=new JSONObject();payload.put("model",model);payload.put("messages",new JSONArray(messagesJson));payload.put("temperature",0.7);payload.put("max_completion_tokens",Math.max(1024,Math.min(maxTokens,4096)));payload.put("stream",false);
                    URL endpoint=new URL(base.replaceAll("/+$","")+"/chat/completions");
                    for(int attempt=0;attempt<3;attempt++){
                        HttpsURLConnection connection=null;
                        try{
                            connection=(HttpsURLConnection)endpoint.openConnection();
                            connection.setRequestMethod("POST");connection.setConnectTimeout(30000);connection.setReadTimeout(120000);connection.setDoOutput(true);
                            connection.setRequestProperty("Content-Type","application/json");connection.setRequestProperty("Authorization","Bearer "+apiKey);
                            try(OutputStream os=connection.getOutputStream()){os.write(payload.toString().getBytes(StandardCharsets.UTF_8));}
                            int code=connection.getResponseCode();
                            InputStream stream=code>=200&&code<300?connection.getInputStream():connection.getErrorStream();
                            StringBuilder raw=new StringBuilder();try(BufferedReader reader=new BufferedReader(new InputStreamReader(stream,StandardCharsets.UTF_8))){String line;while((line=reader.readLine())!=null)raw.append(line);}
                            if(code==429&&attempt<2){
                                long wait=2L*(attempt+1);String retry=connection.getHeaderField("Retry-After");
                                if(retry!=null){try{wait=Math.min(30L,Math.max(1L,Long.parseLong(retry.trim())));}catch(NumberFormatException ignored){}}
                                else{java.util.regex.Matcher matcher=java.util.regex.Pattern.compile("try again in\\s+([0-9.]+)\\s*s",java.util.regex.Pattern.CASE_INSENSITIVE).matcher(raw.toString());if(matcher.find()){try{wait=Math.min(30L,Math.max(1L,(long)Math.ceil(Double.parseDouble(matcher.group(1)))));}catch(NumberFormatException ignored){}}}
                                try{Thread.sleep(wait*1000L);}catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new Exception("Retry interrupted.");}
                                continue;
                            }
                            JSONObject result=new JSONObject(raw.toString());
                            if(code<200||code>=300){JSONObject e=result.optJSONObject("error");throw new Exception(e==null?"Provider returned HTTP "+code:e.optString("message","Provider returned HTTP "+code));}
                            JSONArray choices=result.optJSONArray("choices");if(choices==null||choices.length()==0)throw new Exception("The provider returned no choices.");
                            JSONObject choice=choices.getJSONObject(0);JSONObject message=choice.optJSONObject("message");if(message==null)throw new Exception("Provider response did not contain a message object.");
                            Object content=message.opt("content");if(content instanceof String)answer=((String)content).trim();else if(content instanceof JSONArray){JSONArray parts=(JSONArray)content;StringBuilder combined=new StringBuilder();for(int p=0;p<parts.length();p++){JSONObject part=parts.optJSONObject(p);if(part!=null)combined.append(part.optString("text",""));}answer=combined.toString().trim();}
                            if(answer.isEmpty()){String finish=choice.optString("finish_reason","unknown");if("length".equals(finish))throw new Exception("The model exhausted its output-token budget before producing visible text. Try a non-reasoning model or a higher response length.");if("tool_calls".equals(finish))throw new Exception("The model requested a tool call, but DualMind does not execute provider tools yet.");throw new Exception("Provider returned no visible message content (finish_reason: "+finish+"). Check the model ID and provider compatibility.");}
                            break;
                        }finally{if(connection!=null)connection.disconnect();}
                    }
                }catch(Exception ex){error=ex.getMessage()==null?"Request failed":ex.getMessage();}
                final String a=answer,e=error;
                runOnUiThread(()->{if(web!=null)web.evaluateJavascript("onNativeAIResult("+JSONObject.quote(requestId)+","+JSONObject.quote(a)+","+JSONObject.quote(e)+")",null);});
            });
        }
        @JavascriptInterface public void startSpeech(String language){runOnUiThread(()->{try{Intent i=new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);i.putExtra(RecognizerIntent.EXTRA_LANGUAGE,language.equals("Tamil")?"ta-IN":"en-IN");i.putExtra(RecognizerIntent.EXTRA_PROMPT,"Speak your message");startActivityForResult(i,REQUEST_SPEECH);}catch(Exception e){Toast.makeText(MainActivity.this,"Speech recognition service is unavailable",Toast.LENGTH_LONG).show();}});}
        @JavascriptInterface public void speak(String text,String language){runOnUiThread(()->{android.speech.tts.TextToSpeech tts=new android.speech.tts.TextToSpeech(MainActivity.this,status->{if(status==android.speech.tts.TextToSpeech.SUCCESS){ttsReady(text,language);}});});}
        @JavascriptInterface public void exportFile(String name,String format,String text){pendingName=name;pendingFormat=format;pendingText=text;runOnUiThread(()->{Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);i.addCategory(Intent.CATEGORY_OPENABLE);i.setType(format.equals("pdf")?"application/pdf":"text/plain");i.putExtra(Intent.EXTRA_TITLE,name+(format.equals("pdf")?".pdf":".txt"));startActivityForResult(i,REQUEST_EXPORT);});}
    }
    private android.speech.tts.TextToSpeech speaker;
    private void ttsReady(String text,String language){
        if(speaker!=null)speaker.shutdown();
        speaker=new android.speech.tts.TextToSpeech(this,status->{if(status==android.speech.tts.TextToSpeech.SUCCESS){speaker.setLanguage(java.util.Locale.forLanguageTag(language.equals("Tamil")?"ta-IN":"en-IN"));speaker.speak(text,android.speech.tts.TextToSpeech.QUEUE_FLUSH,null,"dualmind-response");}});
    }
    @Override protected void onActivityResult(int requestCode,int resultCode,Intent data){
        super.onActivityResult(requestCode,resultCode,data);
        if(resultCode!=RESULT_OK||data==null)return;
        if(requestCode==REQUEST_SPEECH){ArrayList<String> results=data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);if(results!=null&&!results.isEmpty())web.evaluateJavascript("onNativeSpeech("+org.json.JSONObject.quote(results.get(0))+")",null);}
        if(requestCode==REQUEST_EXPORT){Uri uri=data.getData();try(OutputStream out=getContentResolver().openOutputStream(uri)){if(pendingFormat.equals("pdf"))writePdf(out,pendingText);else out.write(pendingText.getBytes(StandardCharsets.UTF_8));Toast.makeText(this,"Export saved",Toast.LENGTH_SHORT).show();}catch(Exception e){Toast.makeText(this,"Export failed: "+e.getMessage(),Toast.LENGTH_LONG).show();}}
    }
    private void writePdf(OutputStream out,String text)throws Exception{
        PdfDocument pdf=new PdfDocument();Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);paint.setTypeface(Typeface.create("Roboto",Typeface.NORMAL));paint.setTextSize(11f);paint.setColor(Color.rgb(35,42,54));
        int pageNo=1,y=52;PdfDocument.Page page=null;Canvas canvas=null;int width=595,height=842,margin=48;
        String[] paragraphs=text.split("\\n",-1);
        for(String para:paragraphs){ArrayList<String> lines=new ArrayList<>();StringBuilder line=new StringBuilder();for(String word:para.split(" ")){String test=line.length()==0?word:line+" "+word;if(paint.measureText(test)>width-2*margin){lines.add(line.toString());line=new StringBuilder(word);}else{if(line.length()>0)line.append(" ");line.append(word);}}lines.add(line.toString());for(String l:lines){if(page==null||y>height-margin){if(page!=null)pdf.finishPage(page);PdfDocument.PageInfo info=new PdfDocument.PageInfo.Builder(width,height,pageNo++).create();page=pdf.startPage(info);canvas=page.getCanvas();y=margin;}canvas.drawText(l,margin,y,paint);y+=17;}y+=7;}
        if(page!=null)pdf.finishPage(page);pdf.writeTo(out);pdf.close();
    }
    @Override public void onBackPressed(){if(web!=null&&web.canGoBack())web.goBack();else super.onBackPressed();}
    @Override protected void onDestroy(){if(speaker!=null)speaker.shutdown();if(web!=null)web.destroy();super.onDestroy();}
}