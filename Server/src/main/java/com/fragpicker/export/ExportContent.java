package com.fragpicker.export;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.fragpicker.user.UserAccountMapper;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static com.fragpicker.export.ExportProtocol.*;

@Service @Profile("database")
public class ExportContent {
 public record Capture(ObjectNode document,List<ExportContentMapper.Frame> frames,String fingerprint,int videos,int segments,int cards,long assetBytes,int documentBytes){@Override public String toString(){return "ExportCapture[REDACTED]";}}
 public record Preview(String version,Selection selection,String inputFingerprint,int videos,int segments,int cards,int frames,long assetBytes,int documentBytes,boolean confirmationRequired,boolean modelInvoked,boolean workerEnabled,List<String> formats,List<String> limitations){}
 private final ExportContentMapper data;private final UserAccountMapper users;private final ObjectMapper json;private final ExportSettings settings;
 public ExportContent(ExportContentMapper data,UserAccountMapper users,ObjectMapper json,ExportSettings settings){this.data=data;this.users=users;this.json=json;this.settings=settings;}
 @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
 public Preview preview(long owner,Selection selection){var c=capture(owner,selection);return new Preview(VERSION,selection,c.fingerprint(),c.videos(),c.segments(),c.cards(),c.frames().size(),c.assetBytes(),c.documentBytes(),true,false,settings.enabled(),formats().stream().sorted().toList(),List.of("MARKDOWN_AND_OBSIDIAN_ARE_ZIP_BUNDLES","NO_ORIGINAL_VIDEO_OR_ACCOUNT_CHAT_EXPORT","IMAGES_REQUIRE_EXPLICIT_INCLUDE_IMAGES","NO_IMPORT_OR_MASTERY_CLAIM","FAILS_INSTEAD_OF_SILENT_TRUNCATION"));}
 @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,noRollbackFor=com.fragpicker.common.api.ApiException.class)
 public Capture capture(long owner,Selection selection){
  var user=owner>0?users.selectById(owner):null;if(user==null || !Boolean.TRUE.equals(user.getEnabled()))throw error(HttpStatus.UNAUTHORIZED,"SESSION_INVALID");if(selection==null)throw invalid();
  var videoIds=new TreeSet<Long>();switch(selection.scope()){
   case "LIBRARY"->videoIds.addAll(data.library(owner,settings.maxVideos()+1));
   case "TOPIC"->{long id=selection.ids().getFirst();if(data.topic(owner,id)==null)throw missing();videoIds.addAll(data.topicVideos(owner,id,settings.maxVideos()+1));}
   case "VIDEO"->{for(long id:selection.ids()){if(data.videoId(owner,id)==null)throw missing();videoIds.add(id);}}
   case "SEGMENTS"->{for(long id:selection.ids()){var video=data.segmentVideo(owner,id);if(video==null)throw missing();videoIds.add(video);}}
   default->throw invalid();
  }
  if(videoIds.size()>settings.maxVideos())throw large();
  if((selection.scope().equals("LIBRARY") || selection.scope().equals("TOPIC")) && data.topicBytes(owner,selection.scope().equals("TOPIC")?selection.ids().getFirst():null)>settings.maxSnapshotBytes())throw large();
  List<Map<String,Object>> rootTopics=switch(selection.scope()){case "LIBRARY"->data.ownedTopics(owner,settings.maxRows()+1);case "TOPIC"->List.of(data.topicDetail(owner,selection.ids().getFirst()));default->List.of();};if(rootTopics.size()>settings.maxRows())throw large();
  var doc=json.createObjectNode().put("version",VERSION).put("idScope","SERVER_INSTANCE_LOCAL_IDS").put("scope",selection.scope()).put("includesImages",selection.includeImages()).put("timeZone","UTC").put("timeUnits","milliseconds");doc.set("topics",json.valueToTree(rootTopics));doc.set("selectionIds",json.valueToTree(selection.ids()));var videos=doc.putArray("videos");var frames=new ArrayList<ExportContentMapper.Frame>();int segments=0,cards=0;int[] rowBudget={rootTopics.size()};long assetBytes=0;long measuredBytes=0;
  for(long id:videoIds){
   if(data.sourceBytes(owner,id)>settings.maxSnapshotBytes())throw large();var source=data.video(owner,id);if(source==null)throw missing();var v=(ObjectNode)json.valueToTree(source);v.put("sourceId","urn:fragpicker:video:"+id);
   boolean clipped=selection.scope().equals("SEGMENTS");if(clipped)for(String k:List.of("note","summary","enrichedSummary","introduction","keywords","bulletPoints","categories"))v.putNull(k);
   else for(String k:List.of("keywords","bulletPoints","categories"))if(v.hasNonNull(k))try{v.set(k,json.readTree(v.get(k).asText()));}catch(Exception e){throw error(HttpStatus.CONFLICT,"EXPORT_SOURCE_INVALID");}
   var saved=checked(data.segments(owner,id,settings.maxRows()+1),rowBudget);if(saved.size()>settings.maxRows())throw large();var chosen=saved.stream().filter(s->!clipped || selection.ids().contains(number(s,"id"))).toList();var segmentIds=new HashSet<Long>();for(var s:chosen)segmentIds.add(number(s,"id"));segments+=chosen.size();v.set("segments",json.valueToTree(chosen));
   var transcript=checked(data.transcript(owner,id,settings.maxRows()+1),rowBudget);var evidence=checked(data.evidence(owner,id,settings.maxRows()+1),rowBudget);var cardRows=checked(data.cards(owner,id,settings.maxRows()+1),rowBudget);var concepts=checked(data.concepts(owner,id,settings.maxRows()+1),rowBudget);var relations=checked(data.relations(owner,id,settings.maxRows()+1),rowBudget);var topicRows=checked(data.topics(owner,id,settings.maxRows()+1),rowBudget);var imageRows=checked(data.frames(owner,id,settings.maxRows()+1),rowBudget);
   var selectedCards=cardRows.stream().filter(c->segmentIds.contains(number(c,"segment_id"))).toList();cards+=selectedCards.size();var cardArray=json.createArrayNode();for(var c:selectedCards){var item=(ObjectNode)json.valueToTree(c);if(item.hasNonNull("typed_content"))try{item.set("typed_content",json.readTree(item.get("typed_content").asText()));}catch(Exception e){throw error(HttpStatus.CONFLICT,"EXPORT_SOURCE_INVALID");}cardArray.add(item);}v.set("cards",cardArray);
   v.set("transcript",json.valueToTree(transcript.stream().filter(s->!clipped || overlaps(s,chosen)).toList()));v.set("evidence",json.valueToTree(evidence.stream().filter(e->segmentIds.contains(number(e,"segment_id"))).toList()));
   var selectedConcepts=concepts.stream().filter(c->!clipped || overlaps(c,chosen)).toList();var nodes=new HashSet<Long>();for(var c:selectedConcepts)nodes.add(number(c,"id"));v.set("concepts",json.valueToTree(selectedConcepts));v.set("relations",json.valueToTree(relations.stream().filter(r->nodes.contains(number(r,"source_id")) && nodes.contains(number(r,"target_id")) && (!clipped || overlaps(r,chosen))).toList()));v.set("topics",json.valueToTree(topicRows));v.set("collectionIntent",json.valueToTree(data.intent(owner,id)));
   var imageArray=v.putArray("frames");for(var f:imageRows){if(clipped && chosen.stream().noneMatch(s->f.atMs()>=number(s,"start_ms") && f.atMs()<number(s,"end_ms")))continue;
    if(!hash(f.sha256()) || f.sizeBytes()<1 || f.sizeBytes()>3*1024*1024)throw error(HttpStatus.CONFLICT,"EXPORT_SOURCE_INVALID");
    frames.add(f);var frame=imageArray.addObject().put("atMs",f.atMs()).put("sha256",f.sha256()).put("sizeBytes",f.sizeBytes()).put("ocrStatus",f.ocrStatus()).put("ocrText",f.ocrText()).put("captionStatus",f.captionStatus()).put("captionModel",f.captionModel()).put("captionText",f.captionText()).put("imageAvailability",selection.includeImages()?"BUNDLED":"NOT_REQUESTED");if(selection.includeImages())frame.put("assetPath","assets/"+f.sha256()+".jpg");else frame.putNull("assetPath");
   }
   videos.add(v);measuredBytes+=bytes(v,json).length;if(measuredBytes>settings.maxSnapshotBytes())throw large();
  }
  if(selection.includeImages()){var unique=new HashMap<String,Long>();for(var frame:frames){var prior=unique.putIfAbsent(frame.sha256(),frame.sizeBytes());if(prior!=null && prior!=frame.sizeBytes())throw error(HttpStatus.CONFLICT,"EXPORT_SOURCE_INVALID");}for(long size:unique.values())assetBytes=Math.addExact(assetBytes,size);if(assetBytes>settings.maxArtifactBytes())throw large();}
  byte[] body=bytes(doc,json);if(body.length>settings.maxSnapshotBytes())throw large();var fingerprintSource=json.createObjectNode().put("owner",owner);fingerprintSource.set("selection",json.valueToTree(selection));fingerprintSource.set("document",doc);fingerprintSource.set("privateAssetProof",json.valueToTree(frames));String fingerprint=digest(bytes(fingerprintSource,json));return new Capture(doc,List.copyOf(frames),fingerprint,videoIds.size(),segments,cards,assetBytes,body.length);
 }
 private <T>List<T> checked(List<T> rows,int[] total){total[0]=Math.addExact(total[0],rows.size());if(total[0]>settings.maxRows())throw large();return rows;}
 private static boolean overlaps(Map<String,Object> row,List<Map<String,Object>> ranges){if(row.get("start_ms")==null || row.get("end_ms")==null)return false;long a=number(row,"start_ms"),b=number(row,"end_ms");return ranges.stream().anyMatch(s->a==b?a>=number(s,"start_ms") && a<number(s,"end_ms"):a<number(s,"end_ms") && b>number(s,"start_ms"));}
 private static long number(Map<String,Object> row,String k){return ((Number)row.get(k)).longValue();}
 public static String digest(byte[] bytes){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}catch(Exception e){throw new IllegalStateException(e);}}
 public static byte[] bytes(JsonNode node,ObjectMapper json){try{return json.writeValueAsBytes(canonical(node,json));}catch(Exception e){throw new IllegalStateException("Cannot encode export");}}
 private static JsonNode canonical(JsonNode n,ObjectMapper json){if(n.isObject()){var o=json.createObjectNode();var keys=new TreeSet<String>();n.fieldNames().forEachRemaining(keys::add);for(String k:keys)o.set(k,canonical(n.get(k),json));return o;}if(n.isArray()){var a=json.createArrayNode();n.forEach(x->a.add(canonical(x,json)));return a;}return n;}
 public static com.fragpicker.common.api.ApiException large(){return error(HttpStatus.PAYLOAD_TOO_LARGE,"EXPORT_TOO_LARGE");}
 public static com.fragpicker.common.api.ApiException missing(){return error(HttpStatus.NOT_FOUND,"EXPORT_SOURCE_UNAVAILABLE");}
}
