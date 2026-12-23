package com.fragpicker.export;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.fragpicker.integration.oss.OssMediaStorage;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.zip.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import static com.fragpicker.export.ExportProtocol.*;

@Service @Profile("database")
public class ExportRenderer {
 private final ObjectMapper json;private final ObjectProvider<OssMediaStorage> storage;private final ExportSettings settings;
 public ExportRenderer(ObjectMapper json,ObjectProvider<OssMediaStorage> storage,ExportSettings settings){this.json=json;this.storage=storage;this.settings=settings;}
 public byte[] render(long owner,ExportContent.Capture capture,String format,Instant now,BooleanSupplier alive) {
  if(!formats().contains(format))throw invalid();var root=capture.document().deepCopy();root.put("exportedAt",now.toString()).put("sourceFingerprint",capture.fingerprint()).put("meaning","TRANSCRIPT_AND_OCR_ARE_SOURCES;CAPTIONS_AND_AI_SUMMARIES_ARE_INFERENCES;NO_MASTERY_CLAIM");
  var assets=new TreeMap<String,byte[]>();long size=0;if(root.path("includesImages").asBoolean())for(var frame:capture.frames()){
   if(!alive.getAsBoolean())throw error(HttpStatus.CONFLICT,"EXPORT_CANCELLED");String path="assets/"+frame.sha256()+".jpg";if(assets.containsKey(path))continue;var oss=storage.getIfAvailable();if(oss==null)throw error(HttpStatus.SERVICE_UNAVAILABLE,"EXPORT_MEDIA_UNAVAILABLE");byte[] bytes=oss.exportFrame(owner,frame.fragmentId(),frame.bucket(),frame.objectKey(),frame.sizeBytes(),frame.sha256());size+=bytes.length;if(size>settings.maxArtifactBytes())throw ExportContent.large();assets.put(path,bytes);
  }
  if(!alive.getAsBoolean())throw error(HttpStatus.CONFLICT,"EXPORT_CANCELLED");
  if(format.equals("JSON")){var encoded=root.putObject("assetsBase64");for(var e:assets.entrySet())encoded.put(e.getKey(),Base64.getEncoder().encodeToString(e.getValue()));return bounded(ExportContent.bytes(root,json));}
  boolean wiki=format.equals("OBSIDIAN_ZIP");var files=new TreeMap<String,byte[]>();files.put("manifest.json",ExportContent.bytes(root,json));var index=new StringBuilder("# 拾片 · 知识导出\n\n生成时间："+now+"\n\n原文与 OCR 保留来源；视觉描述、AI 摘要及自动关系不等于已核实事实。原视频、账号凭据、聊天与报表不在本包中。\n\n");
  var concepts=new TreeMap<Long,List<JsonNode>>();
  for(var video:root.path("videos")){
   long id=video.path("id").asLong();String path="videos/video-"+id+".md";index.append("- ").append(link(path,"视频 "+id,wiki)).append("：").append(escape(video.path("title").asText())).append('\n');
   var text=new StringBuilder("# "+escape(video.path("title").asText())+"\n\n来源：`urn:fragpicker:video:"+id+"`\n\n平台："+escape(video.path("sourceHost").asText())+" · 作者："+escape(video.path("author").asText(""))+"\n\n");
   block(text,"收藏笔记（用户）",video.path("note"));block(text,"原转写服务摘要（模型生成）",video.path("summary"));block(text,"AI 摘要（模型推断）",video.path("enrichedSummary"));
   text.append("## 原文与时间\n\n");for(var sentence:video.path("transcript")){text.append("### ").append(time(sentence.path("start_ms").asLong())).append(" ～ ").append(time(sentence.path("end_ms").asLong())).append(" · TRANSCRIPT\n\n");literal(text,sentence.path("content").asText());}
   text.append("## 画面与 OCR\n\n");for(var frame:video.path("frames")){text.append("### ").append(time(frame.path("atMs").asLong())).append('\n');if(frame.hasNonNull("assetPath"))text.append("\n![关键帧](../").append(frame.path("assetPath").asText()).append(")\n\n");else text.append("\n图片未请求打包；不存在永久签名链接。\n\n");block(text,"OCR 原文",frame.path("ocrText"));block(text,"视觉描述（模型推断）",frame.path("captionText"));}
   text.append("## 知识片段\n\n");for(var segment:video.path("segments")){long sid=segment.path("id").asLong();text.append("- ").append(relativeLink("../segments/segment-"+sid+".md","segments/segment-"+sid+".md","片段 "+sid,wiki)).append('\n');var note=new StringBuilder("# 知识片段 "+sid+"\n\n"+relativeLink("../"+path,path,"原视频 "+id,wiki)+"\n\n来源标识：`urn:fragpicker:video:"+id+"#t="+segment.path("start_ms").asLong()+","+segment.path("end_ms").asLong()+"`（毫秒）\n\n");block(note,"个人笔记",segment.path("note"));for(var evidence:video.path("evidence"))if(evidence.path("segment_id").asLong()==sid){note.append("## ").append(escape(evidence.path("source_kind").asText())).append(" · ").append(time(evidence.path("start_ms").asLong())).append('\n');literal(note,evidence.path("excerpt").asText());}for(var card:video.path("cards"))if(card.path("segment_id").asLong()==sid){note.append("## 复习卡 ").append(card.path("id").asLong()).append(" · ").append(escape(card.path("kind").asText())).append('\n');block(note,"题目",card.path("question"));block(note,"答案",card.path("answer"));}files.put("segments/segment-"+sid+".md",utf8(note));}
   text.append("\n## 知识关联\n\n");for(var concept:video.path("concepts")){long cid=concept.path("id").asLong();concepts.computeIfAbsent(cid,k->new ArrayList<>()).add(json.createObjectNode().put("video",id).set("mention",concept));text.append("- ").append(relativeLink("../concepts/concept-"+cid+".md","concepts/concept-"+cid+".md","概念 "+cid,wiki)).append("：").append(escape(concept.path("display_name").asText())).append('\n');}
   files.put(path,utf8(text));
  }
  for(var item:concepts.entrySet()){var text=new StringBuilder("# "+escape(item.getValue().getFirst().path("mention").path("display_name").asText())+"\n\n来源证据：\n\n");for(var ref:item.getValue()){long video=ref.path("video").asLong();var mention=ref.path("mention");text.append("- ").append(relativeLink("../videos/video-"+video+".md","videos/video-"+video+".md","视频 "+video,wiki)).append(" · 索引片段 ").append(mention.path("chunk_ordinal").asLong()).append(" · ").append(escape(mention.path("origin").asText())).append('\n');literal(text,mention.path("content").asText());}files.put("concepts/concept-"+item.getKey()+".md",utf8(text));}
  files.put("index.md",utf8(index));files.putAll(assets);long uncompressed=0;for(var b:files.values()){uncompressed+=b.length;if(uncompressed>settings.maxArtifactBytes())throw ExportContent.large();}
  try(var buffer=new LimitedOutput(settings.maxArtifactBytes());var zip=new ZipOutputStream(buffer,StandardCharsets.UTF_8)){zip.setLevel(1);for(var e:files.entrySet()){if(!alive.getAsBoolean())throw error(HttpStatus.CONFLICT,"EXPORT_CANCELLED");var entry=new ZipEntry(e.getKey());entry.setTime(0);zip.putNextEntry(entry);zip.write(e.getValue());zip.closeEntry();}zip.finish();return bounded(buffer.toByteArray());}catch(IOException e){throw new IllegalStateException("Export packaging failed");}
 }
 private byte[] bounded(byte[] bytes){if(bytes.length<1 || bytes.length>settings.maxArtifactBytes())throw ExportContent.large();return bytes;}
 private static String link(String path,String label,boolean wiki){return relativeLink(path,path,label,wiki);}
 private static String relativeLink(String relative,String absolute,String label,boolean wiki){return wiki?"[["+absolute.substring(0,absolute.length()-3)+"|"+label+"]]":"["+label+"]("+relative+")";}
 private static String escape(String s){return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\n"," ").replace("\r"," ").replaceAll("([\\\\`*_{}\\[\\]()#+.!|~-])","\\\\$1");}
 private static void block(StringBuilder s,String title,JsonNode n){if(!n.isNull() && !n.isMissingNode() && !n.asText().isBlank()){s.append("\n## ").append(title).append("\n\n");literal(s,n.asText());}}
 private static void literal(StringBuilder s,String raw){for(String line:raw.split("\\R",-1))s.append("    ").append(line).append('\n');s.append('\n');}
 private static String time(long ms){return String.format(java.util.Locale.ROOT,"%02d:%02d:%02d.%03d",ms/3600000,ms/60000%60,ms/1000%60,ms%1000);}
 private static byte[] utf8(StringBuilder text){return text.toString().getBytes(StandardCharsets.UTF_8);}
 private static final class LimitedOutput extends ByteArrayOutputStream {private final int limit;LimitedOutput(int limit){this.limit=limit;}@Override public synchronized void write(int b){if(count>=limit)throw ExportContent.large();super.write(b);}@Override public synchronized void write(byte[] b,int off,int len){if((long)count+len>limit)throw ExportContent.large();super.write(b,off,len);}}
}
