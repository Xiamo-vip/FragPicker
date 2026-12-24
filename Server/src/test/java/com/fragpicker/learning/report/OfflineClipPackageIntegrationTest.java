package com.fragpicker.learning.report;

import com.fasterxml.jackson.databind.*;
import com.fragpicker.offline.*;
import com.fragpicker.offline.OfflinePackageProtocol.*;
import com.fragpicker.export.ExportContent;
import com.fragpicker.integration.oss.*;
import com.fragpicker.integration.visual.*;
import java.time.*;import java.util.*;import java.nio.file.*;import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.http.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@Import(OfflineClipPackageIntegrationTest.MediaFixture.class)
class OfflineClipPackageIntegrationTest extends PeriodicReportFixture {
 static byte[] SOURCE;static com.sun.net.httpserver.HttpServer server;static final AtomicInteger reads=new AtomicInteger();
 @TestConfiguration(proxyBeanMethods=false) static class MediaFixture {
  @Bean(destroyMethod="shutdown") com.aliyun.oss.OSS clipOss()throws Exception{
   String path=System.getenv("CLIP_TEST_SOURCE");SOURCE=path==null?new byte[40]:Files.readAllBytes(Path.of(path));if(path==null){SOURCE[4]='f';SOURCE[5]='t';SOURCE[6]='y';SOURCE[7]='p';}
   server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);server.createContext("/",x->{reads.incrementAndGet();x.getResponseHeaders().set("Content-Type","video/mp4");x.sendResponseHeaders(200,SOURCE.length);try(var out=x.getResponseBody()){out.write(SOURCE);}});server.start();
   var config=new com.aliyun.oss.ClientBuilderConfiguration();config.setSLDEnabled(true);config.setMaxErrorRetry(0);config.setConnectionTimeout(2000);config.setSocketTimeout(2000);config.setCrcCheckEnabled(false);
   return com.aliyun.oss.OSSClientBuilder.create().endpoint("http://127.0.0.1:"+server.getAddress().getPort()).credentialsProvider(new com.aliyun.oss.common.auth.DefaultCredentialProvider("fixture-ak","fixture-secret")).clientConfiguration(config).build();
  }
  @Bean OssMediaStorage clipStorage(com.aliyun.oss.OSS client){return new OssMediaStorage(client,new OssProperties(true,"fixture-bucket","oss-cn-shenzhen.aliyuncs.com",1048576,1048576,Duration.ofMinutes(5)),Clock.systemUTC());}
  @Bean ClipClient clipClient(){
   if("1".equals(System.getenv("CLIP_REAL")))return new ClipClient(new VisualProperties(true,java.net.URI.create(System.getenv("CLIP_TEST_URL")),System.getenv("CLIP_TEST_TOKEN"),1,false,Duration.ofMinutes(1)));
   var c=mock(ClipClient.class);when(c.clip(any(),anyLong(),anyLong(),any())).thenAnswer(a->{byte[] body=new byte[40];body[4]='f';body[5]='t';body[6]='y';body[7]='p';long start=a.getArgument(1),end=a.getArgument(2);return new ClipClient.Clip(start,end,end-start,ExportContent.digest(body),body);});return c;
  }
 }
 @Autowired OfflinePackageContent content;@Autowired OfflinePackageJobs packages;@Autowired OfflinePackageWorker worker;@Autowired OfflinePackageMapper mapper;@Autowired OfflinePackageCodec packageCodec;
 @Autowired com.fragpicker.learning.topic.TopicService topics;
 @AfterAll static void closeMedia(){if(server!=null)server.stop(0);}
 record T(F source,long topic,Selection selection){}
 T setup(){return setup(fixture());}
 T setup(F f){jdbc.update("UPDATE knowledge_segments SET start_ms=400,end_ms=1400 WHERE id=?",f.segment());String sha=ExportContent.digest(SOURCE);jdbc.update("INSERT INTO fragment_stored_media(fragment_id,user_id,kind,bucket,object_key,size_bytes,sha256,content_type,stored_at) VALUES(?,?,'VIDEO','fixture-bucket',?,?,?,'video/mp4',UTC_TIMESTAMP(3))",f.video(),f.owner(),"users/"+f.owner()+"/fragments/"+f.video()+"/video/"+sha,SOURCE.length,sha);var t=topics.create(f.owner(),new com.fragpicker.learning.topic.TopicService.Create(key(),"片段离线","显式选择"));topics.add(f.owner(),t.id(),f.video(),new com.fragpicker.learning.topic.TopicService.Membership(1L));return new T(f,t.id(),new Selection(t.id(),false,List.of(f.segment())));}
 Request request(T t){return new Request(OfflinePackageProtocol.CLIP_VERSION,key(),t.selection(),content.preview(t.source().owner(),t.selection()).inputFingerprint(),true);}
 long build(T t){long id=packages.submit(t.source().owner(),request(t)).job().id();assertThat(worker.runOnce()).isTrue();assertThat(packages.get(t.source().owner(),id).state()).isEqualTo("READY");return id;}
 @Test void previewExplicitOwnedRangeIsReadOnlyAndHasNoPrivateLocation()throws Exception{var t=setup();int before=reads.get();var p=content.preview(t.source().owner(),t.selection());assertThat(p.version()).isEqualTo(OfflinePackageProtocol.CLIP_VERSION);assertThat(reads.get()).isEqualTo(before);assertThat(json.writeValueAsString(p)).doesNotContain("fixture-bucket","objectKey","sourceSha256");assertThat(count("offline_packages",t.source().owner())).isZero();}
 @Test void rejectsOtherOwnerAndNonMemberSegmentsBeforeMediaRead(){var a=setup();var b=setup();int before=reads.get();assertThatThrownBy(()->content.preview(a.source().owner(),new Selection(a.topic(),false,List.of(b.source().segment())))).isInstanceOf(RuntimeException.class);var other=fixture(a.source().owner());assertThatThrownBy(()->content.preview(a.source().owner(),new Selection(a.topic(),false,List.of(other.segment())))).isInstanceOf(RuntimeException.class);assertThat(reads.get()).isEqualTo(before);}
 @Test void packageResourcesAreVersionedAndReuseOrRangeDownloadByHash()throws Exception{var t=setup();var r=request(t);long id=packages.submit(t.source().owner(),r).job().id();assertThat(packages.submit(t.source().owner(),r).reused()).isTrue();worker.runOnce();assertThat(packages.get(t.source().owner(),id).state()).isEqualTo("READY");var root=json.readTree(packages.manifest(t.source().owner(),id).bytes());assertThat(root.path("includesVideoClips").booleanValue()).isTrue();var assets=packageCodec.descriptors(packages.manifest(t.source().owner(),id).bytes());var clip=assets.stream().filter(a->a.kind().equals("VIDEO_CLIP")).findFirst().orElseThrow();var file=packages.resource(t.source().owner(),id,clip.sha256());assertThat(file.filename()).endsWith(".mp4");assertThat(file.contentType()).isEqualTo("video/mp4");assertThat(OfflinePackageRanges.response(file,"bytes=4-7",null,null,null,false).getBody()).containsExactly((byte)'f',(byte)'t',(byte)'y',(byte)'p');var delta=packages.delta(t.source().owner(),id,new Known(OfflinePackageProtocol.CLIP_VERSION,List.of(clip.sha256())));assertThat(delta.reuse()).hasSize(1);assertThat(delta.download()).hasSize(1);assertThatThrownBy(()->packages.delta(t.source().owner(),id,new Known(OfflinePackageProtocol.VERSION,List.of()))).isInstanceOf(RuntimeException.class);assertThatThrownBy(()->packages.resource(owner(),id,clip.sha256())).isInstanceOf(RuntimeException.class);}
 @Test void storedSourceVersionChangeFencesConfirmationAndPublishedDownloads(){var t=setup();var r=request(t);long id=packages.submit(t.source().owner(),r).job().id();worker.runOnce();String sha="e".repeat(64);jdbc.update("UPDATE fragment_stored_media SET sha256=?,object_key=? WHERE fragment_id=? AND kind='VIDEO'",sha,"users/"+t.source().owner()+"/fragments/"+t.source().video()+"/video/"+sha,t.source().video());assertThatThrownBy(()->packages.submit(t.source().owner(),new Request(r.version(),key(),r.selection(),r.expectedFingerprint(),true))).isInstanceOf(RuntimeException.class);assertThatThrownBy(()->packages.manifest(t.source().owner(),id)).isInstanceOf(RuntimeException.class);assertThat(mapper.get(t.source().owner(),id).state()).isEqualTo("INVALIDATED");assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM offline_package_assets WHERE package_id=?",Long.class,id)).isZero();}
 @Test void sourceStorageBindingChangesFingerprintEvenWhenBytesHashDoesNotChange(){var t=setup();var before=content.preview(t.source().owner(),t.selection()).inputFingerprint();jdbc.update("UPDATE fragment_stored_media SET bucket='different-private-bucket' WHERE fragment_id=? AND kind='VIDEO'",t.source().video());assertThat(content.preview(t.source().owner(),t.selection()).inputFingerprint()).isNotEqualTo(before);}
 @Test void deletedSourceAndCancelledLatePublisherLeaveNoResources(){var t=setup();long id=packages.submit(t.source().owner(),request(t)).job().id();var lease=packages.claim().orElseThrow();var snapshot=content.snapshot(lease.owner(),lease.selection());var bundle=packageCodec.build(lease.owner(),id,lease.selection(),snapshot,time.instant(),()->packages.renew(lease));packages.action(lease.owner(),id,"cancel",new Revision(lease.revision(),true));assertThat(packages.complete(lease,bundle)).isFalse();assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM offline_package_assets WHERE package_id=?",Long.class,id)).isZero();}
 @Test void sourceDeleteBeforeDownloadInvalidatesAndCleansReadyBytes(){var t=setup();long id=build(t);jdbc.update("DELETE FROM fragment_stored_media WHERE fragment_id=? AND kind='VIDEO'",t.source().video());assertThatThrownBy(()->packages.manifest(t.source().owner(),id)).isInstanceOf(RuntimeException.class);assertThat(mapper.get(t.source().owner(),id).state()).isEqualTo("INVALIDATED");assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM offline_package_assets WHERE package_id=?",Long.class,id)).isZero();}
 @Test void httpV2PreviewConfirmationAndVideoRangeUseRealAccountIsolation()throws Exception{
  var u=login();var t=setup(fixture(u.id()));var h=new HttpHeaders();h.setBearerAuth(u.token());h.setContentType(MediaType.APPLICATION_JSON);String base="/api/v1/offline-packages";
  var preview=http.exchange(base+"/preview",HttpMethod.POST,new HttpEntity<>(t.selection(),h),JsonNode.class);assertThat(preview.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(preview.getBody().path("version").asText()).isEqualTo(OfflinePackageProtocol.CLIP_VERSION);
  var request=new Request(OfflinePackageProtocol.CLIP_VERSION,key(),t.selection(),preview.getBody().path("inputFingerprint").asText(),true);
  var posted=http.exchange(base,HttpMethod.POST,new HttpEntity<>(request,h),JsonNode.class);assertThat(posted.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);long id=posted.getBody().path("job").path("id").longValue();worker.runOnce();
  var clip=packageCodec.descriptors(packages.manifest(u.id(),id).bytes()).stream().filter(a->a.kind().equals("VIDEO_CLIP")).findFirst().orElseThrow();String url=base+"/"+id+"/resources/"+clip.sha256();
  h.set("Range","bytes=4-7");h.set("If-Match","\""+clip.sha256()+"\"");var response=http.exchange(url,HttpMethod.GET,new HttpEntity<>(h),byte[].class);assertThat(response.getStatusCode()).isEqualTo(HttpStatus.PARTIAL_CONTENT);assertThat(response.getHeaders().getContentType()).isEqualTo(MediaType.parseMediaType("video/mp4"));assertThat(response.getBody()).containsExactly((byte)'f',(byte)'t',(byte)'y',(byte)'p');
  var other=login();var foreign=new HttpHeaders();foreign.setBearerAuth(other.token());assertThat(http.exchange(url,HttpMethod.GET,new HttpEntity<>(foreign),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
  assertThat(http.getForEntity(url,JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
 }
 @Test @EnabledIfEnvironmentVariable(named="CLIP_REAL",matches="1") void realCpuResourceReopensAfterDatabasePublication()throws Exception{var t=setup();long id=build(t);var assets=packageCodec.descriptors(packages.manifest(t.source().owner(),id).bytes());var clip=assets.stream().filter(a->a.kind().equals("VIDEO_CLIP")).findFirst().orElseThrow();Files.write(Path.of(System.getenv("CLIP_TEST_RESULT")),packages.resource(t.source().owner(),id,clip.sha256()).bytes());assertThat(count("model_usage",t.source().owner())).isZero();assertThat(count("review_events",t.source().owner())).isZero();System.out.println("REAL_OFFLINE_CLIP_PUBLISHED version=V2 source=PRIVATE_SDK_LOCAL_HTTP database=MYSQL modelCalls=0");}
}
