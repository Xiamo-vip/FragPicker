package com.fragpicker.offline;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.export.ExportContent;
import com.fragpicker.user.UserAccountMapper;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static com.fragpicker.offline.OfflinePackageProtocol.*;

@Service @Profile("database") @Transactional(isolation=Isolation.REPEATABLE_READ,noRollbackFor=ApiException.class)
public class OfflinePackageJobs {
    public record Meta(long id,long topicId,String version,String state,long revision,int attempts,int failures,String inputFingerprint,String manifestSha256,Integer manifestBytes,Long totalBytes,Integer resourceCount,Instant expiresAt,String errorCode,Instant createdAt,Instant updatedAt,String serverInstanceId){}
    public record Mutation(Meta job,boolean reused){}
    public record Page(List<Meta> items,Long nextBefore){}
    public record Lease(long owner,long id,long revision,String token,Selection selection,String fingerprint){@Override public String toString(){return "OfflineLease[id="+id+"]";}}
    public record File(String filename,String contentType,String sha256,byte[] bytes){@Override public String toString(){return "OfflineDownload[REDACTED]";}}
    public record Delta(String version,long packageId,String manifestSha256,List<OfflinePackageCodec.Descriptor> download,List<OfflinePackageCodec.Descriptor> reuse,List<String> remove,long downloadBytes){}
    public record Change(long sequence,long packageId,long topicId,long revision,String state,Instant changedAt){}
    public record Changes(String version,long highWatermark,long through,long nextAfter,List<Change> items){}
    private final OfflinePackageMapper data;private final UserAccountMapper users;private final OfflinePackageContent content;private final OfflinePackageCodec codec;private final ObjectMapper json;private final OfflinePackageSettings settings;private final Clock clock;private final com.fragpicker.sync.SyncIdentityService identity;
    public OfflinePackageJobs(OfflinePackageMapper data,UserAccountMapper users,OfflinePackageContent content,OfflinePackageCodec codec,ObjectMapper json,OfflinePackageSettings settings,Clock clock,com.fragpicker.sync.SyncIdentityService identity){this.data=data;this.users=users;this.content=content;this.codec=codec;this.json=json;this.settings=settings;this.clock=clock;this.identity=identity;}
    private LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MILLIS),ZoneOffset.UTC);}
    private void owner(long id,boolean lock){var u=id>0?(lock?users.lockById(id):users.selectById(id)):null;if(u==null || !Boolean.TRUE.equals(u.getEnabled()))throw error(HttpStatus.UNAUTHORIZED,"SESSION_INVALID");}
    private OfflinePackageMapper.Row required(long owner,long id,boolean lock){if(id<1)throw invalid();var r=lock?data.lock(owner,id):data.get(owner,id);if(r==null)throw error(HttpStatus.NOT_FOUND,"OFFLINE_PACKAGE_UNAVAILABLE");return r;}
    private Meta meta(OfflinePackageMapper.Row r){return new Meta(r.id(),r.topicId(),r.version(),r.state(),r.revision(),r.attempts(),r.failures(),r.inputFingerprint(),r.manifestSha256(),r.manifestBytes(),r.totalBytes(),r.resourceCount(),instant(r.expiresAt()),r.errorCode(),instant(r.createdAt()),instant(r.updatedAt()),identity.current());}
    private static Instant instant(LocalDateTime v){return v==null?null:v.toInstant(ZoneOffset.UTC);}
    public Mutation submit(long owner,Request request){
        if(request==null)throw invalid();owner(owner,true);String hash=ExportContent.digest(ExportContent.bytes(json.valueToTree(request),json));var prior=data.receipt(owner,request.requestKey());if(prior!=null){if(!hash.equals(prior.requestHash()))throw error(HttpStatus.CONFLICT,"OFFLINE_REQUEST_REUSED");return new Mutation(meta(prior),true);}
        if(!content.capture(owner,request.selection()).fingerprint().equals(request.expectedFingerprint()))throw error(HttpStatus.CONFLICT,"OFFLINE_SOURCE_CHANGED");
        if(data.retained(owner)>=settings.maxRetained())throw error(HttpStatus.TOO_MANY_REQUESTS,"OFFLINE_QUEUE_FULL");data.insert(owner,request.selection().topicId(),request.requestKey(),hash,encode(request.selection()),request.expectedFingerprint(),request.version(),now());return new Mutation(meta(data.receipt(owner,request.requestKey())),false);
    }
    public Meta get(long owner,long id){owner(owner,true);var r=required(owner,id,true);expire(r);return meta(data.get(owner,id));}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Page page(long owner,Long before,int limit){owner(owner,false);if(before!=null && before<1 || limit<1 || limit>50)throw invalid();var rows=data.page(owner,before,limit+1);var shown=rows.subList(0,Math.min(limit,rows.size()));return new Page(shown.stream().map(this::meta).toList(),rows.size()>limit?shown.getLast().id():null);}
    public Meta action(long owner,long id,String action,Revision input){
        if(input==null || !Set.of("cancel","pause","resume","retry").contains(action))throw invalid();owner(owner,true);var r=required(owner,id,true);String destination=switch(action){case "cancel"->"CANCELLED";case "pause"->"PAUSED";default->"PENDING";};
        if(r.state().equals(destination) && r.revision()==input.expectedRevision()+1)return meta(r);
        if(r.revision()!=input.expectedRevision())throw error(HttpStatus.CONFLICT,"OFFLINE_PACKAGE_CHANGED");
        boolean allowed=switch(action){case "cancel"->!Set.of("CANCELLED","INVALIDATED","EXPIRED").contains(r.state());case "pause"->Set.of("PENDING","RUNNING").contains(r.state());case "resume"->r.state().equals("PAUSED");default->r.state().equals("FAILED");};if(!allowed)throw error(HttpStatus.CONFLICT,"OFFLINE_STATE_CHANGED");
        if(action.equals("retry") && data.retained(owner)>=settings.maxRetained())throw error(HttpStatus.TOO_MANY_REQUESTS,"OFFLINE_QUEUE_FULL");
        if(action.equals("retry") && (r.failures()>=3 || r.attempts()>=1000))throw error(HttpStatus.CONFLICT,"OFFLINE_RETRY_LIMIT");
        if(action.equals("resume") || action.equals("retry")){if(!current(r))throw error(HttpStatus.GONE,"OFFLINE_SOURCE_CHANGED");}
        move(r,destination,null,0);return meta(data.get(owner,id));
    }
    public Optional<Lease> claim(){var ref=data.next(now());if(ref==null)return Optional.empty();owner(ref.userId(),true);var r=data.lock(ref.userId(),ref.id());if(r==null || !(r.state().equals("PENDING") && !r.dueAt().isAfter(now()) || r.state().equals("RUNNING") && !r.leaseExpiresAt().isAfter(now())))return Optional.empty();
        if(r.failures()+(r.state().equals("RUNNING")?1:0)>=3 || r.attempts()>=1000){move(r,"FAILED","OFFLINE_LEASE_EXHAUSTED",r.state().equals("RUNNING")?1:0);return Optional.empty();}
        Selection selection;if(!VERSION.equals(r.version()) && !CLIP_VERSION.equals(r.version())){move(r,"INVALIDATED","OFFLINE_SOURCE_CHANGED",0);return Optional.empty();}
        try{selection=json.readValue(r.selectionJson(),Selection.class);if(!r.version().equals(version(selection)))throw invalid();}catch(Exception e){move(r,"FAILED","OFFLINE_INPUT_INVALID",1);return Optional.empty();}
        data.clearAssets(r.userId(),r.id());String token=UUID.randomUUID().toString();data.claim(r.userId(),r.id(),token,now().plus(settings.leaseDuration()),now());return Optional.of(new Lease(r.userId(),r.id(),r.revision()+1,token,selection,r.inputFingerprint()));
    }
    public boolean renew(Lease l){owner(l.owner(),true);return data.renew(l.owner(),l.id(),l.revision(),l.token(),now().plus(settings.leaseDuration()),now())==1;}
    private boolean leased(Lease l){var r=data.lock(l.owner(),l.id());return r!=null && r.state().equals("RUNNING") && r.revision()==l.revision() && Objects.equals(r.leaseToken(),l.token()) && r.leaseExpiresAt().isAfter(now());}
    public boolean complete(Lease l,OfflinePackageCodec.Bundle bundle){
        owner(l.owner(),true);if(!leased(l))return false;var r=data.get(l.owner(),l.id());if(!current(r))return false;var descriptors=codec.validate(l.id(),l.selection(),l.fingerprint(),bundle);long total=descriptors.stream().mapToLong(OfflinePackageCodec.Descriptor::sizeBytes).sum();data.clearAssets(l.owner(),l.id());for(var asset:bundle.assets())data.insertAsset(l.owner(),l.id(),asset);
        if(data.complete(l.owner(),l.id(),l.revision(),l.token(),bundle.manifest(),ExportContent.digest(bundle.manifest()),bundle.manifest().length,total,descriptors.size(),now().plus(settings.retention()),now())!=1)throw new IllegalStateException("Offline lease expired during publish");return true;
    }
    public void failed(Lease l,String code){owner(l.owner(),true);if(!leased(l))return;String clean=Set.of("OFFLINE_TOO_LARGE","OFFLINE_MEDIA_UNAVAILABLE","OFFLINE_ARTIFACT_INVALID","OFFLINE_SOURCE_CHANGED","OFFLINE_TIMEOUT").contains(code==null?"":code)?code:"OFFLINE_BUILD_FAILED";move(data.get(l.owner(),l.id()),"FAILED",clean,1);}
    private boolean current(OfflinePackageMapper.Row r){
        Selection selection;
        if(!VERSION.equals(r.version()) && !CLIP_VERSION.equals(r.version())){move(r,"INVALIDATED","OFFLINE_SOURCE_CHANGED",0);return false;}
        try{selection=json.readValue(r.selectionJson(),Selection.class);if(!r.version().equals(version(selection)))throw invalid();}
        catch(com.fasterxml.jackson.core.JsonProcessingException | IllegalArgumentException e){move(r,"INVALIDATED","OFFLINE_SOURCE_CHANGED",0);return false;}
        try{if(content.capture(r.userId(),selection).fingerprint().equals(r.inputFingerprint()))return true;}
        catch(ApiException e){if(e.status()==HttpStatus.UNAUTHORIZED || e.status()==HttpStatus.FORBIDDEN)throw e;if(!Set.of("EXPORT_SOURCE_UNAVAILABLE","EXPORT_SOURCE_INVALID","OFFLINE_CLIP_SOURCE_UNAVAILABLE").contains(e.code()))throw e;}
        move(r,"INVALIDATED","OFFLINE_SOURCE_CHANGED",0);return false;
    }
    private void move(OfflinePackageMapper.Row r,String state,String code,int failure){data.clearAssets(r.userId(),r.id());data.move(r.userId(),r.id(),state,code,failure,now());}
    private void expire(OfflinePackageMapper.Row r){if(r.state().equals("READY") && !r.expiresAt().isAfter(now()))move(r,"EXPIRED","OFFLINE_EXPIRED",0);}
    private OfflinePackageMapper.Row ready(long owner,long id){owner(owner,true);var r=required(owner,id,true);expire(r);r=data.get(owner,id);if(Set.of("EXPIRED","INVALIDATED").contains(r.state()))throw error(HttpStatus.GONE,r.errorCode());if(!r.state().equals("READY"))throw error(HttpStatus.CONFLICT,"OFFLINE_NOT_READY");if(!current(r))throw error(HttpStatus.GONE,"OFFLINE_SOURCE_CHANGED");return r;}
    public File manifest(long owner,long id){var r=ready(owner,id);byte[] bytes=data.manifest(owner,id).manifest();if(bytes==null || bytes.length!=r.manifestBytes() || bytes.length>512*1024 || !ExportContent.digest(bytes).equals(r.manifestSha256())){move(r,"INVALIDATED","OFFLINE_ARTIFACT_INVALID",0);throw OfflinePackageCodec.invalidArtifact();}return new File("FragmentsPicker-offline-"+id+".json","application/json",r.manifestSha256(),bytes);}
    public File resource(long owner,long id,String sha){if(!hash(sha))throw invalid();var r=ready(owner,id);var a=data.findAsset(owner,id,sha);if(a==null)throw error(HttpStatus.NOT_FOUND,"OFFLINE_RESOURCE_UNAVAILABLE");if(a.body()==null || a.sizeBytes()!=a.body().length || a.sizeBytes()>settings.maxAssetBytes() || !ExportContent.digest(a.body()).equals(sha)){move(r,"INVALIDATED","OFFLINE_ARTIFACT_INVALID",0);throw OfflinePackageCodec.invalidArtifact();}return new File("asset-"+sha+(a.kind().equals("DOCUMENT")?".json":a.kind().equals("VIDEO_CLIP")?".mp4":".jpg"),a.contentType(),sha,a.body());}
    public Delta delta(long owner,long id,Known known){if(known==null)throw invalid();var file=manifest(owner,id);var descriptors=codec.descriptors(file.bytes());if(!known.version().equals(required(owner,id,false).version()))throw invalid();var cache=new HashSet<>(known.knownResources());var ids=new HashSet<String>();descriptors.forEach(d->ids.add(d.sha256()));var downloads=descriptors.stream().filter(d->!cache.contains(d.sha256())).toList();return new Delta(known.version(),id,file.sha256(),downloads,descriptors.stream().filter(d->cache.contains(d.sha256())).toList(),known.knownResources().stream().filter(s->!ids.contains(s)).toList(),downloads.stream().mapToLong(OfflinePackageCodec.Descriptor::sizeBytes).sum());}
    public int expire(){int n=0;for(var ref:data.expired(now())){owner(ref.userId(),true);var r=data.lock(ref.userId(),ref.id());if(r!=null && r.state().equals("READY") && !r.expiresAt().isAfter(now())){expire(r);n++;}}return n;}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Changes changes(long owner,long after,Long through,int limit){owner(owner,false);long head=Optional.ofNullable(data.head(owner)).orElse(0L);long end=through==null?head:through;if(after>head)throw error(HttpStatus.CONFLICT,"OFFLINE_CURSOR_AHEAD");if(after<0 || limit<1 || limit>100 || end<after || end>head)throw invalid();var rows=data.changes(owner,after,end,limit+1);boolean more=rows.size()>limit;var shown=rows.stream().limit(limit).toList();return new Changes(VERSION,head,end,more?shown.getLast().sequenceNo():end,shown.stream().map(c->new Change(c.sequenceNo(),c.entityId(),c.topicId(),c.revision(),c.state(),instant(c.changedAt()))).toList());}
    private String encode(Object value){try{return json.writeValueAsString(value);}catch(Exception e){throw new IllegalStateException("Cannot encode offline request");}}
}
