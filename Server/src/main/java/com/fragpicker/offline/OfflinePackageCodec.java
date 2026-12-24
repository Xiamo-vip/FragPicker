package com.fragpicker.offline;

import com.fasterxml.jackson.databind.*;
import com.fragpicker.export.*;
import com.fragpicker.integration.oss.OssMediaStorage;
import java.time.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import static com.fragpicker.offline.OfflinePackageProtocol.*;

@Service @Profile("database")
public class OfflinePackageCodec {
    public record Descriptor(String sha256,String kind,String contentType,int sizeBytes){}
    public record Bundle(byte[] manifest,List<OfflinePackageMapper.Asset> assets){@Override public String toString(){return "OfflineBundle[REDACTED]";}}
    private final ObjectMapper json;private final OfflinePackageSettings settings;private final ObjectProvider<OssMediaStorage> storage;private final ObjectProvider<OfflineClipSources> clips;
    public OfflinePackageCodec(ObjectMapper json,OfflinePackageSettings settings,ObjectProvider<OssMediaStorage> storage){this(json,settings,storage,null);}
    @org.springframework.beans.factory.annotation.Autowired
    public OfflinePackageCodec(ObjectMapper json,OfflinePackageSettings settings,ObjectProvider<OssMediaStorage> storage,ObjectProvider<OfflineClipSources> clips){this.json=json;this.settings=settings;this.storage=storage;this.clips=clips;}
    public Bundle build(long owner,long id,OfflinePackageProtocol.Selection selection,OfflinePackageContent.Snapshot snapshot,Instant now,BooleanSupplier alive){
        var assets=new TreeMap<String,OfflinePackageMapper.Asset>();var doc=snapshot.document().deepCopy();long total=0;
        if(!selection.clipSegmentIds().isEmpty()){
            var service=clips==null?null:clips.getIfAvailable();if(service==null)throw error(HttpStatus.SERVICE_UNAVAILABLE,"OFFLINE_MEDIA_UNAVAILABLE");
            if(!snapshot.clips().stream().map(b->b.segment().id()).toList().equals(selection.clipSegmentIds()) || !json.valueToTree(OfflineClipSources.publicSources(snapshot.clips())).equals(doc.path("knowledge").path("offlineClipSources")))throw invalidArtifact();
            var references=doc.putArray("videoClips");for(var binding:snapshot.clips()){
                var clip=service.render(owner,selection,binding,alive);add(assets,"VIDEO_CLIP","video/mp4",clip.mp4());
                var source=binding.segment();references.addObject().put("segmentId",source.id()).put("fragmentId",source.fragmentId()).put("sourceStartMs",source.startMs()).put("sourceEndMs",source.endMs()).put("durationMs",clip.durationMs()).put("sourceSha256",binding.media().sha256()).put("codecVersion",com.fragpicker.integration.visual.ClipClient.VERSION).put("resourceSha256",clip.sha256()).put("assetPath","resources/"+clip.sha256());
                total=assets.values().stream().mapToLong(OfflinePackageMapper.Asset::sizeBytes).sum();if(total>settings.maxPackageBytes())throw OfflinePackageContent.large();
            }
        }else if(!snapshot.clips().isEmpty())throw invalidArtifact();
        byte[] document=ExportContent.bytes(doc,json);add(assets,"DOCUMENT","application/json",document);total+=document.length;
        if(selection.includeImages())for(var frame:snapshot.source().frames()){
            if(!alive.getAsBoolean())throw error(HttpStatus.CONFLICT,"OFFLINE_INTERRUPTED");if(!Objects.equals(frame.objectKey(),"users/"+owner+"/fragments/"+frame.fragmentId()+"/frame/"+frame.sha256()))throw invalidArtifact();if(assets.containsKey(frame.sha256()))continue;
            var oss=storage.getIfAvailable();if(oss==null)throw error(HttpStatus.SERVICE_UNAVAILABLE,"OFFLINE_MEDIA_UNAVAILABLE");byte[] bytes=oss.exportFrame(owner,frame.fragmentId(),frame.bucket(),frame.objectKey(),frame.sizeBytes(),frame.sha256());add(assets,"FRAME","image/jpeg",bytes);total+=bytes.length;if(total>settings.maxPackageBytes())throw OfflinePackageContent.large();
        }
        if(!alive.getAsBoolean())throw error(HttpStatus.CONFLICT,"OFFLINE_INTERRUPTED");var root=json.createObjectNode().put("version",version(selection)).put("packageId",id).put("topicId",selection.topicId()).put("inputFingerprint",snapshot.source().fingerprint()).put("generatedAt",now.toString()).put("documentSha256",ExportContent.digest(document)).put("totalBytes",total).put("reviewSyncVersion",com.fragpicker.sync.OfflineReviewProtocol.VERSION).put("includesImages",selection.includeImages()).put("includesVideoClips",!selection.clipSegmentIds().isEmpty());root.set("resources",json.valueToTree(assets.values().stream().map(OfflinePackageCodec::descriptor).toList()));byte[] manifest=ExportContent.bytes(root,json);var bundle=new Bundle(manifest,List.copyOf(assets.values()));validate(id,selection,snapshot.source().fingerprint(),bundle);return bundle;
    }
    private void add(Map<String,OfflinePackageMapper.Asset> values,String kind,String mime,byte[] bytes){if(bytes.length<1 || bytes.length>settings.maxAssetBytes() || values.size()>=settings.maxResources())throw OfflinePackageContent.large();String hash=ExportContent.digest(bytes);var a=new OfflinePackageMapper.Asset(hash,kind,mime,bytes.length,bytes);var old=values.putIfAbsent(hash,a);if(old!=null && (!old.kind().equals(kind) || !Arrays.equals(old.body(),bytes)))throw invalidArtifact();}
    public List<Descriptor> validate(long id,Selection selection,String fingerprint,Bundle bundle){
        try{
            if(bundle==null || bundle.manifest()==null || bundle.manifest().length<1 || bundle.manifest().length>512*1024 || bundle.assets()==null || bundle.assets().isEmpty() || bundle.assets().size()>settings.maxResources())throw invalidArtifact();
            var root=json.readTree(bundle.manifest());if(!fields(root,Set.of("version","packageId","topicId","inputFingerprint","generatedAt","documentSha256","totalBytes","reviewSyncVersion","includesImages","includesVideoClips","resources")) || !strings(root,"version","inputFingerprint","generatedAt","documentSha256","reviewSyncVersion") || !exact(root,"packageId") || !exact(root,"topicId") || !exact(root,"totalBytes") || !root.path("includesImages").isBoolean() || !root.path("includesVideoClips").isBoolean() || !com.fragpicker.sync.OfflineReviewProtocol.VERSION.equals(root.path("reviewSyncVersion").asText()) || !version(selection).equals(root.path("version").asText()) || root.path("packageId").longValue()!=id || root.path("topicId").longValue()!=selection.topicId() || !root.path("inputFingerprint").asText().equals(fingerprint) || root.path("includesImages").asBoolean()!=selection.includeImages() || root.path("includesVideoClips").asBoolean()!=!selection.clipSegmentIds().isEmpty())throw invalidArtifact();
            Instant.parse(root.path("generatedAt").asText());var resources=root.path("resources");if(!resources.isArray() || resources.size()!=bundle.assets().size())throw invalidArtifact();var found=new TreeMap<String,OfflinePackageMapper.Asset>();long size=0;int docs=0;JsonNode documentNode=null;
            for(var a:bundle.assets()){
                if(a==null || !hash(a.sha256()) || a.body()==null || a.sizeBytes()!=a.body().length || a.sizeBytes()<1 || a.sizeBytes()>settings.maxAssetBytes() || !ExportContent.digest(a.body()).equals(a.sha256()) || found.putIfAbsent(a.sha256(),a)!=null)throw invalidArtifact();size+=a.sizeBytes();
                if(a.kind().equals("DOCUMENT") && a.contentType().equals("application/json")){docs++;if(!a.sha256().equals(root.path("documentSha256").asText()))throw invalidArtifact();var doc=json.readTree(a.body());documentNode=doc;if(!version(selection).equals(doc.path("version").asText()) || !fingerprint.equals(doc.path("sourceFingerprint").asText()))throw invalidArtifact();}
                else if(a.kind().equals("VIDEO_CLIP")){if(selection.clipSegmentIds().isEmpty() || !a.contentType().equals("video/mp4") || a.sizeBytes()<32 || a.body()[4]!='f' || a.body()[5]!='t' || a.body()[6]!='y' || a.body()[7]!='p')throw invalidArtifact();}
                else if(!selection.includeImages() || !a.kind().equals("FRAME") || !a.contentType().equals("image/jpeg") || a.sizeBytes()>3*1024*1024 || a.sizeBytes()<4 || a.body()[0]!=(byte)0xff || a.body()[1]!=(byte)0xd8 || a.body()[a.sizeBytes()-2]!=(byte)0xff || a.body()[a.sizeBytes()-1]!=(byte)0xd9)throw invalidArtifact();
            }
            if(docs!=1 || size!=root.path("totalBytes").longValue() || size>settings.maxPackageBytes() || documentNode==null)throw invalidArtifact();
            var knowledge=documentNode.path("knowledge");if(!ExportProtocol.VERSION.equals(knowledge.path("version").asText()) || !knowledge.path("videos").isArray() || !knowledge.path("selectionIds").isArray() || knowledge.path("selectionIds").size()!=1 || knowledge.path("selectionIds").get(0).longValue()!=selection.topicId() || !documentNode.path("reviewStates").isArray())throw invalidArtifact();
            validateClipReferences(selection,documentNode,found);var referenced=new HashSet<String>();for(var video:knowledge.path("videos"))for(var frame:video.path("frames")){if(selection.includeImages()){String sha=frame.path("sha256").asText();var image=found.get(sha);if(image==null || !image.kind().equals("FRAME") || frame.path("sizeBytes").longValue()!=image.sizeBytes() || !frame.path("assetPath").asText().equals("resources/"+sha) || !frame.path("imageAvailability").asText().equals("BUNDLED"))throw invalidArtifact();referenced.add(sha);}else if(frame.hasNonNull("assetPath"))throw invalidArtifact();}
            if(!referenced.equals(found.values().stream().filter(a->a.kind().equals("FRAME")).map(OfflinePackageMapper.Asset::sha256).collect(java.util.stream.Collectors.toSet())))throw invalidArtifact();var rows=new ArrayList<Descriptor>();var seen=new HashSet<String>();for(var node:resources){if(!fields(node,Set.of("sha256","kind","contentType","sizeBytes")) || !strings(node,"sha256","kind","contentType") || !exact(node,"sizeBytes"))throw invalidArtifact();var a=found.get(node.path("sha256").asText());if(a==null || !seen.add(a.sha256()) || !node.path("kind").asText().equals(a.kind()) || !node.path("contentType").asText().equals(a.contentType()) || node.path("sizeBytes").longValue()!=a.sizeBytes())throw invalidArtifact();rows.add(descriptor(a));}return List.copyOf(rows);
        }catch(com.fragpicker.common.api.ApiException e){throw e;}catch(Exception e){throw invalidArtifact();}
    }
    private static void validateClipReferences(Selection selection,JsonNode doc,Map<String,OfflinePackageMapper.Asset> assets){
        var refs=doc.path("videoClips");var sources=doc.path("knowledge").path("offlineClipSources");
        var videos=assets.values().stream().filter(a->a.kind().equals("VIDEO_CLIP")).map(OfflinePackageMapper.Asset::sha256).collect(java.util.stream.Collectors.toSet());
        if(selection.clipSegmentIds().isEmpty()){if(doc.has("videoClips") || doc.path("knowledge").has("offlineClipSources") || !videos.isEmpty())throw invalidArtifact();return;}
        if(!refs.isArray() || !sources.isArray() || refs.size()!=selection.clipSegmentIds().size() || sources.size()!=refs.size())throw invalidArtifact();
        var used=new HashSet<String>();var ids=new HashSet<Long>();
        for(var r:refs){
            if(!fields(r,Set.of("segmentId","fragmentId","sourceStartMs","sourceEndMs","durationMs","sourceSha256","codecVersion","resourceSha256","assetPath")) || !strings(r,"sourceSha256","codecVersion","resourceSha256","assetPath") || !exact(r,"segmentId") || !exact(r,"fragmentId") || !exact(r,"sourceStartMs") || !exact(r,"sourceEndMs") || !exact(r,"durationMs"))throw invalidArtifact();
            long id=r.path("segmentId").longValue(),start=r.path("sourceStartMs").longValue(),end=r.path("sourceEndMs").longValue(),duration=r.path("durationMs").longValue();
            JsonNode source=null;for(var n:sources)if(n.path("segmentId").isIntegralNumber() && n.path("segmentId").longValue()==id){if(source!=null)throw invalidArtifact();source=n;}
            String sha=r.path("resourceSha256").asText();var asset=assets.get(sha);
            if(!ids.add(id) || !selection.clipSegmentIds().contains(id) || source==null || !fields(source,Set.of("segmentId","fragmentId","startMs","endMs","segmentRevision","sourceSha256","codecVersion")) || !exact(source,"fragmentId") || !exact(source,"startMs") || !exact(source,"endMs") || !exact(source,"segmentRevision") || source.path("segmentRevision").longValue()<1 || !strings(source,"sourceSha256","codecVersion") || !hash(source.path("sourceSha256").asText())
                || source.path("fragmentId").longValue()!=r.path("fragmentId").longValue() || source.path("fragmentId").longValue()<1 || source.path("startMs").longValue()!=start || source.path("endMs").longValue()!=end || start<0 || end>14_400_000 || end-start<250 || end-start>120_000 || duration<1 || Math.abs(duration-(end-start))>200
                || !r.path("sourceSha256").equals(source.path("sourceSha256")) || !com.fragpicker.integration.visual.ClipClient.VERSION.equals(r.path("codecVersion").asText()) || !r.path("codecVersion").equals(source.path("codecVersion")) || !hash(sha) || asset==null || !asset.kind().equals("VIDEO_CLIP") || !r.path("assetPath").asText().equals("resources/"+sha))throw invalidArtifact();used.add(sha);
        }
        if(!ids.equals(new HashSet<>(selection.clipSegmentIds())) || !used.equals(videos))throw invalidArtifact();
    }
    private static boolean fields(JsonNode n,Set<String> expected){if(!n.isObject())return false;var keys=new HashSet<String>();n.fieldNames().forEachRemaining(keys::add);return keys.equals(expected);}
    private static boolean strings(JsonNode n,String...keys){return Arrays.stream(keys).allMatch(k->n.path(k).isTextual());}
    private static boolean exact(JsonNode n,String key){return n.path(key).isIntegralNumber() && n.path(key).canConvertToLong();}
    public List<Descriptor> descriptors(byte[] bytes){try{var root=json.readTree(bytes);var a=root.path("resources");if(!a.isArray() || a.size()<1 || a.size()>settings.maxResources())throw invalidArtifact();var out=new ArrayList<Descriptor>();for(var v:a)out.add(new Descriptor(v.path("sha256").asText(),v.path("kind").asText(),v.path("contentType").asText(),v.path("sizeBytes").intValue()));return List.copyOf(out);}catch(Exception e){throw invalidArtifact();}}
    static Descriptor descriptor(OfflinePackageMapper.Asset a){return new Descriptor(a.sha256(),a.kind(),a.contentType(),a.sizeBytes());}
    public static com.fragpicker.common.api.ApiException invalidArtifact(){return error(HttpStatus.GONE,"OFFLINE_ARTIFACT_INVALID");}
}
