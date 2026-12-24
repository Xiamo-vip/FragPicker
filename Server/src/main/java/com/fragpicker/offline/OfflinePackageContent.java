package com.fragpicker.offline;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.fragpicker.export.*;
import com.fragpicker.sync.*;
import java.time.*;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static com.fragpicker.offline.OfflinePackageProtocol.*;

@Service @Profile("database")
public class OfflinePackageContent {
    public record Snapshot(ExportContent.Capture source,ObjectNode document,List<OfflineClipSources.Binding> clips){public Snapshot(ExportContent.Capture source,ObjectNode document){this(source,document,List.of());}@Override public String toString(){return "OfflineSnapshot[REDACTED]";}}
    public record Preview(String version,Selection selection,String inputFingerprint,int videos,int segments,int cards,int frames,long assetBytes,int documentBytes,boolean confirmationRequired,boolean modelInvoked,boolean workerEnabled,List<String> limitations){}
    private final ExportContent content;private final ExportContentMapper data;private final OfflineReviewReader reviews;private final ObjectMapper json;private final OfflinePackageSettings settings;private final Clock clock;private final OfflineClipSources clips;
    public OfflinePackageContent(ExportContent content,ExportContentMapper data,OfflineReviewReader reviews,ObjectMapper json,OfflinePackageSettings settings,Clock clock,OfflineClipSources clips){this.content=content;this.data=data;this.reviews=reviews;this.json=json;this.settings=settings;this.clock=clock;this.clips=clips;}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,noRollbackFor=com.fragpicker.common.api.ApiException.class)
    public ExportContent.Capture capture(long owner,Selection selection){
        if(selection==null)throw invalid();if(data.topicVideos(owner,selection.topicId(),settings.maxVideos()+1).size()>settings.maxVideos())throw large();
        var source=content.capture(owner,new ExportProtocol.Selection("TOPIC",List.of(selection.topicId()),selection.includeImages()));
        if(!selection.clipSegmentIds().isEmpty()){
            var bindings=clips.capture(owner,selection);var document=source.document().deepCopy();document.set("offlineClipSources",json.valueToTree(OfflineClipSources.publicSources(bindings)));int bytes=ExportContent.bytes(document,json).length;
            var proof=json.createObjectNode().put("owner",owner).put("baseFingerprint",source.fingerprint()).put("version",version(selection));proof.set("selection",json.valueToTree(selection));proof.set("privateClipProof",json.valueToTree(bindings));
            source=new ExportContent.Capture(document,source.frames(),ExportContent.digest(ExportContent.bytes(proof,json)),source.videos(),source.segments(),source.cards(),source.assetBytes(),bytes);
        }
        long unique=selection.clipSegmentIds().size()+(selection.includeImages()?source.frames().stream().map(ExportContentMapper.Frame::sha256).distinct().count():0);
        if(unique+1>settings.maxResources() || source.documentBytes()>settings.maxAssetBytes() || source.assetBytes()+source.documentBytes()>settings.maxPackageBytes())throw large();return source;
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Preview preview(long owner,Selection selection){var s=capture(owner,selection);return new Preview(version(selection),selection,s.fingerprint(),s.videos(),s.segments(),s.cards(),s.frames().size(),s.assetBytes(),s.documentBytes(),true,false,settings.enabled(),List.of("KNOWLEDGE_AND_SELECTED_EXISTING_FRAMES",selection.clipSegmentIds().isEmpty()?"VIDEO_CLIP_CACHE_NOT_INCLUDED_IN_V1":"ONLY_EXPLICIT_SELECTED_SEGMENTS;CPU_TRANSCODE_REQUIRED","REVIEW_STATE_IS_BUILD_TIME_ESTIMATE_SYNC_SEPARATELY","NO_REALTIME_OFFLINE_AI","SIZES_EXCLUDE_FINAL_STATE_AND_MANIFEST_OVERHEAD"));}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Snapshot snapshot(long owner,Selection selection){
        var source=capture(owner,selection);var root=json.createObjectNode().put("version",version(selection)).put("sourceFingerprint",source.fingerprint()).put("builtAt",clock.instant().toString()).put("reviewSyncVersion",OfflineReviewProtocol.VERSION).put("timeZone","UTC").put("timeUnits","milliseconds").put("meaning","ORIGINAL_TRANSCRIPT_AND_OCR;INFERRED_CAPTIONS_SUMMARIES_RELATIONS;NO_MASTERY_CLAIM");
        var knowledge=source.document().deepCopy();for(var video:knowledge.path("videos"))for(var frame:video.path("frames"))if(frame.hasNonNull("assetPath"))((ObjectNode)frame).put("assetPath","resources/"+frame.path("sha256").asText());root.set("knowledge",knowledge);
        var ids=new ArrayList<Long>();for(var video:knowledge.path("videos"))for(var card:video.path("cards"))ids.add(card.path("id").longValue());var states=root.putArray("reviewStates");for(int start=0;start<ids.size();start+=OfflineReviewProtocol.MAX_LOOKUP){var state=reviews.state(owner,new OfflineReviewProtocol.Cards(OfflineReviewProtocol.VERSION,ids.subList(start,Math.min(ids.size(),start+OfflineReviewProtocol.MAX_LOOKUP))));state.cards().forEach(c->states.add(json.valueToTree(c)));}
        return new Snapshot(source,root,clips.capture(owner,selection));
    }
    public static com.fragpicker.common.api.ApiException large(){return error(HttpStatus.PAYLOAD_TOO_LARGE,"OFFLINE_TOO_LARGE");}
}
