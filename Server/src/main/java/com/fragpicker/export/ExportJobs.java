package com.fragpicker.export;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.user.UserAccountMapper;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static com.fragpicker.export.ExportProtocol.*;

@Service @Profile("database") @Transactional(isolation=Isolation.REPEATABLE_READ)
public class ExportJobs {
 public record Meta(long id,String version,String format,String state,long revision,int attempts,Long sizeBytes,String sha256,Instant expiresAt,String errorCode,Instant createdAt,Instant updatedAt){}
 public record Mutation(Meta job,boolean reused){}
 public record Page(List<Meta> items,Long nextBefore){}
 public record Lease(long owner,long id,long revision,String token,Selection selection,String fingerprint,String format){@Override public String toString(){return "ExportLease[id="+id+"]";}}
 public record File(String filename,String contentType,byte[] bytes){@Override public String toString(){return "ExportFile[REDACTED]";}}
 private final ExportJobMapper data;private final UserAccountMapper users;private final ExportContent content;private final ObjectMapper json;private final Clock clock;private final ExportSettings settings;
 public ExportJobs(ExportJobMapper data,UserAccountMapper users,ExportContent content,ObjectMapper json,Clock clock,ExportSettings settings){this.data=data;this.users=users;this.content=content;this.json=json;this.clock=clock;this.settings=settings;}
 LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MILLIS),ZoneOffset.UTC);}
 void owner(long owner,boolean lock){var user=owner>0?(lock?users.lockById(owner):users.selectById(owner)):null;if(user==null || !Boolean.TRUE.equals(user.getEnabled()))throw error(HttpStatus.UNAUTHORIZED,"SESSION_INVALID");}
 public Mutation submit(long owner,Request input){if(input==null)throw invalid();owner(owner,true);String hash=ExportContent.digest(ExportContent.bytes(json.valueToTree(input),json));var prior=data.receipt(owner,input.requestKey());if(prior!=null){if(!prior.requestHash().equals(hash))throw error(HttpStatus.CONFLICT,"EXPORT_REQUEST_REUSED");return new Mutation(meta(prior),true);}
  var current=content.capture(owner,input.selection());if(!current.fingerprint().equals(input.expectedFingerprint()))throw error(HttpStatus.CONFLICT,"EXPORT_SOURCE_CHANGED");if(data.retained(owner)>=20)throw error(HttpStatus.TOO_MANY_REQUESTS,"EXPORT_QUEUE_FULL");
  data.insert(owner,input.requestKey(),hash,encode(input.selection()),input.expectedFingerprint(),input.format(),now());return new Mutation(meta(data.receipt(owner,input.requestKey())),false);
 }
 @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
 public Meta get(long owner,long id){owner(owner,false);return meta(required(owner,id,false));}
 @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
 public Page page(long owner,Long before,int limit){owner(owner,false);if(before!=null && before<1 || limit<1 || limit>50)throw invalid();var rows=data.page(owner,before,limit+1);var shown=rows.subList(0,Math.min(rows.size(),limit));return new Page(shown.stream().map(this::meta).toList(),rows.size()>limit?shown.getLast().id():null);}
 public Meta cancel(long owner,long id,Cancel cancel){if(cancel==null)throw invalid();owner(owner,true);var row=required(owner,id,true);if(row.state().equals("CANCELLED") && row.revision()==cancel.expectedRevision()+1)return meta(row);if(row.revision()!=cancel.expectedRevision())throw error(HttpStatus.CONFLICT,"EXPORT_CHANGED");data.stop(owner,id,"CANCELLED",null,now());return meta(data.get(owner,id));}
 public Optional<Lease> claim(){var ref=data.next(now());if(ref==null)return Optional.empty();owner(ref.userId(),true);var row=data.lock(ref.userId(),ref.id());if(row==null || !(row.state().equals("PENDING") && !row.dueAt().isAfter(now()) || row.state().equals("RUNNING") && !row.leaseExpiresAt().isAfter(now())))return Optional.empty();if(row.attempts()>=3){data.stop(row.userId(),row.id(),"FAILED","EXPORT_LEASE_EXHAUSTED",now());return Optional.empty();}
  Selection selection;try{if(!VERSION.equals(row.version()))throw invalid();selection=json.readValue(row.selectionJson(),Selection.class);}catch(Exception e){data.stop(row.userId(),row.id(),"FAILED","EXPORT_INPUT_INVALID",now());return Optional.empty();}
  String token=UUID.randomUUID().toString();data.claim(row.userId(),row.id(),token,now().plus(settings.leaseDuration()),now());return Optional.of(new Lease(row.userId(),row.id(),row.revision()+1,token,selection,row.inputFingerprint(),row.format()));
 }
 public boolean renew(Lease lease){owner(lease.owner(),true);return data.renew(lease.owner(),lease.id(),lease.token(),lease.revision(),now().plus(settings.leaseDuration()),now())==1;}
 public boolean complete(Lease lease,byte[] bytes){owner(lease.owner(),true);if(!leased(lease))return false;if(bytes==null || bytes.length==0 || bytes.length>settings.maxArtifactBytes())throw ExportContent.large();var current=content.capture(lease.owner(),lease.selection());if(!current.fingerprint().equals(lease.fingerprint())){data.stop(lease.owner(),lease.id(),"INVALIDATED","EXPORT_SOURCE_CHANGED",now());return false;}return data.complete(lease.owner(),lease.id(),lease.revision(),lease.token(),bytes,bytes.length,ExportContent.digest(bytes),now().plus(settings.retention()),now())==1;}
 public void failed(Lease lease,String code){owner(lease.owner(),true);if(leased(lease))data.stop(lease.owner(),lease.id(),"FAILED",Set.of("EXPORT_TOO_LARGE","EXPORT_SOURCE_CHANGED","EXPORT_MEDIA_UNAVAILABLE","EXPORT_SOURCE_INVALID","EXPORT_TIMEOUT").contains(code)?code:"EXPORT_BUILD_FAILED",now());}
 private boolean leased(Lease lease){var row=data.lock(lease.owner(),lease.id());return row!=null && row.state().equals("RUNNING") && row.revision()==lease.revision() && Objects.equals(row.leaseToken(),lease.token()) && row.leaseExpiresAt().isAfter(now());}
 public int expire(){return data.expire(now());}
 @Transactional(isolation=Isolation.REPEATABLE_READ,noRollbackFor=ApiException.class)
 public File download(long owner,long id){owner(owner,true);var row=required(owner,id,true);if(!row.state().equals("SUCCEEDED"))throw error(HttpStatus.CONFLICT,"EXPORT_NOT_READY");if(row.expiresAt()==null || !row.expiresAt().isAfter(now())){data.stop(owner,id,"EXPIRED","EXPORT_EXPIRED",now());throw error(HttpStatus.GONE,"EXPORT_EXPIRED");}
  try{var selection=json.readValue(row.selectionJson(),Selection.class);if(!VERSION.equals(row.version()) || !content.capture(owner,selection).fingerprint().equals(row.inputFingerprint()))throw error(HttpStatus.CONFLICT,"EXPORT_SOURCE_CHANGED");}catch(Exception failure){data.stop(owner,id,"INVALIDATED","EXPORT_SOURCE_CHANGED",now());throw error(HttpStatus.GONE,"EXPORT_SOURCE_CHANGED");}
  byte[] bytes=data.file(owner,id).artifact();if(bytes==null || row.sizeBytes()==null || bytes.length!=row.sizeBytes() || bytes.length>settings.maxArtifactBytes() || !ExportContent.digest(bytes).equals(row.sha256())){data.stop(owner,id,"INVALIDATED","EXPORT_ARTIFACT_INVALID",now());throw error(HttpStatus.GONE,"EXPORT_ARTIFACT_INVALID");}
  boolean plain=row.format().equals("JSON");return new File("FragmentsPicker-export-"+id+(plain?".json":".zip"),plain?"application/json":"application/zip",bytes);
 }
 private ExportJobMapper.Row required(long owner,long id,boolean lock){if(id<1)throw invalid();var row=lock?data.lock(owner,id):data.get(owner,id);if(row==null)throw error(HttpStatus.NOT_FOUND,"EXPORT_UNAVAILABLE");return row;}
 private Meta meta(ExportJobMapper.Row row){return new Meta(row.id(),row.version(),row.format(),row.state(),row.revision(),row.attempts(),row.sizeBytes(),row.sha256(),instant(row.expiresAt()),row.errorCode(),instant(row.createdAt()),instant(row.updatedAt()));}
 private static Instant instant(LocalDateTime value){return value==null?null:value.toInstant(ZoneOffset.UTC);}
 private String encode(Selection selection){try{return json.writeValueAsString(selection);}catch(Exception e){throw new IllegalStateException(e);}}
}
