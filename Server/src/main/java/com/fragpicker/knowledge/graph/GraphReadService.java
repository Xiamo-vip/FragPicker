package com.fragpicker.knowledge.graph;

import com.fragpicker.common.api.ApiException;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Profile("database")
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=10)
public class GraphReadService {
    private final GraphMapper data;
    public GraphReadService(GraphMapper data) { this.data=data; }
    public record Page(List<GraphMapper.Node> items, Long nextAfter) {}
    public record Local(long focusId,List<GraphMapper.Node> nodes,List<GraphMapper.Edge> edges,boolean truncated) {}
    public record EvidencePage(List<GraphMapper.Evidence> items, boolean truncated) {}

    private static void valid(long owner,int limit) {
        if(owner<=0 || limit<1 || limit>50) throw invalid();
    }
    private static ApiException invalid() { return new ApiException(HttpStatus.BAD_REQUEST,"INVALID_GRAPH","请检查知识节点和查询范围"); }
    private static void domain(String value) {
        if(value!=null) try{com.fragpicker.knowledge.EnrichmentResult.Category.valueOf(value);}
        catch(IllegalArgumentException invalid){throw invalid();}
    }
    private GraphMapper.Node node(long owner,long id,String domain) {
        var result=id>0 ? data.node(owner,id,domain) : null;
        if(result==null || result.segments()==0) throw new ApiException(HttpStatus.NOT_FOUND,"CONCEPT_NOT_FOUND","未找到知识节点");
        return result;
    }
    public Page search(long owner,String query,long after,int limit) { return search(owner,query,after,limit,null); }
    public Page search(long owner,String query,long after,int limit,String domain) {
        domain(domain);
        valid(owner,limit);
        if(after<0 || query==null || query.codePointCount(0,query.length())>128 || query.codePoints().anyMatch(Character::isISOControl)) throw invalid();
        var rows=data.nodes(owner,ConceptProjection.normalize(query).toLowerCase(Locale.ROOT),after,limit+1,domain);
        var items=rows.stream().limit(limit).toList();
        return new Page(items,rows.size()>limit ? items.getLast().id() : null);
    }
    public record MentionCursor(long fragmentId,int ordinal) {}
    public record Mentions(long conceptId,java.util.List<GraphMapper.Mention> items,MentionCursor next) {}
    public Mentions mentions(long owner,long id,long afterFragment,int afterOrdinal,int limit) { return mentions(owner,id,afterFragment,afterOrdinal,limit,null); }
    public Mentions mentions(long owner,long id,long afterFragment,int afterOrdinal,int limit,String domain) {
        domain(domain);
        valid(owner,limit);
        if(afterFragment<0 || (afterFragment==0 ? afterOrdinal!=-1 : afterOrdinal<0)) throw invalid();
        node(owner,id,domain);
        var rows=data.mentions(owner,id,afterFragment,afterOrdinal,limit+1,domain);
        var items=rows.stream().limit(limit).toList();
        var last=items.isEmpty() ? null : items.getLast();
        return new Mentions(id,items,rows.size()>limit ? new MentionCursor(last.fragmentId(),last.ordinal()) : null);
    }

    public Local local(long owner,long id,int limit) { return local(owner,id,limit,null); }
    public Local local(long owner,long id,int limit,String domain) {
        domain(domain);
        valid(owner,limit);
        var focus=node(owner,id,domain);
        var rows=data.edges(owner,id,limit+1,domain);
        var edges=rows.stream().limit(limit).toList();
        var nodes=new LinkedHashMap<Long,GraphMapper.Node>();
        nodes.put(id,focus);
        for(var edge:edges) {
            long next=edge.sourceId()==id ? edge.targetId() : edge.sourceId();
            if(!nodes.containsKey(next)) nodes.put(next,node(owner,next,domain));
        }
        return new Local(id,List.copyOf(nodes.values()),edges,rows.size()>limit);
    }
    public EvidencePage evidence(long owner,long source,long target,String kind,int limit) { return evidence(owner,source,target,kind,limit,null); }
    public EvidencePage evidence(long owner,long source,long target,String kind,int limit,String domain) {
        domain(domain);
        valid(owner,limit);
        if(source==target || !Set.of("RELATED_TO","PREREQUISITE","SUPPORTS","CONTRASTS","EXAMPLE_OF","PART_OF").contains(kind)) throw invalid();
        node(owner,source,domain); node(owner,target,domain);
        var rows=data.evidence(owner,source,target,kind,limit+1,domain);
        return new EvidencePage(rows.stream().limit(limit).toList(),rows.size()>limit);
    }
}
