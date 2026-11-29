package com.zianblk.ziangts.v2.persistence;
import com.google.gson.*;
import java.nio.file.*;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.util.*;

/** Cosmetic stable references. Internal journals and owner UUID authorization remain unchanged. */
public final class HumanReferences {
 public record Entry(UUID id,UUID owner,String reference,String ownerName){}
 private record State(int schema,long sequence,Map<String,Entry> entries){}
 /** Above this many entries the snapshot is rewritten at startup keeping only the newest half; references are cosmetic. */
 static final int MAX_ENTRIES=5000;
 private final Path path,log;private final String family;private final Map<String,Entry> entries=new LinkedHashMap<>();private final Set<String> seen=new HashSet<>();private long sequence;
 public HumanReferences(Path path,String family)throws IOException{
  if(!family.matches("[A-Z]{2,16}"))throw new IllegalArgumentException("Familia inválida");
  this.path=path;this.family=family;this.log=path.resolveSibling(path.getFileName()+".log");
  State state=Files.exists(path)?new Gson().fromJson(Files.readString(path,StandardCharsets.UTF_8),State.class):new State(1,0,Map.of());
  if(state==null||state.schema()!=1||state.sequence()<0||state.entries()==null)throw new IOException("Índice de referencias inválido; archivo conservado");
  sequence=state.sequence();
  for(var row:state.entries().entrySet()){var e=row.getValue();if(e==null||e.id()==null||!row.getKey().equals(e.id().toString()))throw new IOException("Referencia duplicada o inválida");accept(e);}
  boolean replayed=false;
  if(Files.exists(log)){
   String text=Files.readString(log,StandardCharsets.UTF_8);int end=text.lastIndexOf('\n');
   /* A last line without newline was never acknowledged (crash mid-append): it is ignored, not an error. */
   if(end>=0)for(String line:text.substring(0,end).split("\n")){if(line.isBlank())continue;Entry e;try{e=new Gson().fromJson(line,Entry.class);}catch(JsonParseException bad){throw new IOException("Registro de referencias inválido; archivo conservado",bad);}
    if(e==null||e.id()==null)throw new IOException("Registro de referencias inválido; archivo conservado");
    if(!entries.containsKey(e.id().toString())){accept(e);replayed=true;}}
  }
  if(entries.size()>MAX_ENTRIES){
   var keep=new ArrayList<>(entries.values());keep.sort(Comparator.comparingLong(e->suffix(e.reference())));
   var kept=new LinkedHashMap<String,Entry>();for(var e:keep.subList(keep.size()-MAX_ENTRIES/2,keep.size()))kept.put(e.id().toString(),e);
   entries.clear();entries.putAll(kept);seen.clear();for(var e:entries.values())seen.add(e.reference());replayed=true;
  }
  if(replayed){save();Files.deleteIfExists(log);}
 }
 private static long suffix(String reference){return Long.parseLong(reference.substring(reference.lastIndexOf('-')+1));}
 private void accept(Entry e)throws IOException{
  if(e.owner()==null||e.reference()==null||!e.reference().matches("[A-Z]{2,16}-[A-Z0-9_]{1,24}-[0-9]{4,20}")||!e.reference().startsWith(family+"-")||!seen.add(e.reference()))throw new IOException("Referencia duplicada o inválida");
  sequence=Math.max(sequence,suffix(e.reference()));entries.put(e.id().toString(),e);
 }
 public synchronized String reference(UUID id,UUID owner,String ownerName){
  Objects.requireNonNull(id);Objects.requireNonNull(owner);
  var old=entries.get(id.toString());if(old!=null){if(!old.owner().equals(owner))throw new IllegalArgumentException("La referencia no corresponde al propietario");return old.reference();}
  String name=ownerName==null?"JUGADOR":ownerName.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9_]", "_");if(name.isBlank())name="JUGADOR";if(name.length()>24)name=name.substring(0,24);
  long next=Math.addExact(sequence,1);String ref=family+"-"+name+"-"+String.format(Locale.ROOT,"%04d",next);
  var entry=new Entry(id,owner,ref,name);
  try{append(entry);}catch(IOException error){throw new IllegalStateException("No se pudo guardar la referencia; el registro original se conserva",error);}
  sequence=next;seen.add(ref);entries.put(id.toString(),entry);return ref;
 }
 public synchronized UUID resolve(String value,UUID owner){
  try{return UUID.fromString(value);}catch(IllegalArgumentException ignored){}
  return entries.values().stream().filter(e->e.reference().equalsIgnoreCase(value)&&(owner==null||e.owner().equals(owner))).map(Entry::id).findFirst().orElseThrow(()->new IllegalArgumentException("Referencia inexistente o ajena al jugador"));
 }
 public synchronized Entry entry(UUID id){return entries.get(id.toString());}
 /** Append-only: one line per new reference instead of rewriting the whole index on every operation. */
 private void append(Entry entry)throws IOException{
  Files.createDirectories(path.toAbsolutePath().getParent());
  byte[] bytes=(new Gson().toJson(entry)+"\n").getBytes(StandardCharsets.UTF_8);
  try(var ch=FileChannel.open(log,StandardOpenOption.CREATE,StandardOpenOption.WRITE,StandardOpenOption.APPEND)){var b=java.nio.ByteBuffer.wrap(bytes);while(b.hasRemaining())ch.write(b);ch.force(true);}
 }
 private void save()throws IOException{
  State next=new State(1,sequence,new LinkedHashMap<>(entries));
  Files.createDirectories(path.toAbsolutePath().getParent());Path tmp=Files.createTempFile(path.toAbsolutePath().getParent(),".references-",".tmp");
  try{byte[] bytes=new GsonBuilder().setPrettyPrinting().create().toJson(next).getBytes(StandardCharsets.UTF_8);try(var ch=FileChannel.open(tmp,StandardOpenOption.WRITE,StandardOpenOption.TRUNCATE_EXISTING)){var b=java.nio.ByteBuffer.wrap(bytes);while(b.hasRemaining())ch.write(b);ch.force(true);}Files.move(tmp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}finally{Files.deleteIfExists(tmp);}
 }
}
