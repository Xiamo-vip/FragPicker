package com.fragpicker.knowledge.search;

import java.util.*;

/** Submission-host groups, not authorship or media identity. No redirect/network lookup. */
public enum SearchPlatform {
    BILIBILI("哔哩哔哩", "www.bilibili.com", "m.bilibili.com", "b23.tv"),
    DOUYIN("抖音", "www.douyin.com", "v.douyin.com", "www.iesdouyin.com"),
    KUAISHOU("快手", "v.kuaishou.com"),
    XHS("小红书", "www.xiaohongshu.com", "xhslink.com", "xhslink.cn"),
    WEIBO("微博", "weibo.com", "weibo.cn"),
    X("X / Twitter", "x.com", "twitter.com", "mobile.twitter.com", "t.co"),
    ACFUN("AcFun", "www.acfun.cn"),
    CCTV("央视", "tv.cctv.cn", "tv.cctv.com"),
    DOUPAI("逗拍", "doupai.cc"),
    HAOKAN("好看视频", "haokan.baidu.com", "haokan.hao123.com"),
    BAIDU_SHORT_VIDEO("百度短视频分享", "xspshare.baidu.com"),
    HUYA("虎牙", "v.huya.com"),
    PEARVIDEO("梨视频", "www.pearvideo.com"),
    MEIPAI("美拍", "meipai.com"),
    PIPIX("皮皮虾", "h5.pipix.com"),
    PIPIGX("皮皮搞笑", "h5.pipigx.com"),
    ZUIYOU("最右", "share.xiaochuankeji.cn"),
    QUANMIN_KGE("全民K歌", "kg.qq.com"),
    LIUJIANFANG("六间房", "6.cn"),
    SOHU("搜狐视频", "tv.sohu.com", "my.tv.sohu.com"),
    WEISHI("微视", "isee.weishi.qq.com"),
    IXIGUA("西瓜视频", "v.ixigua.com", "www.ixigua.com"),
    XINPIANCHANG("新片场", "xinpianchang.com"),
    QQ_VIDEO("腾讯视频", "v.qq.com", "m.v.qq.com"),
    OTHER("其他来源");

    private final String label;
    private final List<String> hosts;
    SearchPlatform(String label, String... hosts) { this.label = label; this.hosts = List.of(hosts); }
    public String label() { return label; }
    public List<String> hosts() { return hosts; }
    public static List<String> knownHosts() {
        return Arrays.stream(values()).flatMap(p -> p.hosts.stream()).distinct().sorted().toList();
    }
}
