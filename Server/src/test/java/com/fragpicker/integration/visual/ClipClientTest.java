package com.fragpicker.integration.visual;

import static org.assertj.core.api.Assertions.*;
import com.sun.net.httpserver.*;
import java.net.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

class ClipClientTest {
    @TempDir Path temp;
    HttpServer server;
    ExecutorService pool;
    final AtomicInteger requests=new AtomicInteger();
    interface Reply{void respond(HttpExchange x)throws Exception;}
    ClipClient client(Reply reply,Duration timeout)throws Exception{
        server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/internal/v1/clips",x->{requests.incrementAndGet();try{reply.respond(x);}catch(Exception ignored){}finally{x.close();}});
        pool=Executors.newCachedThreadPool(Thread.ofPlatform().daemon().factory());server.setExecutor(pool);server.start();
        return new ClipClient(new VisualProperties(true,URI.create("http://127.0.0.1:"+server.getAddress().getPort()),"clip-fixture",1,false,timeout));
    }
    @AfterEach void stop(){if(server!=null)server.stop(0);if(pool!=null)pool.shutdownNow();}
    Path source()throws Exception{var p=temp.resolve("input.mp4");Files.write(p,body());return p;}
    byte[] body(){var b=new byte[64];b[3]=32;b[4]='f';b[5]='t';b[6]='y';b[7]='p';return b;}
    String sha(byte[] b)throws Exception{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));}
    void success(HttpExchange x,byte[] body)throws Exception{
        x.getResponseHeaders().set("Content-Type","video/mp4");x.getResponseHeaders().set("X-Clip-Version",ClipClient.VERSION);
        x.getResponseHeaders().set("X-Clip-Start-Ms","400");x.getResponseHeaders().set("X-Clip-End-Ms","1400");
        x.getResponseHeaders().set("X-Clip-Duration-Ms","1000");x.getResponseHeaders().set("X-Content-SHA256",sha(body));
        x.sendResponseHeaders(200,body.length);x.getResponseBody().write(body);
    }
    @Test void boundedConfirmedResponseAndDefensiveBytes()throws Exception{
        try(var c=client(x->{assertThat(x.getRequestURI().getRawQuery()).isEqualTo("startMs=400&endMs=1400");assertThat(x.getRequestHeaders().getFirst("Authorization")).isEqualTo("Bearer clip-fixture");x.getRequestBody().readAllBytes();success(x,body());},Duration.ofSeconds(3))){
            var out=c.clip(source(),400,1400,()->true);assertThat(out.durationMs()).isEqualTo(1000);assertThat(out.toString()).doesNotContain("fixture");var b=out.mp4();b[4]=0;assertThat(out.mp4()[4]).isEqualTo((byte)'f');assertThat(requests).hasValue(1);
        }
    }
    @Test void malformedBindingAndChecksumNeverBecomeValidClip()throws Exception{
        try(var c=client(x->{x.getResponseHeaders().set("Content-Type","video/mp4");x.getResponseHeaders().set("X-Clip-Version",ClipClient.VERSION);x.getResponseHeaders().set("X-Clip-Start-Ms","401");x.getResponseHeaders().set("X-Clip-End-Ms","1400");x.sendResponseHeaders(200,64);x.getResponseBody().write(body());},Duration.ofSeconds(2))){
            assertThatThrownBy(()->c.clip(source(),400,1400,()->true)).isInstanceOf(ClipClient.Failure.class).hasMessage("CLIP_BAD_RESPONSE");
        }
        assertThatThrownBy(()->new ClipClient.Clip(400,1400,1000,"a".repeat(64),body())).isInstanceOf(ClipClient.Failure.class);
    }
    @Test void badDurationMagicAndSizeAreRejected()throws Exception{
        for(long duration:new long[]{0,500,1201})assertThatThrownBy(()->new ClipClient.Clip(400,1400,duration,sha(body()),body())).isInstanceOf(ClipClient.Failure.class);
        var bad=body();bad[4]=0;assertThatThrownBy(()->new ClipClient.Clip(400,1400,1000,sha(bad),bad)).isInstanceOf(ClipClient.Failure.class);
        assertThatThrownBy(()->new ClipClient.Clip(0,120001,120001,sha(body()),body())).isInstanceOf(ClipClient.Failure.class);
    }
    @Test void cancellationBeforeRequestDoesNotContactWorker()throws Exception{
        try(var c=client(x->{throw new AssertionError("No request expected");},Duration.ofSeconds(2))){
            assertThatThrownBy(()->c.clip(source(),400,1400,()->false)).hasMessage("CLIP_CANCELLED");assertThat(requests).hasValue(0);
        }
    }
    @Test void callbackFailureCannotLeakItsMessage()throws Exception{
        try(var c=client(x->{},Duration.ofSeconds(2))){assertThatThrownBy(()->c.clip(source(),400,1400,()->{throw new IllegalStateException("private source text");})).hasMessage("CLIP_CANCELLED");assertThat(requests).hasValue(0);}
    }
    @Test void inFlightCancellationAbortsSameRequestWithoutRetry()throws Exception{
        var received=new CountDownLatch(1);var release=new CountDownLatch(1);var active=new AtomicBoolean(true);
        try(var c=client(x->{received.countDown();release.await(5,TimeUnit.SECONDS);},Duration.ofSeconds(3))){
            var executor=Executors.newSingleThreadExecutor();try{
                var source=source();try(var file=new java.io.RandomAccessFile(source.toFile(),"rw")){file.setLength(32L*1024*1024);}
                var future=executor.submit(()->c.clip(source,400,1400,active::get));assertThat(received.await(2,TimeUnit.SECONDS)).isTrue();active.set(false);
                assertThatThrownBy(()->future.get(2,TimeUnit.SECONDS)).isInstanceOf(ExecutionException.class).hasCauseInstanceOf(ClipClient.Failure.class);assertThat(requests).hasValue(1);
                Files.delete(source);assertThat(source).doesNotExist(); // Actual Windows source handle must be closed.
            }finally{release.countDown();executor.shutdownNow();}
        }
    }
    @Test void httpBusyIsRetryableButNoAutomaticRetryOccurs()throws Exception{
        try(var c=client(x->x.sendResponseHeaders(429,-1),Duration.ofSeconds(2))){
            var ex=catchThrowableOfType(()->c.clip(source(),400,1400,()->true),ClipClient.Failure.class);assertThat(ex.getMessage()).isEqualTo("CLIP_HTTP_429");assertThat(ex.retryable()).isTrue();assertThat(requests).hasValue(1);
        }
    }
    @Test void rangeInvalidOrMissingFileDoesNotSend()throws Exception{
        try(var c=client(x->{},Duration.ofSeconds(2))){
            for(long[] r:new long[][]{{-1,1000},{0,249},{0,120001}})assertThatThrownBy(()->c.clip(source(),r[0],r[1],()->true)).hasMessage("CLIP_INPUT_INVALID");
            assertThatThrownBy(()->c.clip(temp.resolve("absent"),400,1400,()->true)).hasMessage("CLIP_INPUT_INVALID");assertThat(requests).hasValue(0);
        }
    }
    @Test void oversizedDeclaredResponseIsRejectedBeforeBodyAllocation()throws Exception{
        try(var c=client(x->{
            x.getResponseHeaders().set("Content-Type","video/mp4");x.getResponseHeaders().set("X-Clip-Version",ClipClient.VERSION);
            x.getResponseHeaders().set("X-Clip-Start-Ms","400");x.getResponseHeaders().set("X-Clip-End-Ms","1400");
            x.getResponseHeaders().set("X-Clip-Duration-Ms","1000");x.getResponseHeaders().set("X-Content-SHA256",sha(body()));
            x.sendResponseHeaders(200,ClipClient.MAX_BYTES+1L);
        },Duration.ofSeconds(2))){assertThatThrownBy(()->c.clip(source(),400,1400,()->true)).hasMessage("CLIP_BAD_RESPONSE");}
    }
    @Test @EnabledIfEnvironmentVariable(named="CLIP_REAL",matches="1")
    void actualPythonWorkerProducesAPlayableTimedClip()throws Exception{
        var props=new VisualProperties(true,URI.create(System.getenv("CLIP_TEST_URL")),System.getenv("CLIP_TEST_TOKEN"),1,false,Duration.ofSeconds(30));
        try(var c=new ClipClient(props)){
            var clip=c.clip(Path.of(System.getenv("CLIP_TEST_SOURCE")),400,1400,()->true);assertThat(clip.durationMs()).isBetween(900L,1100L);
            Files.write(Path.of(System.getenv("CLIP_TEST_RESULT")),clip.mp4());assertThat(clip.mp4().length).isGreaterThan(1000);
        }
    }
}
