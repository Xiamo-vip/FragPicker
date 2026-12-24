package com.fragpicker.android.feature.offline

/** A cached interval is evidence of coverage, never a reconstructed missing part. */
internal data class OfflineClipLink(val row:OfflineContentRow,val seekSourceMs:Long,val coveredStartMs:Long,val coveredEndMs:Long,val coverage:String){
    override fun toString()="OfflineClipLink[coverage=$coverage]"
    companion object {
        fun match(row:OfflineContentRow,start:Long?,end:Long?):OfflineClipLink? {
            val clip=OfflineClip.read(org.json.JSONObject(row.payload))
            if(start==null)return OfflineClipLink(row,clip.start,clip.start,clip.end,"VIDEO")
            offRequire(start>=0 && (end==null || end>=start),"OFFLINE_QUERY_INVALID")
            val last=end?:start
            if(last==start){if(start<clip.start || start>=clip.end)return null;return OfflineClipLink(row,start,start,start,"FULL")}
            val left=maxOf(start,clip.start);val right=minOf(last,clip.end)
            if(left>=right)return null
            return OfflineClipLink(row,left,left,right,if(clip.start<=start && clip.end>=last)"FULL" else "PARTIAL")
        }
    }
}
