package com.fragpicker.integration.visual;

import java.io.IOException;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.BooleanSupplier;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.entity.ContentType;
import org.apache.http.entity.FileEntity;
import org.apache.http.impl.client.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Internal existing-file adapter. The business caller must authorize and verify the owned source first. */
@Component
@ConditionalOnProperty(prefix="fragpicker.integrations.visual",name="enabled",havingValue="true")
public final class ClipClient implements AutoCloseable {
    public static final String VERSION="CPU_MP4_CLIP_V1";
    public static final int MAX_BYTES=16*1024*1024;
    public record Clip(long startMs,long endMs,long durationMs,String sha256,byte[] mp4){
        public Clip{
            range(startMs,endMs);
            if(mp4==null || mp4.length<32 || mp4.length>MAX_BYTES)throw failure("CLIP_BAD_RESPONSE",false);
            mp4=mp4.clone();
            if(durationMs<1 || Math.abs(durationMs-(endMs-startMs))>200 || sha256==null || !sha256.matches("[a-f0-9]{64}")
                || mp4==null || mp4.length<32 || mp4.length>MAX_BYTES || mp4[4]!='f' || mp4[5]!='t' || mp4[6]!='y' || mp4[7]!='p'
                || !digest(mp4).equals(sha256))throw failure("CLIP_BAD_RESPONSE",false);
        }
        @Override public byte[] mp4(){return mp4.clone();}
        @Override public String toString(){return "VideoClip[REDACTED]";}
    }
    public static final class Failure extends RuntimeException {
        private final boolean retryable;
        private Failure(String code,boolean retryable){super(code);this.retryable=retryable;}
        public boolean retryable(){return retryable;}
    }
    private final VisualProperties properties;
    private final CloseableHttpClient client;
    private final Duration timeout;
    public ClipClient(VisualProperties properties){
        properties.validate();this.properties=properties;this.timeout=properties.timeout().compareTo(Duration.ofMinutes(3))>0?Duration.ofMinutes(3):properties.timeout();
        client=HttpClients.custom().setDefaultRequestConfig(RequestConfig.custom().setConnectionRequestTimeout(5000).setConnectTimeout(5000)
                .setSocketTimeout((int)timeout.toMillis()).build()).setMaxConnTotal(1).setMaxConnPerRoute(1)
            .disableAutomaticRetries().disableRedirectHandling().disableCookieManagement().disableContentCompression().build();
    }
    public Clip clip(Path video,long startMs,long endMs,BooleanSupplier active){
        range(startMs,endMs);if(active==null)throw failure("CLIP_INPUT_INVALID",false);
        long deadline=System.nanoTime()+timeout.toNanos();checkpoint(active,deadline);
        try{if(video==null || !Files.isRegularFile(video,LinkOption.NOFOLLOW_LINKS) || Files.size(video)<8 || Files.size(video)>512L*1024*1024)throw failure("CLIP_INPUT_INVALID",false);}
        catch(IOException e){throw failure("CLIP_INPUT_INVALID",false);}
        var request=new HttpPost(properties.endpoint().resolve("/internal/v1/clips?startMs="+startMs+"&endMs="+endMs));
        request.setHeader("Authorization","Bearer "+properties.token());request.setEntity(new FileEntity(video.toFile(),ContentType.create("video/mp4")));
        var executor=Executors.newSingleThreadExecutor(Thread.ofPlatform().daemon().name("clip-http").factory());
        Future<Clip> task=executor.submit(()->read(request,startMs,endMs));
        try{
            while(true){checkpoint(active,deadline);try{var result=task.get(200,TimeUnit.MILLISECONDS);checkpoint(active,deadline);return result;}
                catch(TimeoutException waiting){/* Same live HTTP handle; never retry/restart the request. */}}
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw failure("CLIP_CANCELLED",false);}
        catch(ExecutionException e){if(e.getCause() instanceof Failure f)throw f;throw failure("CLIP_IO",true);}
        finally{
            request.abort();task.cancel(true);executor.shutdownNow();
            // The caller may now close/delete its source. Wait for the actual HTTP reader,
            // not Future.isDone(), which becomes true immediately on cancellation.
            boolean interrupted=Thread.interrupted();
            while(!executor.isTerminated())try{executor.awaitTermination(1,TimeUnit.SECONDS);}catch(InterruptedException e){interrupted=true;}
            if(interrupted)Thread.currentThread().interrupt();
        }
    }
    private Clip read(HttpPost request,long start,long end){
        try(var response=client.execute(request)){
            int status=response.getStatusLine().getStatusCode();if(status!=200)throw failure("CLIP_HTTP_"+status,status==408 || status==429 || status>=500);
            if(!VERSION.equals(header(response,"X-Clip-Version")) || !"video/mp4".equals(header(response,"Content-Type").split(";",2)[0].trim().toLowerCase(Locale.ROOT))
                || number(header(response,"X-Clip-Start-Ms"))!=start || number(header(response,"X-Clip-End-Ms"))!=end)throw failure("CLIP_BAD_RESPONSE",false);
            long duration=number(header(response,"X-Clip-Duration-Ms"));String sha=header(response,"X-Content-SHA256");
            var entity=response.getEntity();if(entity==null || entity.getContentLength()>MAX_BYTES)throw failure("CLIP_BAD_RESPONSE",false);
            byte[] body;try(var input=entity.getContent()){body=input.readNBytes(MAX_BYTES+1);}
            return new Clip(start,end,duration,sha,body);
        }catch(IOException e){throw failure("CLIP_IO",true);}
    }
    private static String header(org.apache.http.HttpResponse response,String name){var headers=response.getHeaders(name);if(headers.length!=1)throw failure("CLIP_BAD_RESPONSE",false);return headers[0].getValue();}
    private static long number(String text){try{if(text==null || !text.matches("[0-9]{1,8}"))throw new NumberFormatException();return Long.parseLong(text);}catch(NumberFormatException e){throw failure("CLIP_BAD_RESPONSE",false);}}
    private static void checkpoint(BooleanSupplier active,long deadline){
        boolean current;try{current=active.getAsBoolean();}catch(RuntimeException e){throw failure("CLIP_CANCELLED",false);}
        if(!current || Thread.currentThread().isInterrupted())throw failure("CLIP_CANCELLED",false);
        if(System.nanoTime()>=deadline)throw failure("CLIP_TIMEOUT",true);
    }
    private static void range(long start,long end){if(start<0 || end<=start || end>14_400_000 || end-start<250 || end-start>120_000)throw failure("CLIP_INPUT_INVALID",false);}
    private static String digest(byte[] bytes){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}catch(Exception e){throw new IllegalStateException("Missing SHA-256");}}
    private static Failure failure(String code,boolean retryable){return new Failure(code,retryable);}
    @Override public void close()throws IOException{client.close();}
}
