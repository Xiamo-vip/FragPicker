package com.fragpicker.knowledge.claim.compare;

import com.fragpicker.knowledge.claim.ClaimContent;
import java.util.*;

public record CompareInput(List<Long> videoIds,List<Snapshot> claims) {
    public record Snapshot(long claimId,long videoId,long revision,ClaimContent content,long startMs,long endMs,String sourceHash,String title,String author) {
        public Snapshot {
            if(claimId<1 || videoId<1 || revision<1 || content==null || startMs<0 || endMs<startMs || sourceHash==null || !sourceHash.matches("[a-f0-9]{64}")
                || title==null || title.isBlank() || title.length()>512 || author!=null && author.length()>200)throw new IllegalArgumentException("Invalid comparison snapshot");
        }
        @Override public String toString(){return "ComparisonSnapshot[id="+claimId+"]";}
    }
    public CompareInput {
        var chosen=videoIds;
        if(videoIds==null || videoIds.size()<2 || videoIds.size()>4 || videoIds.stream().anyMatch(v->v==null || v<1)
            || !videoIds.equals(videoIds.stream().distinct().sorted().toList()) || claims==null || claims.size()>12 || claims.stream().anyMatch(Objects::isNull)
            || claims.stream().map(Snapshot::claimId).distinct().count()!=claims.size() || claims.stream().anyMatch(c->!chosen.contains(c.videoId())))throw new IllegalArgumentException("Invalid comparison input");
        for(long id:videoIds)if(claims.stream().filter(c->c.videoId()==id).count()>3)throw new IllegalArgumentException("Too many claims per video");
        videoIds=List.copyOf(videoIds);claims=List.copyOf(claims);
    }
    public boolean ready(){return videoIds.stream().allMatch(id->claims.stream().anyMatch(c->c.videoId()==id));}
    @Override public String toString(){return "CompareInput[videos="+videoIds.size()+", claims="+claims.size()+"]";}
}
