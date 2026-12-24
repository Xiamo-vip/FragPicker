package com.fragpicker.knowledge.search;

import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.embedding.LocalEmbeddingService;
import com.fragpicker.knowledge.index.UnicodeChunker;
import java.util.*;
import org.springframework.http.HttpStatus;
import static com.fragpicker.knowledge.search.UnifiedSearchController.*;

/** Exact owned source checks. Never treat an image label or search query as OCR evidence. */
final class UnifiedEvidenceVerifier {
    private final SearchMapper data;
    private final ImageSearchMapper images;
    UnifiedEvidenceVerifier(SearchMapper data, ImageSearchMapper images) { this.data=data;this.images=images; }
    Map<ImageSearchMapper.FrameKey,ImageSearchMapper.Proof> frames(SearchScope scope, List<Item> points) {
        var keys=points.stream().flatMap(p->p.evidence().stream().filter(e->e.channel()==Channel.IMAGES)
                .map(e->new ImageSearchMapper.FrameKey(p.fragmentId(),e.match().startMs()))).distinct().toList();
        if(keys.isEmpty())return Map.of();
        if(keys.size()>200)throw changed();
        var result=new HashMap<ImageSearchMapper.FrameKey,ImageSearchMapper.Proof>();
        for(var row:images.proofs(scope,keys))
            if(result.put(new ImageSearchMapper.FrameKey(row.fragmentId(),row.atMs()),row)!=null)throw changed();
        if(!result.keySet().equals(new HashSet<>(keys)))throw changed();
        for(var point:points)for(var e:point.evidence())if(e.channel()==Channel.IMAGES) {
            var row=result.get(new ImageSearchMapper.FrameKey(point.fragmentId(),e.match().startMs()));
            String label=row.excerpt()==null?"相似画面 · 请回看原片核对":"相似画面 · 画面文字："+row.excerpt();
            if(!Objects.equals(label,e.match().text()) || !"IMAGE_SIMILARITY".equals(e.match().sourceKind())
                    || e.match().endMs()!=null || e.match().sourceOrdinal()!=null)throw changed();
        }
        return Map.copyOf(result);
    }
    String document(Item point, Map<ImageSearchMapper.FrameKey,ImageSearchMapper.Proof> frames) {
        var text=new LinkedHashSet<String>();
        for(var e:point.evidence()) {
            String value=e.match().text();
            if(e.channel()==Channel.IMAGES) {
                var proof=frames.get(new ImageSearchMapper.FrameKey(point.fragmentId(),e.match().startMs()));
                value=proof!=null && "OK".equals(proof.ocrStatus())?proof.excerpt():null;
            }
            if(value!=null && !value.isBlank())text.add(value);
        }
        String joined=String.join("\n\n",text);
        if(joined.length()<=4096)return joined;
        int end=Character.isHighSurrogate(joined.charAt(4095))?4095:4096;
        return joined.substring(0,end);
    }
    void verify(SearchScope scope, List<Item> selected, Map<ImageSearchMapper.FrameKey,ImageSearchMapper.Proof> before) {
        var now=frames(scope,selected);
        for(var entry:now.entrySet())if(!entry.getValue().equals(before.get(entry.getKey())))throw changed();
        var keys=new LinkedHashSet<HybridIndex.Key>();
        boolean notes=false,screen=false;
        for(var point:selected)for(var e:point.evidence()) {
            if(e.channel()==Channel.HYBRID) {
                int ordinal=e.match().chunkOrdinal();if(ordinal<0 || ordinal==Integer.MAX_VALUE)throw changed();
                keys.add(new HybridIndex.Key(point.fragmentId(),ordinal));
                if(ordinal>0)keys.add(new HybridIndex.Key(point.fragmentId(),ordinal-1));
                keys.add(new HybridIndex.Key(point.fragmentId(),ordinal+1));
            }
            if(e.channel()==Channel.NOTES)notes=true;
            if(e.channel()==Channel.SCREEN)screen=true;
        }
        var chunks=new HashMap<HybridIndex.Key,SearchChunk>();
        if(!keys.isEmpty())for(var row:data.evidence(scope,LocalEmbeddingService.MODEL_ID,UnicodeChunker.VERSION,List.copyOf(keys)))
            if(chunks.put(new HybridIndex.Key(row.fragmentId(),row.ordinal()),row)!=null)throw changed();
        var noteRows=new HashMap<Long,SearchMapper.NoteHit>();
        if(notes)for(var row:data.notes(scope,10))if(noteRows.put(row.segmentId(),row)!=null)throw changed();
        var screenRows=new HashMap<ImageSearchMapper.FrameKey,SearchMapper.VisualHit>();
        if(screen)for(var row:data.visual(scope,10))screenRows.put(new ImageSearchMapper.FrameKey(row.fragmentId(),row.atMs()),row);
        for(var point:selected)for(var e:point.evidence())switch(e.channel()) {
            case HYBRID -> verifyChunk(point.fragmentId(),e.match(),chunks);
            case NOTES -> {
                var row=e.segmentId()==null?null:noteRows.get(e.segmentId());
                if(row==null || row.fragmentId()!=point.fragmentId() || !e.match().equals(new SearchResponse.Match(
                        row.noteRank()-1,"USER_NOTE",null,row.startMs(),row.endMs(),row.note())))throw changed();
            }
            case SCREEN -> {
                var row=screenRows.get(new ImageSearchMapper.FrameKey(point.fragmentId(),e.match().startMs()));
                if(row==null || !e.match().equals(new SearchResponse.Match(Math.toIntExact(row.atMs()),"OCR",null,row.atMs(),null,row.excerpt())))throw changed();
            }
            case IMAGES -> { /* Exact frame/vector/OCR signature checked above. */ }
        }
    }
    private static void verifyChunk(long id, SearchResponse.Match match, Map<HybridIndex.Key,SearchChunk> rows) {
        var anchor=rows.get(new HybridIndex.Key(id,match.chunkOrdinal()));
        if(anchor==null)throw changed();
        var left=rows.get(new HybridIndex.Key(id,match.chunkOrdinal()-1));
        var right=rows.get(new HybridIndex.Key(id,match.chunkOrdinal()+1));
        var possibilities=new ArrayList<List<SearchChunk>>();possibilities.add(List.of(anchor));
        boolean before=SearchService.adjacent(left,anchor),after=SearchService.adjacent(anchor,right);
        if(before)possibilities.add(List.of(left,anchor));
        if(after)possibilities.add(List.of(anchor,right));
        if(before && after)possibilities.add(List.of(left,anchor,right));
        for(var parts:possibilities) {
            var expected=new SearchResponse.Match(anchor.ordinal(),anchor.sourceKind(),anchor.sourceOrdinal(),
                    parts.getFirst().startMs(),"OCR".equals(anchor.sourceKind())?null:parts.getLast().endMs(),
                    String.join(" ",parts.stream().map(SearchChunk::content).toList()));
            if(expected.equals(match))return;
        }
        throw changed();
    }
    static ApiException changed() { return new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"SEARCH_INDEX_CHANGED","知识来源正在更新，请重试"); }
}
