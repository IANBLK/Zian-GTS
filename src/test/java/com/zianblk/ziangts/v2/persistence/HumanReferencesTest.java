package com.zianblk.ziangts.v2.persistence;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
class HumanReferencesTest {
 @TempDir Path temp;
 @Test void stableOwnerBoundAliasesSurviveRestartAndLegacyUuidsRemainValid()throws Exception{
  var path=temp.resolve("refs.json");var refs=new HumanReferences(path,"GTS");var owner=UUID.randomUUID();var id=UUID.randomUUID();
  String code=refs.reference(id,owner,"IANBLK");assertEquals("GTS-IANBLK-0001",code);assertEquals(id,new HumanReferences(path,"GTS").resolve(code,owner));assertEquals(code,refs.reference(id,owner,"NEWNAME"));assertEquals(id,refs.resolve(id.toString(),owner));assertThrows(IllegalArgumentException.class,()->refs.resolve(code,UUID.randomUUID()));assertThrows(IllegalArgumentException.class,()->refs.reference(id,UUID.randomUUID(),"IANBLK"));assertNotEquals(code,refs.reference(UUID.randomUUID(),owner,"IANBLK"));
 }
 @Test void unreadableIndexIsNotOverwritten()throws Exception{var path=temp.resolve("refs.json");java.nio.file.Files.writeString(path,"{}");assertThrows(java.io.IOException.class,()->new HumanReferences(path,"GTS"));assertEquals("{}",java.nio.file.Files.readString(path));}
 @Test void newReferencesAreAppendedWithoutRewritingTheSnapshot()throws Exception{
  var path=temp.resolve("refs.json");var refs=new HumanReferences(path,"GTS");var owner=UUID.randomUUID();
  var first=refs.reference(UUID.randomUUID(),owner,"IAN");
  assertFalse(java.nio.file.Files.exists(path),"no snapshot rewrite per operation");
  var second=refs.reference(UUID.randomUUID(),owner,"IAN");
  var again=new HumanReferences(path,"GTS");
  assertEquals("GTS-IAN-0001",first);assertEquals("GTS-IAN-0002",second);
  assertEquals("GTS-IAN-0003",again.reference(UUID.randomUUID(),owner,"IAN"));
 }
 @Test void legacySnapshotIsStillReadAndAnUnacknowledgedLastLineIsIgnored()throws Exception{
  var path=temp.resolve("refs.json");var id=UUID.randomUUID();var owner=UUID.randomUUID();
  java.nio.file.Files.writeString(path,"{\"schema\":1,\"sequence\":7,\"entries\":{\""+id+"\":{\"id\":\""+id+"\",\"owner\":\""+owner+"\",\"reference\":\"GTS-OLD-0007\",\"ownerName\":\"OLD\"}}}");
  java.nio.file.Files.writeString(temp.resolve("refs.json.log"),"{\"id\":\"half");
  var refs=new HumanReferences(path,"GTS");
  assertEquals("GTS-OLD-0007",refs.reference(id,owner,"X"));assertEquals("GTS-NEW-0008",refs.reference(UUID.randomUUID(),owner,"NEW"));
 }
 @Test void oldEntriesArePrunedAtStartupAndSequenceKeepsGrowing()throws Exception{
  var path=temp.resolve("refs.json");var refs=new HumanReferences(path,"GTS");var owner=UUID.randomUUID();UUID last=null;
  for(int i=0;i<HumanReferences.MAX_ENTRIES+10;i++){last=UUID.randomUUID();refs.reference(last,owner,"P");}
  var reopened=new HumanReferences(path,"GTS");
  assertNotNull(reopened.entry(last));assertFalse(java.nio.file.Files.exists(temp.resolve("refs.json.log")));
  assertEquals(String.format("GTS-P-%04d",HumanReferences.MAX_ENTRIES+11),reopened.reference(UUID.randomUUID(),owner,"P"));
 }
}
